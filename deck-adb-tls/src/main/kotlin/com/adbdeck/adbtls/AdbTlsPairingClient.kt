package com.adbdeck.adbtls

import com.adbdeck.adb.AdbCrypto
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.validation.EndpointParser
import com.adbdeck.tls.TlsIdentity
import com.adbdeck.tls.TrustMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.AEADBadTagException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * Abstraction for RFC 5705 TLS 1.3 `exportKeyingMaterial`, implemented via
 * Conscrypt on Android (`conscrypt-android`) and JVM (`conscrypt-openjdk-uber`).
 */
interface TlsKeyExporter {
    fun createTls13Context(identity: TlsIdentity, trustMode: TrustMode): SSLContext
    fun exportKeyingMaterial(
        socket: SSLSocket,
        label: String,
        context: ByteArray?,
        length: Int
    ): ByteArray
}

sealed interface AdbTlsPairingResult {
    data class Paired(val pinnedCertSha256: String, val deviceGuid: String?) : AdbTlsPairingResult
    data class Rejected(val reason: String) : AdbTlsPairingResult
    data class Failed(val error: DeckError) : AdbTlsPairingResult
}

/**
 * Android 11+ Wireless Debugging pairing client (`_adb-tls-pairing._tcp.`).
 * Runs TLS 1.3 → RFC 5705 exporter → SPAKE2 → HKDF → AES-128-GCM → PeerInfo exchange.
 */
class AdbTlsPairingClient(
    private val identity: TlsIdentity,
    private val cryptoProvider: () -> AdbCrypto,
    private val exporter: TlsKeyExporter,
    private val config: DeckConfig = DeckConfig(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    constructor(
        identity: TlsIdentity,
        crypto: AdbCrypto,
        exporter: TlsKeyExporter,
        config: DeckConfig = DeckConfig(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    ) : this(identity, cryptoProvider = { crypto }, exporter = exporter, config = config, ioDispatcher = ioDispatcher)

    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var socket: SSLSocket? = null

    fun cancel() {
        cancelled.set(true)
        closeQuietly()
    }

    suspend fun pair(
        host: String,
        pairingPort: Int,
        pinCode: String
    ): AdbTlsPairingResult = withContext(ioDispatcher) {
        if (cancelled.get()) return@withContext AdbTlsPairingResult.Failed(DeckError.StreamClosed)
        val cleanPin = pinCode.trim().replace("-", "").replace(" ", "")
        if (!EndpointParser.isValidPinCode(cleanPin, length = 6)) {
            return@withContext AdbTlsPairingResult.Rejected("Enter the 6-digit numeric pairing code.")
        }

        val trustMode = TrustMode.CaptureForPairing()
        val sslContext = exporter.createTls13Context(identity, trustMode)
        val sock = sslContext.socketFactory.createSocket() as SSLSocket
        socket = sock
        try {
            sock.connect(InetSocketAddress(host, pairingPort), config.connectTimeoutMs.toInt())
            if (cancelled.get()) return@withContext AdbTlsPairingResult.Failed(DeckError.StreamClosed)
            sock.soTimeout = config.handshakeTimeoutMs.toInt()
            sock.enabledProtocols = arrayOf("TLSv1.3")
            sock.startHandshake()

            val pinnedSha = trustMode.capturedSha256
                ?: return@withContext AdbTlsPairingResult.Failed(DeckError.PairingFailed("Missing peer cert fingerprint"))

            val keyMaterial = exporter.exportKeyingMaterial(
                socket = sock,
                label = AdbPairingWire.EXPORTER_LABEL,
                context = null,
                length = AdbPairingWire.EXPORTER_LENGTH
            )
            val password = cleanPin.toByteArray(Charsets.UTF_8) + keyMaterial

            val input = BufferedInputStream(sock.getInputStream(), 8 * 1024)
            val output = sock.getOutputStream()

            // Step 1: SPAKE2 exchange
            val spake = Spake25519.create(
                role = Spake25519.Role.ALICE,
                myName = AdbPairingWire.CLIENT_NAME,
                theirName = AdbPairingWire.SERVER_NAME,
                password = password
            )
            val myMsg = spake.generateMessage()
            output.write(AdbPairingWire.encodePacket(AdbPairingWire.TYPE_SPAKE2_MSG, myMsg))
            output.flush()

            val peerSpakePkt = AdbPairingWire.readPacket(input)
            if (peerSpakePkt.version != AdbPairingWire.HEADER_VERSION) {
                return@withContext AdbTlsPairingResult.Failed(
                    DeckError.ProtocolError("Unsupported ADB pairing version: ${peerSpakePkt.version}")
                )
            }
            if (peerSpakePkt.type != AdbPairingWire.TYPE_SPAKE2_MSG) {
                return@withContext AdbTlsPairingResult.Failed(
                    DeckError.PairingFailed("Unexpected packet type ${peerSpakePkt.type} during SPAKE2")
                )
            }
            val sharedKey = spake.processMessage(peerSpakePkt.payload)
            val cipher = AdbPairingCipher(sharedKey)

            // Step 2: Encrypted PeerInfo exchange carrying our ADB RSA public key
            val pubKeyBytes = cryptoProvider().encodeAdbPublicKeyBytes(config.keyLabel)
            val myPeerInfo = AdbPairingWire.encodePeerInfo(AdbPairingWire.PEER_INFO_TYPE_RSA_PUB_KEY, pubKeyBytes)
            val encrypted = cipher.encrypt(myPeerInfo)
            output.write(AdbPairingWire.encodePacket(AdbPairingWire.TYPE_PEER_INFO, encrypted))
            output.flush()

            val peerInfoPkt = AdbPairingWire.readPacket(input)
            if (peerInfoPkt.version != AdbPairingWire.HEADER_VERSION) {
                return@withContext AdbTlsPairingResult.Failed(
                    DeckError.ProtocolError("Unsupported ADB pairing version: ${peerInfoPkt.version}")
                )
            }
            if (peerInfoPkt.type != AdbPairingWire.TYPE_PEER_INFO) {
                return@withContext AdbTlsPairingResult.Failed(
                    DeckError.PairingFailed("Unexpected packet type ${peerInfoPkt.type} during PeerInfo")
                )
            }
            val decrypted = cipher.decrypt(peerInfoPkt.payload)
            val (peerType, guid) = AdbPairingWire.decodePeerInfo(decrypted)
            if (peerType != AdbPairingWire.PEER_INFO_TYPE_DEVICE_GUID) {
                return@withContext AdbTlsPairingResult.Failed(
                    DeckError.ProtocolError("Unexpected PeerInfo type: $peerType")
                )
            }

            AdbTlsPairingResult.Paired(pinnedCertSha256 = pinnedSha, deviceGuid = guid.ifBlank { null })
        } catch (e: CancellationException) {
            throw e
        } catch (_: AEADBadTagException) {
            AdbTlsPairingResult.Rejected("Incorrect 6-digit pairing code.")
        } catch (_: ConnectException) {
            AdbTlsPairingResult.Failed(DeckError.ConnectionRefused(host, pairingPort))
        } catch (_: SocketTimeoutException) {
            AdbTlsPairingResult.Failed(DeckError.Timeout("ADB TLS pairing", config.handshakeTimeoutMs))
        } catch (e: IOException) {
            if (cancelled.get()) AdbTlsPairingResult.Failed(DeckError.StreamClosed)
            else AdbTlsPairingResult.Failed(DeckError.Io(e.message ?: "ADB TLS pairing I/O error"))
        } catch (e: Exception) {
            AdbTlsPairingResult.Failed(DeckError.PairingFailed(e.message ?: "ADB TLS pairing error"))
        } finally {
            closeQuietly()
        }
    }

    private fun closeQuietly() {
        val s = socket
        socket = null
        if (s != null) {
            try {
                s.close()
            } catch (_: IOException) {
            }
        }
    }
}

package com.adbdeck.atvv2

import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.tls.TlsContexts
import com.adbdeck.tls.TlsIdentity
import com.adbdeck.tls.TrustMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

sealed interface AtvPairingResult {
    data class Paired(val pinnedCertSha256: String, val serverName: String?) : AtvPairingResult
    data class Rejected(val reason: String) : AtvPairingResult
    data class Failed(val error: DeckError) : AtvPairingResult
}

/**
 * Interactive mutual-TLS pairing session for Android TV Remote v2 (port 6467).
 */
class AtvV2PairingClient(
    private val identity: TlsIdentity,
    private val config: DeckConfig = DeckConfig(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val cancelled = AtomicBoolean(false)
    private val secretChannel = CompletableDeferred<String>()

    @Volatile
    private var socket: SSLSocket? = null

    fun submitHexCode(code: String) {
        secretChannel.complete(code)
    }

    fun cancel() {
        cancelled.set(true)
        secretChannel.cancel()
        closeQuietly()
    }

    suspend fun pair(
        host: String,
        pairingPort: Int,
        onCodeRequested: () -> Unit,
        onCodeRejected: (String) -> Unit = {}
    ): AtvPairingResult = withContext(ioDispatcher) {
        if (cancelled.get()) return@withContext AtvPairingResult.Failed(DeckError.StreamClosed)
        val trustMode = TrustMode.CaptureForPairing()
        val sslContext = TlsContexts.buildClientSslContext(identity, trustMode)
        val sock = sslContext.socketFactory.createSocket() as SSLSocket
        socket = sock
        try {
            sock.connect(InetSocketAddress(host, pairingPort), config.connectTimeoutMs.toInt())
            if (cancelled.get()) return@withContext AtvPairingResult.Failed(DeckError.StreamClosed)
            sock.soTimeout = config.handshakeTimeoutMs.toInt()
            sock.startHandshake()

            val peerCert = TlsContexts.peerLeafCertificate(sock)
                ?: return@withContext AtvPairingResult.Failed(DeckError.PairingFailed("No server certificate"))
            val pinnedSha = trustMode.capturedSha256
                ?: return@withContext AtvPairingResult.Failed(DeckError.PairingFailed("Failed to capture cert fingerprint"))

            val input = BufferedInputStream(sock.getInputStream(), 8 * 1024)
            val output = sock.getOutputStream()

            // Step 1: PairingRequest
            output.write(AtvV2Messages.pairingRequest(clientName = config.clientName))
            output.flush()
            val reqAck = AtvV2Messages.parsePairingMessage(ProtoWriter.readFrame(input))
            if (reqAck.status != AtvV2Messages.STATUS_OK || !reqAck.hasRequestAck) {
                return@withContext AtvPairingResult.Failed(
                    DeckError.PairingFailed("PairingRequest rejected (status=${reqAck.status}, ack=${reqAck.hasRequestAck})")
                )
            }

            // Step 2: PairingOption
            output.write(AtvV2Messages.pairingOption())
            output.flush()
            val optAck = AtvV2Messages.parsePairingMessage(ProtoWriter.readFrame(input))
            if (optAck.status != AtvV2Messages.STATUS_OK || !optAck.hasOptionAck) {
                return@withContext AtvPairingResult.Failed(
                    DeckError.PairingFailed("PairingOption rejected (status=${optAck.status}, ack=${optAck.hasOptionAck})")
                )
            }

            // Step 3: PairingConfiguration
            output.write(AtvV2Messages.pairingConfiguration())
            output.flush()
            val cfgAck = AtvV2Messages.parsePairingMessage(ProtoWriter.readFrame(input))
            if (cfgAck.status != AtvV2Messages.STATUS_OK || !cfgAck.hasConfigAck) {
                return@withContext AtvPairingResult.Failed(
                    DeckError.PairingFailed("PairingConfiguration rejected (status=${cfgAck.status}, ack=${cfgAck.hasConfigAck})")
                )
            }

            // Step 4: Wait for user's 6-char hex code shown on TV
            sock.soTimeout = config.authPromptTimeoutMs.toInt()
            onCodeRequested()
            val code = withTimeoutOrNull(config.authPromptTimeoutMs) { secretChannel.await() }
                ?: return@withContext AtvPairingResult.Failed(DeckError.AuthPromptTimedOut)
            if (cancelled.get()) {
                return@withContext AtvPairingResult.Failed(DeckError.StreamClosed)
            }

            val alpha = AtvV2Challenge.verifyAndComputeSecret(
                rawHexCode = code,
                clientCert = identity.certificate,
                serverCert = peerCert
            ) ?: run {
                val msg = "Invalid 6-character hex pairing code."
                onCodeRejected(msg)
                return@withContext AtvPairingResult.Rejected(msg)
            }

            // Step 5: Send PairingSecret & await ack
            sock.soTimeout = config.handshakeTimeoutMs.toInt()
            output.write(AtvV2Messages.pairingSecret(alpha))
            output.flush()
            val secretAck = AtvV2Messages.parsePairingMessage(ProtoWriter.readFrame(input))
            if (secretAck.status == AtvV2Messages.STATUS_BAD_SECRET) {
                val msg = "TV rejected pairing code."
                onCodeRejected(msg)
                return@withContext AtvPairingResult.Rejected(msg)
            }
            if (secretAck.status != AtvV2Messages.STATUS_OK || !secretAck.hasSecretAck) {
                return@withContext AtvPairingResult.Failed(
                    DeckError.PairingFailed("PairingSecret rejected (status=${secretAck.status}, ack=${secretAck.hasSecretAck})")
                )
            }

            AtvPairingResult.Paired(pinnedCertSha256 = pinnedSha, serverName = reqAck.serverName)
        } catch (e: CancellationException) {
            throw e
        } catch (_: ConnectException) {
            AtvPairingResult.Failed(DeckError.ConnectionRefused(host, pairingPort))
        } catch (_: SocketTimeoutException) {
            AtvPairingResult.Failed(DeckError.Timeout("ATV v2 pairing", config.handshakeTimeoutMs))
        } catch (e: IOException) {
            if (cancelled.get()) AtvPairingResult.Failed(DeckError.StreamClosed)
            else AtvPairingResult.Failed(DeckError.Io(e.message ?: "ATV v2 pairing I/O error"))
        } catch (e: Exception) {
            AtvPairingResult.Failed(DeckError.PairingFailed(e.message ?: "ATV v2 pairing error"))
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

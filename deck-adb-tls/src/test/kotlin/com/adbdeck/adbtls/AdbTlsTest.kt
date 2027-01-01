package com.adbdeck.adbtls

import com.adbdeck.adb.AdbConnection
import com.adbdeck.adb.AdbCrypto
import com.adbdeck.adb.AdbProtocol
import com.adbdeck.adb.ConnectResult
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.PairingSecret
import com.adbdeck.core.model.VolumeState
import com.adbdeck.core.ports.InMemoryCertificateStore
import com.adbdeck.core.ports.InMemoryKeyStore
import com.adbdeck.core.ports.ProbedMetadata
import com.adbdeck.core.ports.TransportCallbacks
import com.adbdeck.tls.SelfSignedCertGenerator
import com.adbdeck.tls.TlsContexts
import com.adbdeck.tls.TlsIdentity
import com.adbdeck.tls.TrustMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.conscrypt.Conscrypt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.AEADBadTagException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class AdbTlsTest {

    @Test
    fun hkdfSha256_matchesRfc5869Vector1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = hex("000102030405060708090a0b0c")
        val info = hex("f0f1f2f3f4f5f6f7f8f9")
        val okm = HkdfSha256.derive(ikm = ikm, info = info, length = 42, salt = salt)
        assertArrayEquals(
            hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"),
            okm
        )
    }

    @Test
    fun spake25519_aliceAndBobAgreeAndWrongPasswordDiverges() {
        val pw = "123456".toByteArray(Charsets.UTF_8)
        val alice = Spake25519.create(Spake25519.Role.ALICE, AdbPairingWire.CLIENT_NAME, AdbPairingWire.SERVER_NAME, pw)
        val bob = Spake25519.create(Spake25519.Role.BOB, AdbPairingWire.SERVER_NAME, AdbPairingWire.CLIENT_NAME, pw)
        val msgA = alice.generateMessage()
        val msgB = bob.generateMessage()
        assertArrayEquals(alice.processMessage(msgB), bob.processMessage(msgA))

        val wrongBob = Spake25519.create(
            Spake25519.Role.BOB,
            AdbPairingWire.SERVER_NAME,
            AdbPairingWire.CLIENT_NAME,
            "654321".toByteArray(Charsets.UTF_8)
        )
        val wrongB = wrongBob.generateMessage()
        assertFalse(alice.processMessage(wrongB).contentEquals(wrongBob.processMessage(msgA)))
    }

    @Test
    fun pairingCipherAndPeerInfo_roundTripAndRejectWrongKey() {
        val keyMat = ByteArray(64) { it.toByte() }
        val sender = AdbPairingCipher(keyMat)
        val receiver = AdbPairingCipher(keyMat)
        val peerInfo = AdbPairingWire.encodePeerInfo(
            AdbPairingWire.PEER_INFO_TYPE_RSA_PUB_KEY,
            "AAAAB3NzaC1 AdbDeck@android\u0000".toByteArray()
        )
        assertEquals(AdbPairingWire.PEER_INFO_SIZE, peerInfo.size)

        val encrypted = sender.encrypt(peerInfo)
        val (type, text) = AdbPairingWire.decodePeerInfo(receiver.decrypt(encrypted))
        assertEquals(AdbPairingWire.PEER_INFO_TYPE_RSA_PUB_KEY, type)
        assertEquals("AAAAB3NzaC1 AdbDeck@android", text)

        val badReceiver = AdbPairingCipher(ByteArray(64) { 0x7F })
        var failed = false
        try {
            badReceiver.decrypt(encrypted)
        } catch (_: AEADBadTagException) {
            failed = true
        }
        assertTrue(failed)
    }

    @Test
    fun wirelessPairingAndStlsUpgrade_endToEndOverConscryptTls13() = runBlocking {
        val conscrypt = Conscrypt.newProvider()
        val serverId = SelfSignedCertGenerator.generate("FakeAdbdTls")
        val clientId = SelfSignedCertGenerator.generate("AdbDeckClient")
        val exporter = conscryptExporter(conscrypt)
        val serverCtx = conscryptServerContext(conscrypt, serverId)

        // 1. Pairing server (TLS 1.3 + SPAKE2 + AES-128-GCM PeerInfo)
        val pairServer = (serverCtx.serverSocketFactory.createServerSocket(0, 4, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
            enabledProtocols = arrayOf("TLSv1.3")
            needClientAuth = false
        }
        val pairPin = "482913"
        val pairThread = Thread {
            (pairServer.accept() as SSLSocket).use { s ->
                s.startHandshake()
                val km = Conscrypt.exportKeyingMaterial(s, AdbPairingWire.EXPORTER_LABEL, null, AdbPairingWire.EXPORTER_LENGTH)
                val pw = pairPin.toByteArray(Charsets.UTF_8) + km
                val bob = Spake25519.create(Spake25519.Role.BOB, AdbPairingWire.SERVER_NAME, AdbPairingWire.CLIENT_NAME, pw)
                val msgB = bob.generateMessage()
                val pktA = AdbPairingWire.readPacket(s.getInputStream())
                s.getOutputStream().write(AdbPairingWire.encodePacket(AdbPairingWire.TYPE_SPAKE2_MSG, msgB))
                s.getOutputStream().flush()
                val cipher = AdbPairingCipher(bob.processMessage(pktA.payload))
                val peerPkt = AdbPairingWire.readPacket(s.getInputStream())
                cipher.decrypt(peerPkt.payload) // verifies client encrypted with matching PIN!
                val reply = AdbPairingWire.encodePeerInfo(AdbPairingWire.PEER_INFO_TYPE_DEVICE_GUID, "adb-tls-guid-123".toByteArray())
                s.getOutputStream().write(AdbPairingWire.encodePacket(AdbPairingWire.TYPE_PEER_INFO, cipher.encrypt(reply)))
                s.getOutputStream().flush()
            }
        }.apply { isDaemon = true; start() }

        // 2. Connect server (plaintext A_CNXN -> A_STLS -> upgrade to TLS 1.3 -> A_CNXN)
        val connectServer = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        val connectThreadError = CompletableDeferred<Throwable?>()
        val connectThread = Thread {
            try {
                connectServer.accept().use { plain ->
                    val pkt = AdbProtocol.readPacket(plain.getInputStream())
                    assertEquals(AdbProtocol.A_CNXN, pkt.command)
                    plain.getOutputStream().write(AdbProtocol.encodePacket(AdbProtocol.A_STLS, 0x01000000, 0))
                    plain.getOutputStream().flush()
                    val clientStls = AdbProtocol.readPacket(plain.getInputStream())
                    assertEquals(AdbProtocol.A_STLS, clientStls.command)

                    val ssl = (serverCtx.socketFactory.createSocket(plain, "127.0.0.1", plain.port, true) as SSLSocket).apply {
                        useClientMode = false
                        enabledProtocols = arrayOf("TLSv1.3")
                        needClientAuth = true
                    }
                    ssl.startHandshake()
                    val banner = "device::ro.product.model=AndroidTV13;features=shell_v2,cmd\u0000".toByteArray()
                    ssl.getOutputStream().write(AdbProtocol.encodePacket(AdbProtocol.A_CNXN, AdbProtocol.CONNECT_VERSION, AdbProtocol.CONNECT_MAXDATA, banner))
                    ssl.getOutputStream().flush()
                    Thread.sleep(100)
                    ssl.close()
                }
                connectThreadError.complete(null)
            } catch (t: Throwable) {
                connectThreadError.complete(t)
            }
        }.apply { isDaemon = true; start() }

        try {
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val pairClient = AdbTlsPairingClient(clientId, crypto, exporter)
            val pairResult = pairClient.pair("127.0.0.1", pairServer.localPort, pairPin)
            assertTrue(pairResult is AdbTlsPairingResult.Paired)
            val paired = pairResult as AdbTlsPairingResult.Paired
            assertEquals("adb-tls-guid-123", paired.deviceGuid)

            val connResult = AdbConnection.connect(
                host = "127.0.0.1",
                port = connectServer.localPort,
                crypto = crypto,
                tlsUpgrader = { sock ->
                    val ctx = exporter.createTls13Context(clientId, TrustMode.Pinned(paired.pinnedCertSha256))
                    val ssl = ctx.socketFactory.createSocket(sock, "127.0.0.1", connectServer.localPort, true) as SSLSocket
                    ssl.enabledProtocols = arrayOf("TLSv1.3")
                    ssl.startHandshake()
                    ssl
                }
            )
            assertTrue(connResult is ConnectResult.Connected)
            val conn = (connResult as ConnectResult.Connected).connection
            assertEquals("AndroidTV13", conn.banner.model)
            conn.close()
            val serverFailure = withTimeout(2_000L) { connectThreadError.await() }
            if (serverFailure != null) throw serverFailure
        } finally {
            pairServer.close()
            connectServer.close()
            pairThread.join(500)
            connectThread.join(500)
        }
    }

    @Test
    fun pairingClient_cancelAbortsInFlightSocketPromptly() = runBlocking {
        val conscrypt = Conscrypt.newProvider()
        val serverId = SelfSignedCertGenerator.generate("FakeAdbdTls")
        val clientId = SelfSignedCertGenerator.generate("AdbDeckClient")
        val exporter = conscryptExporter(conscrypt)
        val serverCtx = conscryptServerContext(conscrypt, serverId)
        val pairServer = (serverCtx.serverSocketFactory.createServerSocket(0, 2, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
            enabledProtocols = arrayOf("TLSv1.3")
        }
        val accepted = CompletableDeferred<Unit>()
        val serverThread = Thread {
            try {
                (pairServer.accept() as SSLSocket).use { s ->
                    s.startHandshake()
                    accepted.complete(Unit)
                    AdbPairingWire.readPacket(s.getInputStream())
                    // Hold open without responding until client cancels.
                    Thread.sleep(5_000L)
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        try {
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val pairClient = AdbTlsPairingClient(
                identity = clientId,
                crypto = crypto,
                exporter = exporter,
                config = DeckConfig(handshakeTimeoutMs = 5_000L)
            )
            val start = System.currentTimeMillis()
            val deferred = async(Dispatchers.IO) { pairClient.pair("127.0.0.1", pairServer.localPort, "123456") }
            withTimeout(2_000L) { accepted.await() }
            delay(60L)
            pairClient.cancel()

            val res = withTimeout(1_500L) { deferred.await() }
            val elapsed = System.currentTimeMillis() - start
            assertTrue("Expected Failed(StreamClosed), got $res", res is AdbTlsPairingResult.Failed)
            assertEquals(DeckError.StreamClosed, (res as AdbTlsPairingResult.Failed).error)
            assertTrue("Expected prompt cancel, got ${elapsed}ms", elapsed < 1_500L)
        } finally {
            pairServer.close()
            serverThread.join(500)
        }
    }

    @Test
    fun pairingClient_rejectsMismatchedHeaderVersion() = runBlocking {
        val conscrypt = Conscrypt.newProvider()
        val serverId = SelfSignedCertGenerator.generate("FakeAdbdTls")
        val clientId = SelfSignedCertGenerator.generate("AdbDeckClient")
        val exporter = conscryptExporter(conscrypt)
        val serverCtx = conscryptServerContext(conscrypt, serverId)
        val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
        val pairPin = "482913"

        for (badPhase in listOf("spake2", "peerInfo")) {
            val pairServer = (serverCtx.serverSocketFactory.createServerSocket(0, 2, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
                enabledProtocols = arrayOf("TLSv1.3")
            }
            val serverThread = Thread {
                try {
                    (pairServer.accept() as SSLSocket).use { s ->
                        s.startHandshake()
                        val km = Conscrypt.exportKeyingMaterial(s, AdbPairingWire.EXPORTER_LABEL, null, AdbPairingWire.EXPORTER_LENGTH)
                        val pw = pairPin.toByteArray(Charsets.UTF_8) + km
                        val bob = Spake25519.create(Spake25519.Role.BOB, AdbPairingWire.SERVER_NAME, AdbPairingWire.CLIENT_NAME, pw)
                        val msgB = bob.generateMessage()
                        AdbPairingWire.readPacket(s.getInputStream())
                        if (badPhase == "spake2") {
                            val bad = AdbPairingWire.encodePacket(AdbPairingWire.TYPE_SPAKE2_MSG, msgB)
                            bad[0] = 2 // mismatched HEADER_VERSION
                            s.getOutputStream().write(bad)
                            s.getOutputStream().flush()
                            return@use
                        }
                        s.getOutputStream().write(AdbPairingWire.encodePacket(AdbPairingWire.TYPE_SPAKE2_MSG, msgB))
                        s.getOutputStream().flush()
                        AdbPairingWire.readPacket(s.getInputStream()) // client peerInfo
                        val bad = AdbPairingWire.encodePacket(AdbPairingWire.TYPE_PEER_INFO, ByteArray(16))
                        bad[0] = 2 // mismatched HEADER_VERSION
                        s.getOutputStream().write(bad)
                        s.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }

            try {
                val res = AdbTlsPairingClient(clientId, crypto, exporter).pair("127.0.0.1", pairServer.localPort, pairPin)
                assertTrue("$badPhase must fail, got $res", res is AdbTlsPairingResult.Failed)
                assertTrue(
                    "$badPhase expected ProtocolError, got $res",
                    (res as AdbTlsPairingResult.Failed).error is DeckError.ProtocolError
                )
            } finally {
                pairServer.close()
                serverThread.join(500)
            }
        }
    }

    @Test
    fun adbTlsSession_doesNotEmitOnProbedBeforeStlsConnects() = runBlocking {
        val conscrypt = Conscrypt.newProvider()
        val serverId = SelfSignedCertGenerator.generate("FakeAdbdTls")
        val exporter = conscryptExporter(conscrypt)
        val serverCtx = conscryptServerContext(conscrypt, serverId)
        val pairPin = "135790"

        val pairServer = (serverCtx.serverSocketFactory.createServerSocket(0, 2, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
            enabledProtocols = arrayOf("TLSv1.3")
        }
        // Closed port ensures A_STLS connect fails after pairing succeeds.
        val unusedConnectPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

        val pairThread = Thread {
            try {
                (pairServer.accept() as SSLSocket).use { s ->
                    s.startHandshake()
                    val km = Conscrypt.exportKeyingMaterial(s, AdbPairingWire.EXPORTER_LABEL, null, AdbPairingWire.EXPORTER_LENGTH)
                    val pw = pairPin.toByteArray(Charsets.UTF_8) + km
                    val bob = Spake25519.create(Spake25519.Role.BOB, AdbPairingWire.SERVER_NAME, AdbPairingWire.CLIENT_NAME, pw)
                    val msgB = bob.generateMessage()
                    val pktA = AdbPairingWire.readPacket(s.getInputStream())
                    s.getOutputStream().write(AdbPairingWire.encodePacket(AdbPairingWire.TYPE_SPAKE2_MSG, msgB))
                    s.getOutputStream().flush()
                    val cipher = AdbPairingCipher(bob.processMessage(pktA.payload))
                    val peerPkt = AdbPairingWire.readPacket(s.getInputStream())
                    cipher.decrypt(peerPkt.payload)
                    val reply = AdbPairingWire.encodePeerInfo(AdbPairingWire.PEER_INFO_TYPE_DEVICE_GUID, "guid-no-probe".toByteArray())
                    s.getOutputStream().write(AdbPairingWire.encodePacket(AdbPairingWire.TYPE_PEER_INFO, cipher.encrypt(reply)))
                    s.getOutputStream().flush()
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        val pinUpdates = CopyOnWriteArrayList<String?>()
        val probed = AtomicBoolean(false)
        val statuses = CopyOnWriteArrayList<ConnectionStatus>()
        val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
        val provider = AdbTlsTransportProvider(
            crypto = crypto,
            certStore = InMemoryCertificateStore(),
            exporter = exporter,
            config = DeckConfig(autoReconnect = false, connectTimeoutMs = 500L)
        )
        val deviceId = DeviceId("adb_tls:127.0.0.1:$unusedConnectPort")
        val session = provider.createSession(
            deviceId,
            object : TransportCallbacks {
                override fun onStatusChanged(deviceId: DeviceId, status: ConnectionStatus) {
                    statuses.add(status)
                }
                override fun onCertPinUpdated(deviceId: DeviceId, pinnedCertSha256: String?, pairingPort: Int?, isTrusted: Boolean) {
                    pinUpdates.add(pinnedCertSha256)
                }
                override fun onProbed(deviceId: DeviceId, metadata: ProbedMetadata) {
                    probed.set(true)
                }
                override fun onVolumeChanged(deviceId: DeviceId, volume: VolumeState) = Unit
                override fun onPairingRejected(deviceId: DeviceId, reason: String) = Unit
                override fun onDisconnected(deviceId: DeviceId, manual: Boolean, error: DeckError?) = Unit
                override fun onTextCharsSkipped(deviceId: DeviceId, skippedCount: Int) = Unit
            }
        )
        try {
            val record = DeviceRecord(
                id = deviceId,
                endpoint = DeviceEndpoint("127.0.0.1", unusedConnectPort, DeviceProtocol.ADB_TLS, pairingPort = pairServer.localPort),
                friendlyName = "TLS TV"
            )
            session.connect(record)
            session.submitPairingSecret(PairingSecret(pairPin, pairingPort = pairServer.localPort)).getOrThrow()

            withTimeout(3_000L) {
                while (pinUpdates.isEmpty() || statuses.none { it is ConnectionStatus.Error }) {
                    delay(20L)
                }
            }
            assertEquals(1, pinUpdates.size)
            assertTrue(!pinUpdates[0].isNullOrBlank())
            assertFalse("onProbed must not fire before A_STLS connects", probed.get())
        } finally {
            session.close()
            pairServer.close()
            pairThread.join(500)
        }
    }

    @Test
    fun pairingClient_cancelBeforePairStaysCancelled() = runBlocking {
        val conscrypt = Conscrypt.newProvider()
        val clientId = SelfSignedCertGenerator.generate("AdbDeckClient")
        val exporter = conscryptExporter(conscrypt)
        val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
        val pairClient = AdbTlsPairingClient(clientId, crypto, exporter)
        pairClient.cancel()
        val res = pairClient.pair("127.0.0.1", 1, "123456")
        assertTrue("Expected Failed(StreamClosed), got $res", res is AdbTlsPairingResult.Failed)
        assertEquals(DeckError.StreamClosed, (res as AdbTlsPairingResult.Failed).error)
    }

    @Test
    fun adbTlsSession_propagatesCertificateMismatchOnWrongPin() = runBlocking {
        val conscrypt = Conscrypt.newProvider()
        val serverId = SelfSignedCertGenerator.generate("WrongPinServer")
        val exporter = conscryptExporter(conscrypt)
        val serverCtx = conscryptServerContext(conscrypt, serverId)
        val connectServer = ServerSocket(0, 2, InetAddress.getLoopbackAddress())
        val serverThread = Thread {
            try {
                connectServer.accept().use { plain ->
                    AdbProtocol.readPacket(plain.getInputStream())
                    plain.getOutputStream().write(AdbProtocol.encodePacket(AdbProtocol.A_STLS, 0x01000000, 0))
                    plain.getOutputStream().flush()
                    AdbProtocol.readPacket(plain.getInputStream())
                    val ssl = (serverCtx.socketFactory.createSocket(plain, "127.0.0.1", plain.port, true) as SSLSocket).apply {
                        useClientMode = false
                        enabledProtocols = arrayOf("TLSv1.3")
                        needClientAuth = true
                    }
                    try {
                        ssl.startHandshake()
                    } catch (_: Exception) {
                    } finally {
                        ssl.close()
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        val clearedPin = CompletableDeferred<Pair<String?, Boolean>>()
        val awaitingRepariing = CompletableDeferred<ConnectionStatus.AwaitingAuthorization>()
        val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
        val provider = AdbTlsTransportProvider(
            crypto = crypto,
            certStore = InMemoryCertificateStore(),
            exporter = exporter,
            config = DeckConfig(autoReconnect = false, connectTimeoutMs = 1_500L)
        )
        val deviceId = DeviceId("adb_tls:127.0.0.1:${connectServer.localPort}")
        val session = provider.createSession(
            deviceId,
            object : TransportCallbacks {
                override fun onStatusChanged(deviceId: DeviceId, status: ConnectionStatus) {
                    if (status is ConnectionStatus.AwaitingAuthorization) {
                        awaitingRepariing.complete(status)
                    }
                }
                override fun onCertPinUpdated(deviceId: DeviceId, pinnedCertSha256: String?, pairingPort: Int?, isTrusted: Boolean) {
                    clearedPin.complete(pinnedCertSha256 to isTrusted)
                }
                override fun onProbed(deviceId: DeviceId, metadata: ProbedMetadata) = Unit
                override fun onVolumeChanged(deviceId: DeviceId, volume: VolumeState) = Unit
                override fun onPairingRejected(deviceId: DeviceId, reason: String) = Unit
                override fun onDisconnected(deviceId: DeviceId, manual: Boolean, error: DeckError?) = Unit
                override fun onTextCharsSkipped(deviceId: DeviceId, skippedCount: Int) = Unit
            }
        )
        try {
            val record = DeviceRecord(
                id = deviceId,
                endpoint = DeviceEndpoint("127.0.0.1", connectServer.localPort, DeviceProtocol.ADB_TLS),
                friendlyName = "WrongPin TV",
                isTrusted = true,
                pinnedCertSha256 = "0".repeat(64)
            )
            session.connect(record)
            val pinState = withTimeout(3_000L) { clearedPin.await() }
            val status = withTimeout(3_000L) { awaitingRepariing.await() }
            assertEquals(null to false, pinState)
            assertTrue(status.challenge is com.adbdeck.core.model.PairingChallenge.EnterWirelessPin)
        } finally {
            session.close()
            connectServer.close()
            serverThread.join(500)
        }
    }

    private fun conscryptExporter(conscrypt: java.security.Provider): TlsKeyExporter = object : TlsKeyExporter {
        override fun createTls13Context(identity: TlsIdentity, trustMode: TrustMode): SSLContext =
            SSLContext.getInstance("TLSv1.3", conscrypt).apply {
                init(
                    TlsContexts.buildKeyManagers(identity),
                    arrayOf<TrustManager>(TlsContexts.buildTrustManager(trustMode)),
                    SecureRandom()
                )
            }

        override fun exportKeyingMaterial(socket: SSLSocket, label: String, context: ByteArray?, length: Int): ByteArray =
            Conscrypt.exportKeyingMaterial(socket, label, context, length)
                ?: error("null exporter output")
    }

    private fun conscryptServerContext(conscrypt: java.security.Provider, serverId: TlsIdentity): SSLContext =
        SSLContext.getInstance("TLSv1.3", conscrypt).apply {
            init(
                TlsContexts.buildKeyManagers(serverId),
                arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }),
                SecureRandom()
            )
        }

    private fun hex(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return out
    }
}

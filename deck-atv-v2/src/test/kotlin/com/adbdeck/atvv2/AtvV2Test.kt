package com.adbdeck.atvv2

import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.KeyInput
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.model.VolumeState
import com.adbdeck.tls.SelfSignedCertGenerator
import com.adbdeck.tls.TlsContexts
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class AtvV2Test {

    @Test
    fun protoWire_handlesMultiByteVarintLengthsAndUnknownFields() {
        val bigPayload = ByteArray(649) { (it and 0x7F).toByte() }
        val framed = ProtoWriter.frame(bigPayload)
        assertEquals(649, ProtoWriter.readFrame(ByteArrayInputStream(framed)).size)

        val msg = ProtoWriter().apply {
            writeVarintField(1, 2)
            writeVarintField(2, 200)
            writeStringField(99, "ignored")
        }.toByteArray()
        val parsed = AtvV2Messages.parsePairingMessage(msg)
        assertEquals(2, parsed.protocolVersion)
        assertEquals(200, parsed.status)
    }

    @Test
    fun challenge_verifiesFullSixHexCodeAndRejectsWrongFirstByte() {
        val client = SelfSignedCertGenerator.generate("Client")
        val server = SelfSignedCertGenerator.generate("TV")
        val nonce = byteArrayOf(0xB2.toByte(), 0xC3.toByte())
        val alpha = AtvV2Challenge.computeAlpha(client.certificate, server.certificate, nonce)
        val validCode = "%02X%02X%02X".format(alpha[0], nonce[0], nonce[1])
        val badCode = "%02X%02X%02X".format((alpha[0].toInt() xor 0xFF) and 0xFF, nonce[0], nonce[1])

        assertNotNull(AtvV2Challenge.verifyAndComputeSecret(validCode, client.certificate, server.certificate))
        assertNull(AtvV2Challenge.verifyAndComputeSecret(badCode, client.certificate, server.certificate))
    }

    @Test
    fun pairingAndRemote_loopbackMutualTlsWithPinningAndVolume() = runBlocking {
        val tvId = SelfSignedCertGenerator.generate("FakeTV")
        val clientId = SelfSignedCertGenerator.generate("AdbDeckClient")
        val serverCtx = SSLContext.getInstance("TLS").apply {
            init(
                TlsContexts.buildKeyManagers(tvId),
                arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }),
                SecureRandom()
            )
        }
        val nonce = byteArrayOf(0x12, 0x34)
        val expectedAlpha = AtvV2Challenge.computeAlpha(clientId.certificate, tvId.certificate, nonce)
        val tvHexCode = "%02X%02X%02X".format(expectedAlpha[0], nonce[0], nonce[1])

        val pairServer = (serverCtx.serverSocketFactory.createServerSocket(0, 4, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
            needClientAuth = true
        }
        val remoteServer = (serverCtx.serverSocketFactory.createServerSocket(0, 4, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
            needClientAuth = true
        }
        val receivedDirections = CopyOnWriteArrayList<Int>()
        val sawPingReply = CopyOnWriteArrayList<Int>()

        val pairThread = Thread {
            (pairServer.accept() as SSLSocket).use { s ->
                val input = s.getInputStream()
                val out = s.getOutputStream()
                fun ack(field: Int) {
                    val m = ProtoWriter().apply {
                        writeVarintField(1, 2)
                        writeVarintField(2, 200)
                        writeMessageField(field) {
                            if (field == 11) writeStringField(1, "Google TV Fake")
                        }
                    }.toByteArray()
                    out.write(ProtoWriter.frame(m)); out.flush()
                }
                ProtoWriter.readFrame(input); ack(11)
                ProtoWriter.readFrame(input); ack(20)
                ProtoWriter.readFrame(input); ack(31)
                ProtoWriter.readFrame(input); ack(41)
            }
        }.apply { isDaemon = true; start() }

        val remoteThread = Thread {
            repeat(2) { attempt ->
                try {
                    (remoteServer.accept() as SSLSocket).use { s ->
                        if (attempt == 1) {
                            s.startHandshake()
                            return@use
                        }
                        val input = s.getInputStream()
                        val out = s.getOutputStream()
                        // Initial RemoteConfigure from TV
                        out.write(AtvV2Messages.remoteConfigure(model = "BRAVIA Fake", vendor = "Sony"))
                        out.flush()
                        ProtoWriter.readFrame(input) // client configure
                        // Send RemoteSetActive + volume update + ping request
                        out.write(AtvV2Messages.remoteSetActive())
                        val volMsg = ProtoWriter().apply {
                            writeMessageField(50) {
                                writeVarintField(6, 100)
                                writeVarintField(7, 35)
                                writeBoolField(8, false)
                            }
                        }.toByteArray()
                        out.write(ProtoWriter.frame(volMsg))
                        val pingMsg = ProtoWriter().apply {
                            writeMessageField(8) { writeVarintField(1, 77) }
                        }.toByteArray()
                        out.write(ProtoWriter.frame(pingMsg))
                        out.flush()

                        while (!s.isClosed) {
                            val frame = try { ProtoWriter.readFrame(input) } catch (_: Exception) { break }
                            val r = ProtoReader(frame)
                            while (r.hasNext()) {
                                val t = r.readTag() ?: break
                                when (r.fieldNumber(t)) {
                                    9 -> {
                                        val pr = ProtoReader(r.readBytes())
                                        while (pr.hasNext()) {
                                            val pt = pr.readTag() ?: break
                                            if (pr.fieldNumber(pt) == 1) sawPingReply.add(pr.readVarint().toInt())
                                            else pr.skipField(pr.wireType(pt))
                                        }
                                    }
                                    10 -> {
                                        val kr = ProtoReader(r.readBytes())
                                        while (kr.hasNext()) {
                                            val kt = kr.readTag() ?: break
                                            if (kr.fieldNumber(kt) == 2) receivedDirections.add(kr.readVarint().toInt())
                                            else kr.skipField(kr.wireType(kt))
                                        }
                                    }
                                    else -> r.skipField(r.wireType(t))
                                }
                            }
                        }
                    }
                } catch (_: Exception) {
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            val pairClient = AtvV2PairingClient(clientId)
            val pairDeferred = async {
                pairClient.pair(
                    host = "127.0.0.1",
                    pairingPort = pairServer.localPort,
                    onCodeRequested = { pairClient.submitHexCode(tvHexCode) }
                )
            }
            val pairRes = pairDeferred.await()
            assertTrue(pairRes is AtvPairingResult.Paired)
            val pin = (pairRes as AtvPairingResult.Paired).pinnedCertSha256

            val volumes = CopyOnWriteArrayList<VolumeState>()
            val remoteRes = AtvV2RemoteClient.connect(
                host = "127.0.0.1",
                port = remoteServer.localPort,
                identity = clientId,
                pinnedCertSha256 = pin,
                onVolumeChanged = { volumes.add(it) }
            )
            assertTrue(remoteRes is AtvConnectResult.Connected)
            val remote = (remoteRes as AtvConnectResult.Connected).client
            try {
                assertEquals("BRAVIA Fake", remoteRes.deviceModel)
                assertTrue(remote.sendKey(KeyInput.Standard(RemoteKey.DPAD_RIGHT), PressMode.TAP).isSuccess)
                assertTrue(remote.keyDown(KeyInput.Standard(RemoteKey.VOLUME_UP)).isSuccess)
                assertTrue(remote.keyUp(KeyInput.Standard(RemoteKey.VOLUME_UP)).isSuccess)

                withTimeout(2_000L) {
                    while (receivedDirections.size < 3 || sawPingReply.isEmpty() || volumes.isEmpty()) delay(20L)
                }
                assertEquals(listOf(AtvV2Messages.DIR_SHORT, AtvV2Messages.DIR_START_LONG, AtvV2Messages.DIR_END_LONG), receivedDirections.toList())
                assertEquals(listOf(77), sawPingReply.toList())
                assertEquals(VolumeState(35, 100, false), volumes.first())
            } finally {
                remote.close()
            }

            // Wrong pin must produce CertificateMismatch
            val wrongRes = AtvV2RemoteClient.connect(
                host = "127.0.0.1",
                port = remoteServer.localPort,
                identity = clientId,
                pinnedCertSha256 = "0".repeat(64)
            )
            assertTrue(wrongRes is AtvConnectResult.Failed)
            assertTrue(
                "Expected CertificateMismatch, got ${(wrongRes as AtvConnectResult.Failed).error}",
                wrongRes.error is DeckError.CertificateMismatch
            )
        } finally {
            pairServer.close()
            remoteServer.close()
            pairThread.join(500)
            remoteThread.join(500)
        }
    }

    @Test
    fun parseRemoteMessages_returnsAllEventsFromCombinedImeFrame() {
        val combined = ProtoWriter().apply {
            writeMessageField(20) {
                writeMessageField(2) {
                    writeVarintFieldAlways(1, 3)
                    writeStringField(2, "hello")
                }
            }
            writeMessageField(21) {
                writeVarintFieldAlways(1, 9)
                writeVarintFieldAlways(2, 3)
            }
        }.toByteArray()

        val events = AtvV2Messages.parseRemoteMessages(combined)
        assertEquals(2, events.size)
        val first = events[0] as AtvV2Messages.IncomingRemoteEvent.ImeFieldSync
        val second = events[1] as AtvV2Messages.IncomingRemoteEvent.ImeFieldSync
        assertEquals(null, first.imeCounter)
        assertEquals(3, first.fieldCounter)
        assertEquals("hello", first.text)
        assertEquals(9, second.imeCounter)
        assertEquals(3, second.fieldCounter)
    }

    @Test
    fun pairingClient_rejectsStatusOkWhenAckFieldMissing() = runBlocking {
        val tvId = SelfSignedCertGenerator.generate("FakeTV")
        val clientId = SelfSignedCertGenerator.generate("AdbDeckClient")
        val serverCtx = SSLContext.getInstance("TLS").apply {
            init(
                TlsContexts.buildKeyManagers(tvId),
                arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }),
                SecureRandom()
            )
        }
        val nonce = byteArrayOf(0x01, 0x02)
        val expectedAlpha = AtvV2Challenge.computeAlpha(clientId.certificate, tvId.certificate, nonce)
        val tvHexCode = "%02X%02X%02X".format(expectedAlpha[0], nonce[0], nonce[1])

        // Test each of the 4 pairing ack steps returning STATUS_OK (200) without its ack submessage.
        for (missingStep in 0..3) {
            val pairServer = (serverCtx.serverSocketFactory.createServerSocket(0, 2, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
                needClientAuth = true
            }
            val serverThread = Thread {
                try {
                    (pairServer.accept() as SSLSocket).use { s ->
                        val input = s.getInputStream()
                        val out = s.getOutputStream()
                        val ackFields = intArrayOf(11, 20, 31, 41)
                        for (step in 0..missingStep) {
                            ProtoWriter.readFrame(input)
                            val m = ProtoWriter().apply {
                                writeVarintField(1, 2)
                                writeVarintField(2, 200)
                                if (step != missingStep) {
                                    writeMessageField(ackFields[step]) {
                                        if (ackFields[step] == 11) writeStringField(1, "TV")
                                    }
                                }
                            }.toByteArray()
                            out.write(ProtoWriter.frame(m))
                            out.flush()
                        }
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true; start() }

            try {
                val client = AtvV2PairingClient(clientId)
                val res = client.pair(
                    host = "127.0.0.1",
                    pairingPort = pairServer.localPort,
                    onCodeRequested = { client.submitHexCode(tvHexCode) }
                )
                assertTrue("Step $missingStep must fail when ack field missing, got $res", res is AtvPairingResult.Failed)
                assertTrue(
                    "Step $missingStep expected PairingFailed, got $res",
                    (res as AtvPairingResult.Failed).error is DeckError.PairingFailed
                )
            } finally {
                pairServer.close()
                serverThread.join(500)
            }
        }
    }

    @Test
    fun remoteClient_handlesInterleavedPingBeforeSetActiveDuringHandshake() = runBlocking {
        val tvId = SelfSignedCertGenerator.generate("FakeTV")
        val clientId = SelfSignedCertGenerator.generate("AdbDeckClient")
        val serverCtx = SSLContext.getInstance("TLS").apply {
            init(
                TlsContexts.buildKeyManagers(tvId),
                arrayOf<TrustManager>(object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }),
                SecureRandom()
            )
        }
        val remoteServer = (serverCtx.serverSocketFactory.createServerSocket(0, 2, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
            needClientAuth = true
        }
        val pingEchoed = CopyOnWriteArrayList<Int>()
        val serverThread = Thread {
            try {
                (remoteServer.accept() as SSLSocket).use { s ->
                    val input = s.getInputStream()
                    val out = s.getOutputStream()
                    out.write(AtvV2Messages.remoteConfigure(model = "InterleavedTV", vendor = "Sony"))
                    out.flush()
                    ProtoWriter.readFrame(input) // client configure

                    // Send PingRequest BEFORE RemoteSetActive; only send RemoteSetActive after echo.
                    val pingMsg = ProtoWriter().apply {
                        writeMessageField(8) { writeVarintField(1, 99) }
                    }.toByteArray()
                    out.write(ProtoWriter.frame(pingMsg))
                    out.flush()

                    val replyFrame = ProtoWriter.readFrame(input)
                    val r = ProtoReader(replyFrame)
                    while (r.hasNext()) {
                        val t = r.readTag() ?: break
                        if (r.fieldNumber(t) == 9) {
                            val pr = ProtoReader(r.readBytes())
                            while (pr.hasNext()) {
                                val pt = pr.readTag() ?: break
                                if (pr.fieldNumber(pt) == 1) pingEchoed.add(pr.readVarint().toInt())
                                else pr.skipField(pr.wireType(pt))
                            }
                        } else {
                            r.skipField(r.wireType(t))
                        }
                    }

                    out.write(AtvV2Messages.remoteSetActive())
                    out.flush()
                    Thread.sleep(100)
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        try {
            val pin = SelfSignedCertGenerator.sha256Fingerprint(tvId.certificate)
            val res = AtvV2RemoteClient.connect(
                host = "127.0.0.1",
                port = remoteServer.localPort,
                identity = clientId,
                pinnedCertSha256 = pin
            )
            assertTrue("Expected Connected, got $res", res is AtvConnectResult.Connected)
            assertEquals(listOf(99), pingEchoed.toList())
            (res as AtvConnectResult.Connected).client.close()
        } finally {
            remoteServer.close()
            serverThread.join(500)
        }
    }

    @Test
    fun protoReader_rejectsOverflowingLengthDelimitedSize() {
        // Field 1 (wire type 2 = tag 0x0A) with varint length 0xFFFFFFFF (4 GB) on a 1-byte buffer.
        val crafted = byteArrayOf(
            0x0A,
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x0F,
            0x01
        )
        val reader = ProtoReader(crafted)
        val tag = reader.readTag()
        assertEquals(1, reader.fieldNumber(tag!!))
        var threw = false
        try {
            reader.readBytes()
        } catch (_: java.io.IOException) {
            threw = true
        }
        assertTrue(threw)
    }
}

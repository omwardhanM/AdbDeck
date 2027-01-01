package com.adbdeck.tls

import com.adbdeck.core.ports.InMemoryCertificateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import java.security.SecureRandom
import java.security.cert.X509Certificate

class SelfSignedCertTest {

    @Test
    fun generateAndPersist_createsValidSelfSignedX509V3Cert() {
        val store = InMemoryCertificateStore()
        val first = SelfSignedCertGenerator.loadOrCreate(store, commonName = "AdbDeckTest")
        val second = SelfSignedCertGenerator.loadOrCreate(store, commonName = "AdbDeckTest")

        first.certificate.checkValidity()
        first.certificate.verify(first.certificate.publicKey)
        assertEquals(3, first.certificate.version)
        assertEquals(
            SelfSignedCertGenerator.sha256Fingerprint(first.certificate),
            SelfSignedCertGenerator.sha256Fingerprint(second.certificate)
        )
    }

    @Test
    fun pinnedTrustManager_acceptsMatchingCertAndRejectsMismatch() {
        val serverId = SelfSignedCertGenerator.generate("Server")
        val otherId = SelfSignedCertGenerator.generate("Other")
        val clientId = SelfSignedCertGenerator.generate("Client")

        val serverCtx = SSLContext.getInstance("TLS").apply {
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
        val server = (serverCtx.serverSocketFactory.createServerSocket(0, 4, InetAddress.getLoopbackAddress()) as SSLServerSocket).apply {
            needClientAuth = true
        }
        val acceptThread = Thread {
            repeat(3) {
                try {
                    val s = server.accept() as SSLSocket
                    s.startHandshake()
                    s.close()
                } catch (_: Exception) {
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            // Capture during pairing
            val capture = TrustMode.CaptureForPairing()
            (TlsContexts.buildClientSslContext(clientId, capture).socketFactory
                .createSocket("127.0.0.1", server.localPort) as SSLSocket).use { s ->
                s.startHandshake()
            }
            val expectedPin = capture.capturedSha256
            assertNotNull(expectedPin)
            assertEquals(SelfSignedCertGenerator.sha256Fingerprint(serverId.certificate), expectedPin)

            // Valid pin succeeds
            (TlsContexts.buildClientSslContext(clientId, TrustMode.Pinned(expectedPin!!)).socketFactory
                .createSocket("127.0.0.1", server.localPort) as SSLSocket).use { s ->
                s.startHandshake()
            }

            // Wrong pin must fail handshake
            val wrongPin = SelfSignedCertGenerator.sha256Fingerprint(otherId.certificate)
            var rejected = false
            try {
                (TlsContexts.buildClientSslContext(clientId, TrustMode.Pinned(wrongPin)).socketFactory
                    .createSocket("127.0.0.1", server.localPort) as SSLSocket).use { s ->
                    s.startHandshake()
                }
            } catch (_: SSLHandshakeException) {
                rejected = true
            }
            assertTrue("Expected SSLHandshakeException on certificate mismatch", rejected)
        } finally {
            server.close()
            acceptThread.join(500)
        }
    }
}

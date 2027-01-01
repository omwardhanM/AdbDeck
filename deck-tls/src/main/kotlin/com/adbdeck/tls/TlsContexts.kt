package com.adbdeck.tls

import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

sealed interface TrustMode {
    /** Accepts peer certificate during an active pairing ceremony so its SHA-256 fingerprint can be pinned. */
    class CaptureForPairing : TrustMode {
        @Volatile
        var capturedSha256: String? = null
            internal set
    }

    /** Strictly requires the peer leaf certificate SHA-256 fingerprint to match the pinned value. */
    data class Pinned(val expectedSha256: String) : TrustMode
}

object TlsContexts {
    fun buildKeyManagers(identity: TlsIdentity): Array<KeyManager> {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType())
        ks.load(null, null)
        val password = CharArray(0)
        ks.setKeyEntry("adbdeck", identity.privateKey, password, arrayOf(identity.certificate))
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        kmf.init(ks, password)
        return kmf.keyManagers
    }

    fun buildTrustManager(trustMode: TrustMode): X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {
            throw UnsupportedOperationException("Client-only trust manager")
        }

        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {
            val leaf = chain?.firstOrNull()
                ?: throw CertificateException("Server presented no X.509 certificate")
            val actual = SelfSignedCertGenerator.sha256Fingerprint(leaf)
            when (trustMode) {
                is TrustMode.CaptureForPairing -> {
                    trustMode.capturedSha256 = actual
                }
                is TrustMode.Pinned -> {
                    val expectedBytes = decodeSha256Hex(trustMode.expectedSha256)
                    val actualBytes = decodeSha256Hex(actual)
                    if (expectedBytes == null || actualBytes == null || !MessageDigest.isEqual(expectedBytes, actualBytes)) {
                        throw CertificateException(
                            "Pinned certificate mismatch (expected=${trustMode.expectedSha256}, actual=$actual)"
                        )
                    }
                }
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun buildClientSslContext(
        identity: TlsIdentity,
        trustMode: TrustMode,
        protocol: String = "TLSv1.2"
    ): SSLContext {
        val ctx = SSLContext.getInstance(protocol)
        ctx.init(
            buildKeyManagers(identity),
            arrayOf<TrustManager>(buildTrustManager(trustMode)),
            SecureRandom()
        )
        return ctx
    }

    fun peerLeafCertificate(socket: SSLSocket): X509Certificate? = try {
        socket.session.peerCertificates.firstOrNull() as? X509Certificate
    } catch (_: SSLPeerUnverifiedException) {
        null
    }

    internal fun decodeSha256Hex(raw: String): ByteArray? {
        val cleaned = raw.filterNot { it == ':' || it.isWhitespace() }
        if (cleaned.length != 64) return null
        val out = ByteArray(32)
        for (i in out.indices) {
            val hi = Character.digit(cleaned[i * 2], 16)
            val lo = Character.digit(cleaned[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }
}

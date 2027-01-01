package com.adbdeck.tls

import com.adbdeck.core.ports.CertificateStoreProvider
import com.adbdeck.core.ports.StoredCertificatePair
import java.io.ByteArrayInputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.InvalidKeySpecException
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

data class TlsIdentity(
    val privateKey: PrivateKey,
    val certificate: X509Certificate
)

/**
 * Generates and persists self-signed RSA-2048 X.509 v3 certificates with zero
 * BouncyCastle dependency.
 */
object SelfSignedCertGenerator {
    private const val OID_CN = "2.5.4.3"
    private const val OID_SHA256_WITH_RSA = "1.2.840.113549.1.1.11"
    private const val OID_BASIC_CONSTRAINTS = "2.5.29.19"
    private const val OID_KEY_USAGE = "2.5.29.15"
    private val HEX_DIGITS = "0123456789abcdef".toCharArray()

    @Synchronized
    fun loadOrCreate(
        store: CertificateStoreProvider,
        commonName: String = "AdbDeck"
    ): TlsIdentity {
        store.load()?.let { stored ->
            try {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(stored.privatePkcs8))
                val cf = CertificateFactory.getInstance("X.509")
                val cert = cf.generateCertificate(ByteArrayInputStream(stored.certificateDer)) as X509Certificate
                return TlsIdentity(privateKey = priv, certificate = cert)
            } catch (_: InvalidKeySpecException) {
                // Regenerate corrupted key material cleanly
            } catch (_: CertificateException) {
                // Regenerate corrupted certificate cleanly
            } catch (_: IllegalArgumentException) {
                // Regenerate malformed encoded material cleanly
            } catch (_: ClassCastException) {
                // Regenerate non-X.509 certificate cleanly
            }
        }
        val identity = generate(commonName = commonName)
        store.save(
            StoredCertificatePair(
                privatePkcs8 = identity.privateKey.encoded,
                certificateDer = identity.certificate.encoded
            )
        )
        return identity
    }

    fun generate(
        commonName: String = "AdbDeck",
        keyBits: Int = 2048,
        validityYears: Int = 20
    ): TlsIdentity {
        require(keyBits >= 1024) { "keyBits must be >= 1024, got $keyBits" }
        require(validityYears > 0) { "validityYears must be > 0, got $validityYears" }
        val rng = SecureRandom()
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(keyBits, rng)
        val pair = kpg.generateKeyPair()

        val serialBytes = ByteArray(16).also { rng.nextBytes(it) }
        val serial = BigInteger(1, serialBytes).add(BigInteger.ONE)

        val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.add(Calendar.DAY_OF_YEAR, -1)
        val notBefore = fmt.format(cal.time)
        cal.add(Calendar.YEAR, validityYears)
        // Clamp to 2049 for strict RFC 5280 UTCTime range compliance
        if (cal.get(Calendar.YEAR) > 2049) {
            cal.set(2049, Calendar.DECEMBER, 31, 23, 59, 59)
        }
        val notAfter = fmt.format(cal.time)

        val sigAlgId = DerEncoder.sequence(
            DerEncoder.oid(OID_SHA256_WITH_RSA),
            DerEncoder.nullValue()
        )
        val name = DerEncoder.sequence(
            DerEncoder.set(
                DerEncoder.sequence(
                    DerEncoder.oid(OID_CN),
                    DerEncoder.utf8String(commonName)
                )
            )
        )
        val validity = DerEncoder.sequence(
            DerEncoder.utcTime(notBefore),
            DerEncoder.utcTime(notAfter)
        )
        val basicConstraintsExt = DerEncoder.sequence(
            DerEncoder.oid(OID_BASIC_CONSTRAINTS),
            DerEncoder.boolean(true),
            DerEncoder.octetString(DerEncoder.sequence())
        )
        // KeyUsage: digitalSignature (bit 0) | keyEncipherment (bit 2) => 0xA0, 5 unused bits
        val keyUsageExt = DerEncoder.sequence(
            DerEncoder.oid(OID_KEY_USAGE),
            DerEncoder.boolean(true),
            DerEncoder.octetString(DerEncoder.bitString(byteArrayOf(0xA0.toByte()), unusedBits = 5))
        )
        val extensions = DerEncoder.explicitTag(
            3,
            DerEncoder.sequence(basicConstraintsExt, keyUsageExt)
        )
        val tbs = DerEncoder.sequence(
            DerEncoder.explicitTag(0, DerEncoder.integer(2)), // v3
            DerEncoder.integer(serial),
            sigAlgId,
            name,
            validity,
            name,
            pair.public.encoded,
            extensions
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(pair.private)
        signer.update(tbs)
        val signatureBytes = signer.sign()

        val certDer = DerEncoder.sequence(
            tbs,
            sigAlgId,
            DerEncoder.bitString(signatureBytes, unusedBits = 0)
        )
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        return TlsIdentity(privateKey = pair.private, certificate = cert)
    }

    fun sha256Fingerprint(certificate: java.security.cert.Certificate): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
        val hex = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hex[i * 2] = HEX_DIGITS[v ushr 4]
            hex[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(hex)
    }
}

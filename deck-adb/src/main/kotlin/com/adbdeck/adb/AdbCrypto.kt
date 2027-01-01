package com.adbdeck.adb

import com.adbdeck.core.ports.KeyStoreProvider
import com.adbdeck.core.ports.StoredKeyPair
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.InvalidKeySpecException
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * Manages the persistent 2048-bit RSA identity for ADB over TCP/IP authentication.
 *
 * Android's `adbd` calls `RSA_verify(NID_sha1, token, 20, ...)` directly on the
 * 20-byte AUTH token without hashing it again, so we encrypt the ASN.1 SHA-1
 * DigestInfo prefix concatenated with the raw token using `RSA/ECB/PKCS1Padding`.
 */
class AdbCrypto private constructor(private val keyPair: KeyPair) {

    fun signToken(token: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, keyPair.private)
        val payload = if (token.size == 20) SHA1_DIGEST_INFO_PREFIX + token else token
        return cipher.doFinal(payload)
    }

    fun encodeAdbPublicKeyBytes(label: String = DEFAULT_KEY_LABEL): ByteArray {
        val structBytes = buildAdbPublicKeyStruct(keyPair.public as RSAPublicKey)
        val b64 = encodeBase64(structBytes)
        return "$b64 $label\u0000".toByteArray(Charsets.UTF_8)
    }

    fun exportKeyPair(): StoredKeyPair =
        StoredKeyPair(
            privatePkcs8 = keyPair.private.encoded,
            publicX509 = keyPair.public.encoded
        )

    companion object {
        private const val KEY_BITS = 2048
        private const val RSA_WORDS = KEY_BITS / 32 // 64
        const val DEFAULT_KEY_LABEL = "AdbDeck@android"

        // DER DigestInfo prefix for SHA-1 (OID 1.3.14.3.2.26, 20-byte digest)
        val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
            0x30, 0x21,
            0x30, 0x09,
            0x06, 0x05, 0x2B, 0x0E, 0x03, 0x02, 0x1A,
            0x05, 0x00,
            0x04, 0x14
        )

        @Synchronized
        fun loadOrCreate(store: KeyStoreProvider): AdbCrypto {
            store.load()?.let { stored ->
                try {
                    return fromEncoded(stored)
                } catch (_: InvalidKeySpecException) {
                    // Fall through to regenerate corrupted key material cleanly
                } catch (_: IllegalArgumentException) {
                    // Fall through to regenerate invalid key material cleanly
                }
            }
            val generator = KeyPairGenerator.getInstance("RSA")
            generator.initialize(KEY_BITS)
            val pair = generator.generateKeyPair()
            store.save(
                StoredKeyPair(
                    privatePkcs8 = pair.private.encoded,
                    publicX509 = pair.public.encoded
                )
            )
            return AdbCrypto(pair)
        }

        fun importKeyPair(store: KeyStoreProvider, stored: StoredKeyPair): AdbCrypto {
            val crypto = fromEncoded(stored)
            store.save(stored)
            return crypto
        }

        fun fromEncoded(stored: StoredKeyPair): AdbCrypto {
            val factory = KeyFactory.getInstance("RSA")
            val privKey: PrivateKey = factory.generatePrivate(PKCS8EncodedKeySpec(stored.privatePkcs8))
            val pubKey: PublicKey = factory.generatePublic(X509EncodedKeySpec(stored.publicX509))
            require(pubKey is RSAPublicKey) { "ADB key must be an RSA public key" }
            require(privKey is RSAPrivateKey) { "ADB key must be an RSA private key" }
            require(pubKey.modulus.bitLength() == KEY_BITS) {
                "ADB RSA key must be $KEY_BITS bits, got ${pubKey.modulus.bitLength()}"
            }
            require(pubKey.modulus == privKey.modulus) {
                "ADB public and private RSA keys do not match"
            }
            return AdbCrypto(KeyPair(pubKey, privKey))
        }

        fun fromKeyPair(keyPair: KeyPair): AdbCrypto {
            val pub = keyPair.public
            val priv = keyPair.private
            require(pub is RSAPublicKey) { "ADB key must be an RSA public key" }
            require(priv is RSAPrivateKey) { "ADB key must be an RSA private key" }
            require(pub.modulus.bitLength() == KEY_BITS) {
                "ADB RSA key must be $KEY_BITS bits, got ${pub.modulus.bitLength()}"
            }
            require(pub.modulus == priv.modulus) {
                "ADB public and private RSA keys do not match"
            }
            return AdbCrypto(keyPair)
        }

        /**
         * Encodes the 524-byte `RSAPublicKey` structure expected by AOSP `adbd`:
         * `[len (4B), n0inv (4B), n[64] (256B), rr[64] (256B), exponent (4B)]`.
         */
        fun buildAdbPublicKeyStruct(publicKey: RSAPublicKey): ByteArray {
            val modulus = publicKey.modulus
            val r32 = BigInteger.ONE.shiftLeft(32)
            val r = BigInteger.ONE.shiftLeft(KEY_BITS)
            val rr = r.multiply(r).mod(modulus)
            val n0 = modulus.mod(r32)
            val n0inv = r32.subtract(n0.modInverse(r32)).toInt()

            val buf = ByteBuffer.allocate(4 + 4 + RSA_WORDS * 4 + RSA_WORDS * 4 + 4)
                .order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(RSA_WORDS)
            buf.putInt(n0inv)
            writeLimbsLittleEndian(buf, modulus, r32)
            writeLimbsLittleEndian(buf, rr, r32)
            buf.putInt(publicKey.publicExponent.toInt())
            return buf.array()
        }

        private fun writeLimbsLittleEndian(buf: ByteBuffer, value: BigInteger, r32: BigInteger) {
            var remaining = value
            repeat(RSA_WORDS) {
                buf.putInt(remaining.mod(r32).toInt())
                remaining = remaining.shiftRight(32)
            }
        }

        private val BASE64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()

        fun encodeBase64(data: ByteArray): String {
            if (data.isEmpty()) return ""
            val out = StringBuilder(((data.size + 2) / 3) * 4)
            var i = 0
            while (i < data.size) {
                val b0 = data[i++].toInt() and 0xFF
                val hasB1 = i < data.size
                val b1 = if (hasB1) data[i++].toInt() and 0xFF else 0
                val hasB2 = i < data.size
                val b2 = if (hasB2) data[i++].toInt() and 0xFF else 0

                val triple = (b0 shl 16) or (b1 shl 8) or b2
                out.append(BASE64_ALPHABET[(triple ushr 18) and 0x3F])
                out.append(BASE64_ALPHABET[(triple ushr 12) and 0x3F])
                out.append(if (hasB1) BASE64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
                out.append(if (hasB2) BASE64_ALPHABET[triple and 0x3F] else '=')
            }
            return out.toString()
        }
    }
}

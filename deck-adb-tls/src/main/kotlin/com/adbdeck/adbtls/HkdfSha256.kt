package com.adbdeck.adbtls

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * RFC 5869 HKDF-SHA256 key derivation (pure JDK, zero external deps).
 */
object HkdfSha256 {
    private const val HASH_LEN = 32
    private val ZERO_SALT = ByteArray(HASH_LEN)

    fun derive(
        ikm: ByteArray,
        info: ByteArray,
        length: Int,
        salt: ByteArray = ZERO_SALT
    ): ByteArray {
        require(length in 1..(255 * HASH_LEN)) { "Invalid HKDF output length: $length" }
        val prk = hmac(if (salt.isEmpty()) ZERO_SALT else salt, ikm)
        val out = ByteArray(length)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            mac.reset()
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val copy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, copy)
            offset += copy
            counter++
        }
        return out
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }
}

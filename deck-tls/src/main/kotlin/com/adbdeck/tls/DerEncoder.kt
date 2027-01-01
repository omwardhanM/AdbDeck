package com.adbdeck.tls

import java.io.ByteArrayOutputStream
import java.math.BigInteger

/**
 * Minimal ASN.1 DER encoder (pure Kotlin, zero external dependencies) sufficient
 * for building RFC 5280 self-signed X.509 v3 certificates.
 */
object DerEncoder {
    private const val TAG_BOOLEAN = 0x01
    private const val TAG_INTEGER = 0x02
    private const val TAG_BIT_STRING = 0x03
    private const val TAG_OCTET_STRING = 0x04
    private const val TAG_NULL = 0x05
    private const val TAG_OID = 0x06
    private const val TAG_UTF8_STRING = 0x0C
    private const val TAG_UTC_TIME = 0x17
    private const val TAG_SEQUENCE = 0x30
    private const val TAG_SET = 0x31

    fun sequence(vararg elements: ByteArray): ByteArray = tlv(TAG_SEQUENCE, concat(*elements))
    fun set(vararg elements: ByteArray): ByteArray = tlv(TAG_SET, concat(*elements))
    fun explicitTag(tagNumber: Int, content: ByteArray): ByteArray {
        require(tagNumber in 0..30) { "DER explicit tag number must be in 0..30, got $tagNumber" }
        return tlv(0xA0 or tagNumber, content)
    }
    fun boolean(value: Boolean): ByteArray = tlv(TAG_BOOLEAN, byteArrayOf(if (value) 0xFF.toByte() else 0x00))
    fun integer(value: BigInteger): ByteArray = tlv(TAG_INTEGER, value.toByteArray())
    fun integer(value: Long): ByteArray = integer(BigInteger.valueOf(value))
    fun bitString(bytes: ByteArray, unusedBits: Int = 0): ByteArray {
        require(unusedBits in 0..7) { "DER bitString unusedBits must be in 0..7, got $unusedBits" }
        val body = ByteArray(bytes.size + 1)
        body[0] = unusedBits.toByte()
        System.arraycopy(bytes, 0, body, 1, bytes.size)
        return tlv(TAG_BIT_STRING, body)
    }
    fun octetString(bytes: ByteArray): ByteArray = tlv(TAG_OCTET_STRING, bytes)
    fun nullValue(): ByteArray = byteArrayOf(TAG_NULL.toByte(), 0x00)
    fun utf8String(value: String): ByteArray = tlv(TAG_UTF8_STRING, value.toByteArray(Charsets.UTF_8))
    fun utcTime(formatted: String): ByteArray = tlv(TAG_UTC_TIME, formatted.toByteArray(Charsets.US_ASCII))

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        require(arcs.size >= 2) { "OID must have at least 2 arcs" }
        require(arcs[0] in 0L..2L) { "OID first arc must be in 0..2, got ${arcs[0]}" }
        require(arcs[1] >= 0L && (arcs[0] == 2L || arcs[1] < 40L)) { "Invalid OID second arc: ${arcs[1]}" }
        require(arcs.all { it >= 0L }) { "OID arcs must be non-negative" }
        val out = ByteArrayOutputStream()
        writeBase128(out, arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            writeBase128(out, arcs[i])
        }
        return tlv(TAG_OID, out.toByteArray())
    }

    fun concat(vararg arrays: ByteArray): ByteArray {
        var total = 0
        for (a in arrays) total += a.size
        val out = ByteArray(total)
        var pos = 0
        for (a in arrays) {
            System.arraycopy(a, 0, out, pos, a.size)
            pos += a.size
        }
        return out
    }

    private fun writeBase128(out: ByteArrayOutputStream, value: Long) {
        if (value == 0L) {
            out.write(0)
            return
        }
        val tmp = ByteArray(10)
        var idx = tmp.size
        var v = value
        tmp[--idx] = (v and 0x7F).toByte()
        v = v ushr 7
        while (v > 0L) {
            tmp[--idx] = ((v and 0x7F) or 0x80).toByte()
            v = v ushr 7
        }
        out.write(tmp, idx, tmp.size - idx)
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(2 + content.size + 4)
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            len <= 0xFFFFFF -> {
                out.write(0x83)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x84)
                out.write((len ushr 24) and 0xFF)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }
}

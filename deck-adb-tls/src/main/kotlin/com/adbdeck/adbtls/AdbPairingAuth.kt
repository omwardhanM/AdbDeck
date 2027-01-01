package com.adbdeck.adbtls

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

data class PairingPacket(val version: Byte, val type: Byte, val payload: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PairingPacket) return false
        return version == other.version && type == other.type && payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int = (version * 31 + type) * 31 + payload.contentHashCode()
}

/**
 * Framing and AES-128-GCM cipher matching AOSP `adb/pairing_auth/pairing_auth.cpp`
 * and `pairing_connection.cpp`.
 */
object AdbPairingWire {
    const val HEADER_VERSION: Byte = 1
    const val TYPE_SPAKE2_MSG: Byte = 0
    const val TYPE_PEER_INFO: Byte = 1

    const val PEER_INFO_TYPE_RSA_PUB_KEY: Byte = 0
    const val PEER_INFO_TYPE_DEVICE_GUID: Byte = 1
    const val PEER_INFO_DATA_SIZE = 8192
    const val PEER_INFO_SIZE = 1 + PEER_INFO_DATA_SIZE

    const val HEADER_SIZE = 6
    const val EXPORTER_LABEL = "adb-label"
    const val EXPORTER_LENGTH = 64
    val CLIENT_NAME: ByteArray = "adb pair client\u0000".toByteArray(Charsets.UTF_8)
    val SERVER_NAME: ByteArray = "adb pair server\u0000".toByteArray(Charsets.UTF_8)
    val HKDF_INFO: ByteArray = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.UTF_8)

    fun encodePacket(type: Byte, payload: ByteArray, version: Byte = HEADER_VERSION): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size).order(ByteOrder.BIG_ENDIAN)
        buf.put(version)
        buf.put(type)
        buf.putInt(payload.size)
        buf.put(payload)
        return buf.array()
    }

    @Throws(IOException::class)
    fun readPacket(input: InputStream, maxPayloadBytes: Int = 32 * 1024): PairingPacket {
        val hdr = readFully(input, HEADER_SIZE)
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
        val version = bb.get()
        val type = bb.get()
        val length = bb.int
        if (length < 0 || length > maxPayloadBytes) {
            throw IOException("Invalid pairing packet length: $length")
        }
        val payload = if (length > 0) readFully(input, length) else ByteArray(0)
        return PairingPacket(version, type, payload)
    }

    fun encodePeerInfo(type: Byte, data: ByteArray): ByteArray {
        require(data.size <= PEER_INFO_DATA_SIZE) { "PeerInfo payload exceeds $PEER_INFO_DATA_SIZE bytes" }
        val out = ByteArray(PEER_INFO_SIZE)
        out[0] = type
        System.arraycopy(data, 0, out, 1, data.size)
        return out
    }

    fun decodePeerInfo(bytes: ByteArray): Pair<Byte, String> {
        require(bytes.size == PEER_INFO_SIZE) { "Expected $PEER_INFO_SIZE-byte PeerInfo, got ${bytes.size}" }
        val type = bytes[0]
        val end = bytes.indexOfFrom(1, 0.toByte()).let { if (it < 0) bytes.size else it }
        return type to bytes.copyOfRange(1, end).toString(Charsets.UTF_8)
    }

    private fun ByteArray.indexOfFrom(start: Int, value: Byte): Int {
        for (i in start until size) if (this[i] == value) return i
        return -1
    }

    private fun readFully(input: InputStream, size: Int): ByteArray {
        val out = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val read = input.read(out, offset, size - offset)
            if (read < 0) throw EOFException("Pairing stream closed ($offset/$size)")
            offset += read
        }
        return out
    }
}

class AdbPairingCipher(spake2KeyMaterial: ByteArray) {
    private val key = SecretKeySpec(
        HkdfSha256.derive(ikm = spake2KeyMaterial, info = AdbPairingWire.HKDF_INFO, length = 16),
        "AES"
    )
    private var sendSeq = 0L
    private var recvSeq = 0L

    fun encrypt(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonceFor(sendSeq++)))
        return cipher.doFinal(plaintext)
    }

    fun decrypt(ciphertext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonceFor(recvSeq++)))
        return cipher.doFinal(ciphertext)
    }

    private fun nonceFor(seq: Long): ByteArray {
        val nonce = ByteArray(12)
        ByteBuffer.wrap(nonce).order(ByteOrder.LITTLE_ENDIAN).putLong(seq)
        return nonce
    }
}

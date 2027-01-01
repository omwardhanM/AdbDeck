package com.adbdeck.atvv2

import com.adbdeck.core.validation.EndpointParser
import java.security.MessageDigest
import java.security.cert.Certificate
import java.security.interfaces.RSAPublicKey

/**
 * Polo / Android TV Remote v2 pairing challenge computation.
 *
 * The TV displays 6 hex characters (3 bytes): `alpha[0]` (1 byte) concatenated
 * with `nonce` (2 bytes). Unlike `ADB Remote` (which sliced off the first byte),
 * we verify `alpha[0]` locally before sending the full SHA-256 `alpha`.
 */
object AtvV2Challenge {

    fun computeAlpha(
        clientCert: Certificate,
        serverCert: Certificate,
        nonce: ByteArray
    ): ByteArray {
        val clientKey = clientCert.publicKey as? RSAPublicKey
            ?: throw IllegalArgumentException("Client certificate must use RSA public key")
        val serverKey = serverCert.publicKey as? RSAPublicKey
            ?: throw IllegalArgumentException("Server certificate must use RSA public key")

        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(stripLeadingZeroes(clientKey.modulus.abs().toByteArray()))
        digest.update(stripLeadingZeroes(clientKey.publicExponent.abs().toByteArray()))
        digest.update(stripLeadingZeroes(serverKey.modulus.abs().toByteArray()))
        digest.update(stripLeadingZeroes(serverKey.publicExponent.abs().toByteArray()))
        digest.update(nonce)
        return digest.digest()
    }

    /**
     * Validates a 6-character hex code shown on the TV screen and returns the
     * 32-byte `alpha` secret to send in `PairingSecret`, or `null` if invalid.
     */
    fun verifyAndComputeSecret(
        rawHexCode: String,
        clientCert: Certificate,
        serverCert: Certificate
    ): ByteArray? {
        val clean = rawHexCode.trim().replace("-", "").replace(" ", "").uppercase()
        if (!EndpointParser.isValidHexCode(clean, length = 6)) return null
        val bytes = hexToBytes(clean) ?: return null
        val checkByte = bytes[0]
        val nonce = bytes.copyOfRange(1, 3)
        val alpha = computeAlpha(clientCert, serverCert, nonce)
        if (alpha[0] != checkByte) return null
        return alpha
    }

    internal fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun stripLeadingZeroes(input: ByteArray): ByteArray {
        var offset = 0
        while (offset < input.size - 1 && input[offset] == 0.toByte()) {
            offset++
        }
        return if (offset == 0) input else input.copyOfRange(offset, input.size)
    }
}

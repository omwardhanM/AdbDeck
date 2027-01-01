package com.adbdeck.adbtls

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure-Kotlin Edwards25519 SPAKE2 matching BoringSSL `crypto/curve25519/spake25519.c`
 * as used by AOSP `adbd` Wireless Debugging pairing.
 */
class Spake25519 private constructor(
    private val role: Role,
    private val myName: ByteArray,
    private val theirName: ByteArray,
    private val passwordHash: ByteArray,
    private val passwordScalar: BigInteger,
    private val privateScalar: BigInteger
) {
    enum class Role { ALICE, BOB }

    private var myMsg: ByteArray? = null

    fun generateMessage(): ByteArray {
        val blind = if (role == Role.ALICE) M_POINT else N_POINT
        val pub = Ed25519.add(
            Ed25519.scalarMul(Ed25519.BASE, privateScalar),
            Ed25519.scalarMul(blind, passwordScalar)
        )
        return Ed25519.encodePoint(pub).also { myMsg = it }
    }

    fun processMessage(theirMsg: ByteArray): ByteArray {
        val mine = myMsg ?: throw IllegalStateException("generateMessage() must be called first")
        require(theirMsg.size == 32) { "SPAKE2 message must be 32 bytes" }
        val peerPoint = Ed25519.decodePoint(theirMsg)
            ?: throw IllegalArgumentException("Invalid Ed25519 point in SPAKE2 peer message")

        val peerBlind = if (role == Role.ALICE) N_POINT else M_POINT
        val unblinded = Ed25519.add(
            peerPoint,
            Ed25519.negate(Ed25519.scalarMul(peerBlind, passwordScalar))
        )
        val dh = Ed25519.scalarMul(unblinded, privateScalar)
        if (Ed25519.isIdentity(dh)) {
            throw IllegalArgumentException("SPAKE2 shared point is identity (small-order peer message)")
        }
        val dhBytes = Ed25519.encodePoint(dh)

        val digest = MessageDigest.getInstance("SHA-512")
        fun updateLp(bytes: ByteArray) {
            val len = bytes.size.toLong()
            val le = ByteArray(8)
            for (i in 0 until 8) le[i] = ((len ushr (i * 8)) and 0xFFL).toByte()
            digest.update(le)
            digest.update(bytes)
        }

        if (role == Role.ALICE) {
            updateLp(myName)
            updateLp(theirName)
            updateLp(mine)
            updateLp(theirMsg)
        } else {
            updateLp(theirName)
            updateLp(myName)
            updateLp(theirMsg)
            updateLp(mine)
        }
        updateLp(dhBytes)
        updateLp(passwordHash)
        return digest.digest()
    }

    companion object {
        private val M_BYTES = hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e")
        private val N_BYTES = hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778")

        private val M_POINT by lazy { Ed25519.decodePoint(M_BYTES)!! }
        private val N_POINT by lazy { Ed25519.decodePoint(N_BYTES)!! }

        fun create(
            role: Role,
            myName: ByteArray,
            theirName: ByteArray,
            password: ByteArray,
            random: SecureRandom = SecureRandom()
        ): Spake25519 {
            val privBytes = ByteArray(32).also(random::nextBytes)
            return createWithPrivateKey(role, myName, theirName, password, privBytes)
        }

        internal fun createWithPrivateKey(
            role: Role,
            myName: ByteArray,
            theirName: ByteArray,
            password: ByteArray,
            rawPrivateKey32: ByteArray
        ): Spake25519 {
            require(rawPrivateKey32.size == 32) { "Private key must be 32 bytes" }
            val clamped = rawPrivateKey32.copyOf()
            clamped[0] = (clamped[0].toInt() and 248).toByte()
            clamped[31] = ((clamped[31].toInt() and 63) or 64).toByte()
            val privScalar = fromLittleEndian(clamped)

            val pwHash = MessageDigest.getInstance("SHA-512").digest(password)
            var pwScalar = fromLittleEndian(pwHash).mod(Ed25519.ORDER_L)
            // BoringSSL cofactor clearing: add ORDER_L until bottom 3 bits are zero (still ≡ mod L).
            while (pwScalar.testBit(0) || pwScalar.testBit(1) || pwScalar.testBit(2)) {
                pwScalar = pwScalar.add(Ed25519.ORDER_L)
            }
            return Spake25519(role, myName, theirName, pwHash, pwScalar, privScalar)
        }

        private fun fromLittleEndian(bytes: ByteArray): BigInteger {
            val be = ByteArray(bytes.size)
            for (i in bytes.indices) be[i] = bytes[bytes.size - 1 - i]
            return BigInteger(1, be)
        }

        private fun hex(s: String): ByteArray {
            val out = ByteArray(s.length / 2)
            for (i in out.indices) {
                out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return out
        }
    }
}

/**
 * Complete extended-coordinate Twisted Edwards25519 arithmetic (`a = -1`).
 */
internal object Ed25519 {
    val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    val ORDER_L: BigInteger = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val TWO = BigInteger.valueOf(2)
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P))
        .mod(P)
    private val TWO_D: BigInteger = TWO.multiply(D).mod(P)
    private val SQRT_M1: BigInteger = TWO.modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val P_MINUS_5_OVER_8: BigInteger = P.subtract(BigInteger.valueOf(5)).shiftRight(3)

    data class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    val BASE: Point by lazy {
        val y = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
        val x = recoverX(y, signBit = 0) ?: error("Invalid Ed25519 basepoint")
        Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    fun add(p1: Point, p2: Point): Point {
        val a = p1.y.subtract(p1.x).multiply(p2.y.subtract(p2.x)).mod(P)
        val b = p1.y.add(p1.x).multiply(p2.y.add(p2.x)).mod(P)
        val c = p1.t.multiply(TWO_D).multiply(p2.t).mod(P)
        val d = p1.z.multiply(TWO).multiply(p2.z).mod(P)
        val e = b.subtract(a).mod(P)
        val f = d.subtract(c).mod(P)
        val g = d.add(c).mod(P)
        val h = b.add(a).mod(P)
        return Point(
            x = e.multiply(f).mod(P),
            y = g.multiply(h).mod(P),
            z = f.multiply(g).mod(P),
            t = e.multiply(h).mod(P)
        )
    }

    fun negate(p: Point): Point = Point(
        x = P.subtract(p.x).mod(P),
        y = p.y,
        z = p.z,
        t = P.subtract(p.t).mod(P)
    )

    fun scalarMul(point: Point, scalar: BigInteger): Point {
        var acc = IDENTITY
        var cur = point
        var k = scalar
        while (k.signum() > 0) {
            if (k.testBit(0)) {
                acc = add(acc, cur)
            }
            cur = add(cur, cur)
            k = k.shiftRight(1)
        }
        return acc
    }

    fun isIdentity(p: Point): Boolean {
        val invZ = p.z.modInverse(P)
        val ax = p.x.multiply(invZ).mod(P)
        val ay = p.y.multiply(invZ).mod(P)
        return ax == BigInteger.ZERO && ay == BigInteger.ONE
    }

    fun encodePoint(p: Point): ByteArray {
        val invZ = p.z.modInverse(P)
        val ax = p.x.multiply(invZ).mod(P)
        val ay = p.y.multiply(invZ).mod(P)
        val be = ay.toByteArray()
        val out = ByteArray(32)
        // Convert big-endian BigInteger bytes to 32-byte little-endian
        for (i in be.indices) {
            val idxFromEnd = be.size - 1 - i
            if (idxFromEnd < 32) {
                out[idxFromEnd] = be[i]
            }
        }
        if (ax.testBit(0)) {
            out[31] = (out[31].toInt() or 0x80).toByte()
        }
        return out
    }

    fun decodePoint(encoded: ByteArray): Point? {
        if (encoded.size != 32) return null
        val signBit = (encoded[31].toInt() ushr 7) and 1
        val copy = encoded.copyOf()
        copy[31] = (copy[31].toInt() and 0x7F).toByte()
        val be = ByteArray(32)
        for (i in 0 until 32) be[i] = copy[31 - i]
        val y = BigInteger(1, be)
        if (y >= P) return null
        val x = recoverX(y, signBit) ?: return null
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun recoverX(y: BigInteger, signBit: Int): BigInteger? {
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val v3 = v.multiply(v).multiply(v).mod(P)
        val v7 = v3.multiply(v3).multiply(v).mod(P)
        var x = u.multiply(v3).multiply(u.multiply(v7).mod(P).modPow(P_MINUS_5_OVER_8, P)).mod(P)
        val check = v.multiply(x).multiply(x).mod(P)
        if (check != u) {
            if (check == P.subtract(u).mod(P)) {
                x = x.multiply(SQRT_M1).mod(P)
            } else {
                return null
            }
        }
        if (x == BigInteger.ZERO && signBit == 1) return null
        if ((x.testBit(0) && signBit == 0) || (!x.testBit(0) && signBit == 1)) {
            x = P.subtract(x)
        }
        return x
    }
}

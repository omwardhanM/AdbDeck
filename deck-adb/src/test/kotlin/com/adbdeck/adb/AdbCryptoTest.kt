package com.adbdeck.adb

import com.adbdeck.core.ports.InMemoryKeyStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import javax.crypto.Cipher

class AdbCryptoTest {

    @Test
    fun buildStructAndSignToken_matchesAospSpec() {
        val gen = KeyPairGenerator.getInstance("RSA")
        gen.initialize(2048)
        val pair = gen.generateKeyPair()
        val pub = pair.public as RSAPublicKey

        val structBytes = AdbCrypto.buildAdbPublicKeyStruct(pub)
        assertEquals(524, structBytes.size)

        val buf = ByteBuffer.wrap(structBytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(64, buf.int)
        val n0inv = buf.int.toLong() and 0xFFFFFFFFL
        val n0 = pub.modulus.mod(BigInteger.ONE.shiftLeft(32)).toLong()
        val r32 = 1L shl 32
        val product = BigInteger.valueOf(n0)
            .multiply(BigInteger.valueOf(n0inv))
            .mod(BigInteger.valueOf(r32))
            .toLong()
        assertEquals(r32 - 1L, product)

        buf.position(520)
        assertEquals(pub.publicExponent.toInt(), buf.int)

        val crypto = AdbCrypto.fromKeyPair(pair)
        val token = ByteArray(20) { (it + 3).toByte() }
        val signature = crypto.signToken(token)

        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.DECRYPT_MODE, pub)
        val decrypted = cipher.doFinal(signature)
        assertArrayEquals(AdbCrypto.SHA1_DIGEST_INFO_PREFIX + token, decrypted)
    }

    @Test
    fun loadOrCreateAndImport_persistsIdentity() {
        val store1 = InMemoryKeyStore()
        val first = AdbCrypto.loadOrCreate(store1)
        val second = AdbCrypto.loadOrCreate(store1)
        assertArrayEquals(first.encodeAdbPublicKeyBytes(), second.encodeAdbPublicKeyBytes())
        assertTrue(first.encodeAdbPublicKeyBytes().toString(Charsets.UTF_8).endsWith("AdbDeck@android\u0000"))

        val store2 = InMemoryKeyStore()
        val imported = AdbCrypto.importKeyPair(store2, first.exportKeyPair())
        assertArrayEquals(first.encodeAdbPublicKeyBytes(), imported.encodeAdbPublicKeyBytes())
    }
}

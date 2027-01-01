package com.adbdeck.android

import com.adbdeck.core.ports.CertificateStoreProvider
import com.adbdeck.core.ports.KeyStoreProvider
import com.adbdeck.core.ports.StoredCertificatePair
import com.adbdeck.core.ports.StoredKeyPair
import com.adbdeck.core.ports.TextStorage
import java.io.File
import java.io.FileOutputStream

class AndroidKeyStoreProvider(private val directory: File) : KeyStoreProvider {

    private val privFile get() = File(directory, "adbkey.pk8")
    private val pubFile get() = File(directory, "adbkey.x509")

    override fun load(): StoredKeyPair? {
        if (!privFile.exists() || !pubFile.exists()) return null
        return try {
            StoredKeyPair(
                privatePkcs8 = privFile.readBytes(),
                publicX509 = pubFile.readBytes()
            )
        } catch (_: Exception) {
            null
        }
    }

    override fun save(pair: StoredKeyPair) {
        if (!directory.exists()) directory.mkdirs()
        writeAtomic(privFile, pair.privatePkcs8, ownerOnly = true)
        writeAtomic(pubFile, pair.publicX509, ownerOnly = false)
    }
}

class AndroidCertificateStoreProvider(private val directory: File) : CertificateStoreProvider {

    private val keyFile get() = File(directory, "client.pk8")
    private val certFile get() = File(directory, "client.der")

    override fun load(): StoredCertificatePair? {
        if (!keyFile.exists() || !certFile.exists()) return null
        return try {
            StoredCertificatePair(
                privatePkcs8 = keyFile.readBytes(),
                certificateDer = certFile.readBytes()
            )
        } catch (_: Exception) {
            null
        }
    }

    override fun save(pair: StoredCertificatePair) {
        if (!directory.exists()) directory.mkdirs()
        writeAtomic(keyFile, pair.privatePkcs8, ownerOnly = true)
        writeAtomic(certFile, pair.certificateDer, ownerOnly = false)
    }
}

class AndroidAtomicTextStorage(private val file: File) : TextStorage {
    override fun read(): String? {
        if (!file.exists()) return null
        return try {
            file.readText(Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    override fun write(content: String) {
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        writeAtomic(file, content.toByteArray(Charsets.UTF_8), ownerOnly = true)
    }
}

private fun writeAtomic(target: File, bytes: ByteArray, ownerOnly: Boolean) {
    val tmp = File(target.parentFile, "${target.name}.tmp")
    try {
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            out.fd.sync()
        }
        if (ownerOnly) {
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
        }
        if (!tmp.renameTo(target)) {
            FileOutputStream(target).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (ownerOnly) {
                target.setReadable(false, false)
                target.setReadable(true, true)
                target.setWritable(false, false)
                target.setWritable(true, true)
            }
            tmp.delete()
        }
    } catch (e: Exception) {
        tmp.delete()
        throw e
    }
}

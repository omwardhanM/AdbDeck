package com.adbdeck.android

import android.os.Build
import com.adbdeck.core.ports.CertificateStoreProvider
import com.adbdeck.core.ports.KeyStoreProvider
import com.adbdeck.core.ports.StoredCertificatePair
import com.adbdeck.core.ports.StoredKeyPair
import com.adbdeck.core.ports.TextStorage
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

class AndroidKeyStoreProvider(private val directory: File) : KeyStoreProvider {

    private val lock = Any()
    private val privFile get() = File(directory, "adbkey.pk8")
    private val pubFile get() = File(directory, "adbkey.x509")

    override fun load(): StoredKeyPair? = synchronized(lock) {
        if (!privFile.exists() || !pubFile.exists()) return null
        return try {
            StoredKeyPair(
                privatePkcs8 = privFile.readBytes(),
                publicX509 = pubFile.readBytes()
            )
        } catch (_: FileNotFoundException) {
            null
        }
    }

    override fun save(pair: StoredKeyPair) = synchronized(lock) {
        if (!directory.exists()) directory.mkdirs()
        writeAtomic(privFile, pair.privatePkcs8, ownerOnly = true)
        writeAtomic(pubFile, pair.publicX509, ownerOnly = false)
    }
}

class AndroidCertificateStoreProvider(private val directory: File) : CertificateStoreProvider {

    private val lock = Any()
    private val keyFile get() = File(directory, "client.pk8")
    private val certFile get() = File(directory, "client.der")

    override fun load(): StoredCertificatePair? = synchronized(lock) {
        if (!keyFile.exists() || !certFile.exists()) return null
        return try {
            StoredCertificatePair(
                privatePkcs8 = keyFile.readBytes(),
                certificateDer = certFile.readBytes()
            )
        } catch (_: FileNotFoundException) {
            null
        }
    }

    override fun save(pair: StoredCertificatePair) = synchronized(lock) {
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
        } catch (_: FileNotFoundException) {
            null
        }
    }

    override fun write(content: String) {
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        writeAtomic(file, content.toByteArray(Charsets.UTF_8), ownerOnly = true)
    }
}

private val fileLocks = ConcurrentHashMap<String, Any>()

private fun writeAtomic(target: File, bytes: ByteArray, ownerOnly: Boolean) {
    val parent = target.parentFile ?: throw IOException("Target has no parent directory: ${target.path}")
    val lock = fileLocks.computeIfAbsent(target.canonicalPath) { Any() }
    synchronized(lock) {
        val tmp = File.createTempFile("${target.name}.", ".tmp", parent)
        try {
            if (ownerOnly) {
                tmp.setReadable(false, false)
                tmp.setReadable(true, true)
                tmp.setWritable(false, false)
                tmp.setWritable(true, true)
            }
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    Files.move(
                        tmp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: IOException) {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } else if (!tmp.renameTo(target)) {
                throw IOException("Failed to atomically replace ${target.name}")
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }
}

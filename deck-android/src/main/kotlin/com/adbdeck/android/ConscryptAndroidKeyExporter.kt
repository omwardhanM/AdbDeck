package com.adbdeck.android

import com.adbdeck.adbtls.TlsKeyExporter
import com.adbdeck.tls.TlsContexts
import com.adbdeck.tls.TlsIdentity
import com.adbdeck.tls.TrustMode
import org.conscrypt.Conscrypt
import java.security.Provider
import java.security.SecureRandom
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager

class ConscryptAndroidKeyExporter : TlsKeyExporter {
    private val provider: Provider by lazy { Conscrypt.newProvider() }

    override fun createTls13Context(identity: TlsIdentity, trustMode: TrustMode): SSLContext {
        val ctx = SSLContext.getInstance("TLSv1.3", provider)
        ctx.init(
            TlsContexts.buildKeyManagers(identity),
            arrayOf<TrustManager>(TlsContexts.buildTrustManager(trustMode)),
            SecureRandom()
        )
        return ctx
    }

    override fun exportKeyingMaterial(
        socket: SSLSocket,
        label: String,
        context: ByteArray?,
        length: Int
    ): ByteArray =
        Conscrypt.exportKeyingMaterial(socket, label, context, length)
            ?: error("Conscrypt exportKeyingMaterial returned null")
}

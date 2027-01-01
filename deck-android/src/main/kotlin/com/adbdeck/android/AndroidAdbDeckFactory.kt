package com.adbdeck.android

import android.content.Context
import com.adbdeck.adb.AdbCrypto
import com.adbdeck.adbtls.AdbTlsTransportProvider
import com.adbdeck.atvv2.AtvV2TransportProvider
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.engine.AdbDeckEngine
import java.io.File
import java.util.concurrent.atomic.AtomicReference

object AndroidAdbDeckFactory {
    fun create(
        context: Context,
        config: DeckConfig = DeckConfig(),
        enableAtvV2: Boolean = true,
        enableAdbTls: Boolean = true
    ): AdbDeckEngine {
        val appContext = context.applicationContext
        val adbDir = File(appContext.filesDir, "adbdeck")
        val keyStore = AndroidKeyStoreProvider(File(adbDir, "keys"))
        val certStore = AndroidCertificateStoreProvider(File(adbDir, "tls"))
        val cryptoRef = AtomicReference(AdbCrypto.loadOrCreate(keyStore))

        val extras = buildList {
            if (enableAtvV2) {
                add(AtvV2TransportProvider(certStore = certStore, config = config))
            }
            if (enableAdbTls) {
                add(
                    AdbTlsTransportProvider(
                        cryptoProvider = { cryptoRef.get() },
                        certStore = certStore,
                        exporter = ConscryptAndroidKeyExporter(),
                        config = config
                    )
                )
            }
        }

        return AdbDeckEngine(
            keyStore = keyStore,
            registryStorage = AndroidAtomicTextStorage(File(adbDir, "registry.json")),
            discoveryProviders = listOf(NsdDiscoveryProvider(appContext)),
            networkMonitor = AndroidNetworkMonitor(appContext),
            config = config,
            extraTransportProviders = extras,
            cryptoRef = cryptoRef
        )
    }
}

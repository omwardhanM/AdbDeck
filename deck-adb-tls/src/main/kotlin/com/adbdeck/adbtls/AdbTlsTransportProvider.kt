package com.adbdeck.adbtls

import com.adbdeck.adb.AdbCrypto
import com.adbdeck.adb.AdbDeckException
import com.adbdeck.adb.AdbTransportSession
import com.adbdeck.core.model.AppEntry
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.KeyInput
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PairingChallenge
import com.adbdeck.core.model.PairingSecret
import com.adbdeck.core.model.PowerState
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.ports.CertificateStoreProvider
import com.adbdeck.core.ports.Clock
import com.adbdeck.core.ports.SystemClock
import com.adbdeck.core.ports.TransportCallbacks
import com.adbdeck.core.ports.TransportProvider
import com.adbdeck.core.ports.TransportSession
import com.adbdeck.tls.SelfSignedCertGenerator
import com.adbdeck.tls.TlsIdentity
import com.adbdeck.tls.TrustMode
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.Socket
import java.security.cert.CertificateException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

class AdbTlsTransportProvider(
    private val cryptoProvider: () -> AdbCrypto,
    private val certStore: CertificateStoreProvider,
    private val exporter: TlsKeyExporter,
    private val config: DeckConfig = DeckConfig(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = SystemClock
) : TransportProvider {
    constructor(
        crypto: AdbCrypto,
        certStore: CertificateStoreProvider,
        exporter: TlsKeyExporter,
        config: DeckConfig = DeckConfig(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: Clock = SystemClock
    ) : this(
        cryptoProvider = { crypto },
        certStore = certStore,
        exporter = exporter,
        config = config,
        ioDispatcher = ioDispatcher,
        clock = clock
    )

    override val protocol: DeviceProtocol = DeviceProtocol.ADB_TLS
    private val identityMutex = Mutex()
    @Volatile
    private var cachedIdentity: TlsIdentity? = null

    private suspend fun getIdentity(): TlsIdentity {
        cachedIdentity?.let { return it }
        return identityMutex.withLock {
            cachedIdentity ?: withContext(ioDispatcher) {
                SelfSignedCertGenerator.loadOrCreate(certStore, commonName = config.clientName)
            }.also { cachedIdentity = it }
        }
    }

    override fun createSession(deviceId: DeviceId, callbacks: TransportCallbacks): TransportSession =
        AdbTlsSession(deviceId, cryptoProvider, ::getIdentity, exporter, config, ioDispatcher, clock, callbacks)
}

private class AdbTlsSession(
    override val deviceId: DeviceId,
    private val cryptoProvider: () -> AdbCrypto,
    private val identityProvider: suspend () -> TlsIdentity,
    private val exporter: TlsKeyExporter,
    private val config: DeckConfig,
    private val ioDispatcher: CoroutineDispatcher,
    clock: Clock,
    private val callbacks: TransportCallbacks
) : TransportSession {
    override val protocol: DeviceProtocol = DeviceProtocol.ADB_TLS

    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val mutex = Mutex()
    private val generation = AtomicInteger(0)

    @Volatile
    private var currentRecord: DeviceRecord? = null

    private var activePairingClient: AdbTlsPairingClient? = null
    private var pairingJob: Job? = null

    private val delegate = AdbTransportSession(
        deviceId = deviceId,
        protocol = DeviceProtocol.ADB_TLS,
        cryptoProvider = cryptoProvider,
        config = config,
        ioDispatcher = ioDispatcher,
        clock = clock,
        callbacks = callbacks,
        tlsUpgraderFactory = { record ->
            { plainSocket: Socket ->
                val expectedPin = record.pinnedCertSha256?.takeIf { it.isNotBlank() }
                    ?: throw AdbDeckException(DeckError.PairingFailed("Missing pinned TLS certificate"))
                val identity = identityProvider()
                val ctx = exporter.createTls13Context(identity, TrustMode.Pinned(expectedPin))
                val ssl = ctx.socketFactory.createSocket(
                    plainSocket,
                    record.endpoint.host,
                    record.endpoint.port,
                    true
                ) as SSLSocket
                ssl.enabledProtocols = arrayOf("TLSv1.3")
                try {
                    ssl.startHandshake()
                } catch (e: SSLHandshakeException) {
                    val certError = generateSequence<Throwable>(e) { it.cause }
                        .firstOrNull { it is CertificateException }
                    if (certError != null) {
                        throw AdbDeckException(
                            DeckError.CertificateMismatch(
                                expectedPin,
                                certError.message ?: "mismatch"
                            )
                        )
                    }
                    throw e
                }
                ssl
            }
        },
        onCertificateMismatch = { record ->
            val unpaired = record.copy(isTrusted = false, pinnedCertSha256 = null)
            mutex.withLock { currentRecord = unpaired }
            callbacks.onCertPinUpdated(
                deviceId = deviceId,
                pinnedCertSha256 = null,
                pairingPort = record.endpoint.pairingPort,
                isTrusted = false
            )
            callbacks.onStatusChanged(
                deviceId,
                ConnectionStatus.AwaitingAuthorization(
                    PairingChallenge.EnterWirelessPin(length = 6, pairingPort = record.endpoint.pairingPort)
                )
            )
        }
    )

    override suspend fun connect(record: DeviceRecord) {
        mutex.withLock {
            cancelPairingLocked()
            currentRecord = record
        }
        if (record.isTrusted && !record.pinnedCertSha256.isNullOrBlank()) {
            delegate.connect(record)
        } else {
            delegate.disconnect()
            callbacks.onStatusChanged(
                deviceId,
                ConnectionStatus.AwaitingAuthorization(
                    PairingChallenge.EnterWirelessPin(length = 6, pairingPort = record.endpoint.pairingPort)
                )
            )
        }
    }

    override suspend fun submitPairingSecret(secret: PairingSecret): Result<Unit> {
        val record = currentRecord
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        val pairingPort = secret.pairingPort ?: record.endpoint.pairingPort
            ?: return Result.failure(IllegalArgumentException("Pairing port is required for ADB Wireless Debugging"))

        val token = mutex.withLock {
            cancelPairingLocked()
            generation.incrementAndGet()
        }

        callbacks.onStatusChanged(deviceId, ConnectionStatus.Connecting(1))
        val job = scope.launch {
            val identity = identityProvider()
            val client = AdbTlsPairingClient(identity, cryptoProvider, exporter, config, ioDispatcher)
            val attached = mutex.withLock {
                if (generation.get() != token) false
                else {
                    activePairingClient = client
                    true
                }
            }
            if (!attached) return@launch
            val outcome = client.pair(
                host = record.endpoint.host,
                pairingPort = pairingPort,
                pinCode = secret.code
            )
            mutex.withLock {
                if (activePairingClient === client) activePairingClient = null
                if (generation.get() != token) return@launch
                when (outcome) {
                    is AdbTlsPairingResult.Paired -> {
                        val pairedRecord = record.copy(
                            endpoint = record.endpoint.copy(pairingPort = pairingPort),
                            isTrusted = true,
                            pinnedCertSha256 = outcome.pinnedCertSha256
                        )
                        currentRecord = pairedRecord
                        // Persist pin without emitting premature DeviceConnected before A_STLS succeeds.
                        callbacks.onCertPinUpdated(
                            deviceId = deviceId,
                            pinnedCertSha256 = outcome.pinnedCertSha256,
                            pairingPort = pairingPort,
                            isTrusted = true
                        )
                        delegate.connect(pairedRecord)
                    }
                    is AdbTlsPairingResult.Rejected -> {
                        callbacks.onPairingRejected(deviceId, outcome.reason)
                        callbacks.onStatusChanged(
                            deviceId,
                            ConnectionStatus.AwaitingAuthorization(
                                PairingChallenge.EnterWirelessPin(length = 6, pairingPort = pairingPort)
                            )
                        )
                    }
                    is AdbTlsPairingResult.Failed -> {
                        callbacks.onStatusChanged(deviceId, ConnectionStatus.Error(outcome.error))
                    }
                }
            }
        }
        mutex.withLock {
            if (generation.get() == token) pairingJob = job else job.cancel()
        }
        return Result.success(Unit)
    }

    override suspend fun cancelPairing() {
        mutex.withLock { cancelPairingLocked() }
        delegate.disconnect()
    }

    override suspend fun sendKey(input: KeyInput, mode: PressMode): Result<Unit> =
        delegate.sendKey(input, mode)

    override suspend fun keyDown(input: KeyInput): Result<Unit> = delegate.keyDown(input)
    override suspend fun keyUp(input: KeyInput): Result<Unit> = delegate.keyUp(input)
    override suspend fun sendText(text: String, submit: Boolean): Result<Unit> = delegate.sendText(text, submit)
    override suspend fun launchApp(target: LaunchTarget): Result<Unit> = delegate.launchApp(target)
    override suspend fun listLaunchableApps(): Result<List<AppEntry>> = delegate.listLaunchableApps()
    override suspend fun clearRecentApps(): Result<Int> = delegate.clearRecentApps()
    override suspend fun queryPowerState(): Result<PowerState> = delegate.queryPowerState()

    override suspend fun disconnect() {
        mutex.withLock { cancelPairingLocked() }
        delegate.disconnect()
    }

    override suspend fun close() {
        mutex.withLock { cancelPairingLocked() }
        delegate.close()
        scope.cancel()
    }

    private fun cancelPairingLocked() {
        generation.incrementAndGet()
        activePairingClient?.cancel()
        activePairingClient = null
        pairingJob?.cancel()
        pairingJob = null
    }
}

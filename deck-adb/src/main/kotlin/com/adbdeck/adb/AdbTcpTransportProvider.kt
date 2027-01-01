package com.adbdeck.adb

import com.adbdeck.core.model.AppEntry
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeviceCapabilities
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.KeyInput
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PairingChallenge
import com.adbdeck.core.model.PairingSecret
import com.adbdeck.core.model.PowerState
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.ports.Clock
import com.adbdeck.core.ports.ProbedMetadata
import com.adbdeck.core.ports.SystemClock
import com.adbdeck.core.ports.TransportCallbacks
import com.adbdeck.core.ports.TransportProvider
import com.adbdeck.core.ports.TransportSession
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

class AdbTcpTransportProvider(
    private val cryptoProvider: () -> AdbCrypto,
    private val config: DeckConfig = DeckConfig(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = SystemClock
) : TransportProvider {
    constructor(
        crypto: AdbCrypto,
        config: DeckConfig = DeckConfig(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        clock: Clock = SystemClock
    ) : this(cryptoProvider = { crypto }, config = config, ioDispatcher = ioDispatcher, clock = clock)

    override val protocol: DeviceProtocol = DeviceProtocol.ADB_TCP

    override fun createSession(deviceId: DeviceId, callbacks: TransportCallbacks): TransportSession =
        AdbTransportSession(
            deviceId = deviceId,
            protocol = DeviceProtocol.ADB_TCP,
            cryptoProvider = cryptoProvider,
            config = config,
            ioDispatcher = ioDispatcher,
            clock = clock,
            callbacks = callbacks,
            tlsUpgraderFactory = null
        )
}

/**
 * Reusable [TransportSession] driving [AdbConnection], [KeyInjector],
 * [AdbDeviceProbe], and [AdbAppInspector] for both classic `ADB_TCP` and
 * TLS-upgraded `ADB_TLS` sessions.
 */
class AdbTransportSession(
    override val deviceId: DeviceId,
    override val protocol: DeviceProtocol,
    private val cryptoProvider: () -> AdbCrypto,
    private val config: DeckConfig,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: Clock,
    private val callbacks: TransportCallbacks,
    private val tlsUpgraderFactory: ((DeviceRecord) -> (suspend (Socket) -> Socket))? = null,
    private val onCertificateMismatch: (suspend (DeviceRecord) -> Unit)? = null
) : TransportSession {
    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val mutex = Mutex()
    private val generation = AtomicInteger(0)

    @Volatile
    private var manualDisconnect = false

    @Volatile
    private var pendingSocket: Socket? = null

    @Volatile
    private var connection: AdbConnection? = null

    @Volatile
    private var injector: KeyInjector? = null

    @Volatile
    private var connectedSinceMs = 0L

    @Volatile
    private var model: String? = null

    private var activeRecord: DeviceRecord? = null
    private var capabilities: DeviceCapabilities = DeviceCapabilities()
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    private var heartbeatJob: Job? = null
    private var agentJob: Job? = null

    override suspend fun connect(record: DeviceRecord) {
        val token = mutex.withLock {
            manualDisconnect = false
            activeRecord = record
            if (connection?.isOpen == true) return
            tearDownLocked()
            generation.incrementAndGet()
        }
        startAttempt(record, retryCount = 0, token = token)
    }

    override suspend fun submitPairingSecret(secret: PairingSecret): Result<Unit> =
        Result.failure(UnsupportedOperationException(DeckError.UnsupportedOperation("submitPairingSecret", protocol).message))

    override suspend fun cancelPairing() {
        disconnect()
    }

    override suspend fun sendKey(input: KeyInput, mode: PressMode): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        inj.enqueueKey(input, mode)
        return Result.success(Unit)
    }

    override suspend fun keyDown(input: KeyInput): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        inj.keyDown(input)
        return Result.success(Unit)
    }

    override suspend fun keyUp(input: KeyInput): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        inj.keyUp(input)
        return Result.success(Unit)
    }

    override suspend fun sendText(text: String, submit: Boolean): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        inj.enqueueText(text, submit)
        return Result.success(Unit)
    }

    override suspend fun launchApp(target: LaunchTarget): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        inj.enqueueLaunch(target)
        return Result.success(Unit)
    }

    override suspend fun listLaunchableApps(): Result<List<AppEntry>> {
        val (conn, caps) = mutex.withLock {
            val c = connection ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
            if (!c.isOpen) return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
            c to capabilities
        }
        return AdbAppInspector.listLaunchableApps(conn, caps, timeoutMs = config.shellTimeoutMs)
    }

    override suspend fun queryPowerState(): Result<PowerState> {
        val conn = mutex.withLock {
            val c = connection ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
            if (!c.isOpen) return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
            c
        }
        return AdbAppInspector.queryPowerState(conn, timeoutMs = config.shellTimeoutMs)
    }

    override suspend fun disconnect() {
        mutex.withLock {
            manualDisconnect = true
            tearDownLocked()
        }
        callbacks.onStatusChanged(deviceId, ConnectionStatus.Disconnected)
        callbacks.onDisconnected(deviceId, manual = true, error = null)
    }

    override suspend fun close() {
        mutex.withLock {
            manualDisconnect = true
            tearDownLocked()
        }
        scope.cancel()
    }

    private fun startAttempt(record: DeviceRecord, retryCount: Int, token: Int) {
        val status = if (retryCount == 0) ConnectionStatus.Connecting(1) else ConnectionStatus.Reconnecting(retryCount)
        callbacks.onStatusChanged(deviceId, status)
        connectJob = scope.launch {
            val res = AdbConnection.connect(
                host = record.endpoint.host,
                port = record.endpoint.port,
                crypto = cryptoProvider(),
                config = config,
                ioDispatcher = ioDispatcher,
                clock = clock,
                isCancelled = { generation.get() != token || manualDisconnect },
                onSocketCreated = { s -> pendingSocket = s },
                onAwaitingAuthorization = {
                    if (generation.get() == token && !manualDisconnect) {
                        callbacks.onStatusChanged(
                            deviceId,
                            ConnectionStatus.AwaitingAuthorization(PairingChallenge.ConfirmOnDevice)
                        )
                    }
                },
                tlsUpgrader = tlsUpgraderFactory?.invoke(record),
                onDisconnected = { err ->
                    scope.launch { handleUnexpectedDisconnect(token, err) }
                }
            )
            pendingSocket = null

            when (res) {
                is ConnectResult.Connected -> {
                    val conn = res.connection
                    if (generation.get() != token || manualDisconnect) {
                        conn.close()
                        return@launch
                    }
                    val probe = AdbDeviceProbe.probe(conn, timeoutMs = config.shellTimeoutMs)
                    val sinceMs = clock.nowMs()
                    val inj = KeyInjector(
                        connection = conn,
                        capabilities = probe.capabilities,
                        scope = scope,
                        config = config,
                        clock = clock,
                        onLatencyMs = { latency ->
                            if (generation.get() == token && !manualDisconnect) {
                                callbacks.onLatencyUpdated(deviceId, latency)
                            }
                        },
                        onTextCharsSkipped = { count -> callbacks.onTextCharsSkipped(deviceId, count) },
                        onWriteFailed = { err ->
                            scope.launch {
                                conn.close()
                                handleUnexpectedDisconnect(token, err)
                            }
                        }
                    )
                    val attached = mutex.withLock {
                        if (generation.get() != token || manualDisconnect) {
                            false
                        } else {
                            connection = conn
                            injector = inj
                            capabilities = probe.capabilities
                            connectedSinceMs = sinceMs
                            model = probe.model
                            activeRecord = record.copy(
                                model = probe.model ?: record.model,
                                manufacturer = probe.manufacturer ?: record.manufacturer,
                                brand = probe.brand ?: record.brand,
                                sdkInt = probe.sdkInt ?: record.sdkInt,
                                capabilities = probe.capabilities,
                                isTrusted = true
                            )
                            startHeartbeatLocked(conn, token)
                            true
                        }
                    }
                    if (!attached) {
                        inj.close()
                        conn.close()
                        return@launch
                    }
                    callbacks.onProbed(
                        deviceId,
                        ProbedMetadata(
                            model = probe.model,
                            manufacturer = probe.manufacturer,
                            brand = probe.brand,
                            productName = probe.productName,
                            deviceName = probe.deviceName,
                            sdkInt = probe.sdkInt,
                            pinnedCertSha256 = record.pinnedCertSha256,
                            capabilities = probe.capabilities
                        )
                    )
                    callbacks.onStatusChanged(
                        deviceId,
                        ConnectionStatus.Connected(sinceMs, probe.model, null)
                    )
                    // Warm up the resident InputAgent DEX asynchronously for < 5ms key injection.
                    agentJob?.cancel()
                    agentJob = scope.launch {
                        if (generation.get() == token && !manualDisconnect && conn.isOpen) {
                            conn.startInputAgent()
                        }
                    }
                }
                is ConnectResult.Failed -> {
                    if (generation.get() != token || manualDisconnect) return@launch
                    val err = res.error
                    if (err is DeckError.CertificateMismatch && onCertificateMismatch != null) {
                        onCertificateMismatch.invoke(record)
                        return@launch
                    }
                    val retryable = err !is DeckError.AuthRejected &&
                        err !is DeckError.AuthPromptTimedOut &&
                        err !is DeckError.TlsRequired &&
                        err !is DeckError.CertificateMismatch &&
                        err !is DeckError.StreamClosed
                    if (config.autoReconnect && retryable && retryCount < config.maxReconnectAttempts) {
                        scheduleReconnect(record, retryCount + 1, err, token)
                    } else {
                        callbacks.onStatusChanged(deviceId, ConnectionStatus.Error(err))
                    }
                }
            }
        }
    }

    private suspend fun handleUnexpectedDisconnect(token: Int, error: DeckError?) {
        val record = mutex.withLock {
            if (generation.get() != token || manualDisconnect) return
            heartbeatJob?.cancel()
            heartbeatJob = null
            injector?.close()
            injector = null
            connection = null
            activeRecord
        } ?: return
        callbacks.onDisconnected(deviceId, manual = false, error = error)
        if (config.autoReconnect && config.maxReconnectAttempts > 0) {
            scheduleReconnect(record, retryCount = 1, lastError = error, token = token)
        } else {
            callbacks.onStatusChanged(
                deviceId,
                if (error != null) ConnectionStatus.Error(error) else ConnectionStatus.Disconnected
            )
        }
    }

    private fun scheduleReconnect(record: DeviceRecord, retryCount: Int, lastError: DeckError?, token: Int) {
        val delayMs = config.reconnectBaseDelayMs * (1L shl (retryCount - 1).coerceAtMost(4))
        callbacks.onStatusChanged(deviceId, ConnectionStatus.Reconnecting(retryCount, lastError))
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            val newToken = mutex.withLock {
                if (generation.get() != token || manualDisconnect) return@withLock null
                generation.incrementAndGet()
            } ?: return@launch
            startAttempt(record, retryCount, newToken)
        }
    }

    private fun startHeartbeatLocked(conn: AdbConnection, token: Int) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            val interval = minOf(5_000L, config.heartbeatIntervalMs)
            while (isActive && conn.isOpen && generation.get() == token) {
                delay(interval)
                if (!conn.isOpen || generation.get() != token) break
                if (clock.nowMs() - conn.lastActivityMs >= config.heartbeatIntervalMs) {
                    val alive = conn.ping()
                    if (!alive) {
                        conn.close()
                        handleUnexpectedDisconnect(token, DeckError.Timeout("heartbeat ping", 4_000L))
                        break
                    }
                }
            }
        }
    }

    private fun tearDownLocked() {
        generation.incrementAndGet()
        heartbeatJob?.cancel()
        heartbeatJob = null
        agentJob?.cancel()
        agentJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        connectJob?.cancel()
        connectJob = null
        try {
            pendingSocket?.close()
        } catch (_: Exception) {
        }
        pendingSocket = null
        injector?.close()
        injector = null
        connection?.close()
        connection = null
    }
}
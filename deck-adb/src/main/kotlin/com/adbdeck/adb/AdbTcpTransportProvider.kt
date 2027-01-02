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

    private var activeRecord: DeviceRecord? = null
    private var capabilities: DeviceCapabilities = DeviceCapabilities()
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    private var heartbeatJob: Job? = null
    private var agentJob: Job? = null
    private var stabilityJob: Job? = null
    private var consecutiveRetries: Int = 0

    override suspend fun connect(record: DeviceRecord) {
        val token = mutex.withLock {
            manualDisconnect = false
            activeRecord = record
            if (connection?.isOpen == true) return
            consecutiveRetries = 0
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
        return if (inj.enqueueKey(input, mode)) Result.success(Unit)
        else Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
    }

    override suspend fun keyDown(input: KeyInput): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        return if (inj.keyDown(input)) Result.success(Unit)
        else Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
    }

    override suspend fun keyUp(input: KeyInput): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        return if (inj.keyUp(input)) Result.success(Unit)
        else Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
    }

    override suspend fun sendText(text: String, submit: Boolean): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        return if (inj.enqueueText(text, submit)) Result.success(Unit)
        else Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
    }

    override suspend fun launchApp(target: LaunchTarget): Result<Unit> {
        val inj = injector ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        return if (inj.enqueueLaunch(target)) Result.success(Unit)
        else Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
    }

    override suspend fun listLaunchableApps(): Result<List<AppEntry>> {
        val (conn, caps) = mutex.withLock {
            val c = connection ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
            if (!c.isOpen) return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
            c to capabilities
        }
        return AdbAppInspector.listLaunchableApps(conn, caps, timeoutMs = config.shellTimeoutMs)
    }

    override suspend fun clearRecentApps(): Result<Int> {
        val conn = mutex.withLock {
            val c = connection ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
            if (!c.isOpen) return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
            c
        }
        return AdbAppInspector.clearRecentApps(conn, timeoutMs = config.shellTimeoutMs)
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
        val detached = mutex.withLock {
            manualDisconnect = true
            consecutiveRetries = 0
            tearDownLocked()
        }
        closeSocketAsync(detached)
        callbacks.onStatusChanged(deviceId, ConnectionStatus.Disconnected)
        callbacks.onDisconnected(deviceId, manual = true, error = null)
    }

    override suspend fun close() {
        val detached = mutex.withLock {
            manualDisconnect = true
            consecutiveRetries = 0
            tearDownLocked()
        }
        closeSocketAsync(detached)
        scope.cancel()
    }

    private suspend fun startAttempt(record: DeviceRecord, retryCount: Int, token: Int) {
        val status = if (retryCount == 0) ConnectionStatus.Connecting(1) else ConnectionStatus.Reconnecting(retryCount)
        val launched = mutex.withLock {
            if (generation.get() != token || manualDisconnect) return@withLock false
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
                    onSocketCreated = { s ->
                        if (generation.get() == token && !manualDisconnect) pendingSocket = s
                    },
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
                if (generation.get() == token) {
                    pendingSocket = null
                }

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
                            onTextCharsSkipped = { count ->
                                if (generation.get() == token && !manualDisconnect) {
                                    callbacks.onTextCharsSkipped(deviceId, count)
                                }
                            },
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
                                activeRecord = record.copy(
                                    model = probe.model ?: record.model,
                                    manufacturer = probe.manufacturer ?: record.manufacturer,
                                    brand = probe.brand ?: record.brand,
                                    sdkInt = probe.sdkInt ?: record.sdkInt,
                                    capabilities = probe.capabilities,
                                    isTrusted = true
                                )
                                startHeartbeatLocked(conn, token)
                                startStabilityResetLocked(token)
                                agentJob?.cancel()
                                agentJob = scope.launch {
                                    if (generation.get() == token && !manualDisconnect && conn.isOpen) {
                                        conn.startInputAgent()
                                    }
                                }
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
                            mutex.withLock {
                                if (generation.get() == token && !manualDisconnect) {
                                    consecutiveRetries = retryCount + 1
                                    scheduleReconnectLocked(record, retryCount + 1, err, token)
                                }
                            }
                        } else {
                            callbacks.onStatusChanged(deviceId, ConnectionStatus.Error(err))
                        }
                    }
                }
            }
            true
        }
        if (!launched) return
    }

    private suspend fun handleUnexpectedDisconnect(token: Int, error: DeckError?) {
        var nextRetry = 0
        var newToken = 0
        mutex.withLock {
            if (generation.get() != token || manualDisconnect || connection == null) return
            stabilityJob?.cancel()
            stabilityJob = null
            heartbeatJob?.cancel()
            heartbeatJob = null
            agentJob?.cancel()
            agentJob = null
            injector?.close()
            injector = null
            connection = null
            newToken = generation.incrementAndGet()
            val rec = activeRecord ?: return
            if (config.autoReconnect && consecutiveRetries < config.maxReconnectAttempts) {
                nextRetry = ++consecutiveRetries
                scheduleReconnectLocked(rec, nextRetry, error, newToken)
            }
        }
        callbacks.onDisconnected(deviceId, manual = false, error = error)
        if (nextRetry == 0) {
            callbacks.onStatusChanged(
                deviceId,
                if (error != null) ConnectionStatus.Error(error) else ConnectionStatus.Disconnected
            )
        }
    }

    private fun scheduleReconnectLocked(record: DeviceRecord, retryCount: Int, lastError: DeckError?, token: Int) {
        val delayMs = config.reconnectBaseDelayMs * (1L shl (retryCount - 1).coerceIn(0, 4))
        callbacks.onStatusChanged(deviceId, ConnectionStatus.Reconnecting(retryCount, lastError))
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            val valid = mutex.withLock { generation.get() == token && !manualDisconnect }
            if (!valid) return@launch
            startAttempt(record, retryCount, token)
        }
    }

    private fun startStabilityResetLocked(token: Int) {
        stabilityJob?.cancel()
        stabilityJob = scope.launch {
            delay(STABILITY_WINDOW_MS)
            mutex.withLock {
                if (generation.get() == token && !manualDisconnect && connection?.isOpen == true) {
                    consecutiveRetries = 0
                }
            }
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
                        handleUnexpectedDisconnect(token, DeckError.Timeout("heartbeat ping", DEFAULT_PING_TIMEOUT_MS))
                        break
                    }
                }
            }
        }
    }

    private fun tearDownLocked(): Socket? {
        generation.incrementAndGet()
        stabilityJob?.cancel()
        stabilityJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        agentJob?.cancel()
        agentJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        connectJob?.cancel()
        connectJob = null
        val sock = pendingSocket
        pendingSocket = null
        injector?.close()
        injector = null
        connection?.close()
        connection = null
        return sock
    }

    private fun closeSocketAsync(socket: Socket?) {
        if (socket == null) return
        CoroutineScope(ioDispatcher).launch {
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    private companion object {
        const val STABILITY_WINDOW_MS = 15_000L
        const val DEFAULT_PING_TIMEOUT_MS = 4_000L
    }
}
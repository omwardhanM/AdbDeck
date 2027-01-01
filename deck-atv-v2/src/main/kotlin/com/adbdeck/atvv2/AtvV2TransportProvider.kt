package com.adbdeck.atvv2

import com.adbdeck.core.model.AppEntry
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeviceCapabilities
import com.adbdeck.core.model.DeviceEndpoint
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
import com.adbdeck.core.ports.ProbedMetadata
import com.adbdeck.core.ports.SystemClock
import com.adbdeck.core.ports.TransportCallbacks
import com.adbdeck.core.ports.TransportProvider
import com.adbdeck.core.ports.TransportSession
import com.adbdeck.tls.SelfSignedCertGenerator
import com.adbdeck.tls.TlsIdentity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

class AtvV2TransportProvider(
    certStore: CertificateStoreProvider,
    private val config: DeckConfig = DeckConfig(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = SystemClock
) : TransportProvider {
    override val protocol: DeviceProtocol = DeviceProtocol.ATV_V2
    private val identity: TlsIdentity by lazy {
        SelfSignedCertGenerator.loadOrCreate(certStore, commonName = config.clientName)
    }

    override fun createSession(deviceId: DeviceId, callbacks: TransportCallbacks): TransportSession =
        AtvV2Session(deviceId, identity, config, ioDispatcher, clock, callbacks)
}

private class AtvV2Session(
    override val deviceId: DeviceId,
    private val identity: TlsIdentity,
    private val config: DeckConfig,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: Clock,
    private val callbacks: TransportCallbacks
) : TransportSession {
    override val protocol: DeviceProtocol = DeviceProtocol.ATV_V2

    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val mutex = Mutex()
    private val generation = AtomicInteger(0)

    @Volatile
    private var manualDisconnect = false

    @Volatile
    private var remoteClient: AtvV2RemoteClient? = null

    @Volatile
    private var connectedSinceMs = 0L

    @Volatile
    private var model: String? = null

    private var activeRecord: DeviceRecord? = null
    private var pairingClient: AtvV2PairingClient? = null
    private var workJob: Job? = null
    private var reconnectJob: Job? = null
    private var pairingAttempts = 0

    override suspend fun connect(record: DeviceRecord) {
        val token = mutex.withLock {
            manualDisconnect = false
            activeRecord = record
            if (remoteClient?.isOpen == true) return
            tearDownLocked()
            pairingAttempts = 0
            generation.incrementAndGet()
        }
        val pin = record.pinnedCertSha256
        if (record.isTrusted && !pin.isNullOrBlank()) {
            connectControl(record, pin, retryCount = 0, token = token)
        } else {
            startPairing(record, token = token)
        }
    }

    override suspend fun submitPairingSecret(secret: PairingSecret): Result<Unit> {
        val client = mutex.withLock { pairingClient }
            ?: return Result.failure(IllegalStateException("No active ATV v2 pairing session"))
        client.submitHexCode(secret.code)
        return Result.success(Unit)
    }

    override suspend fun cancelPairing() {
        mutex.withLock {
            manualDisconnect = true
            tearDownLocked()
        }
        callbacks.onStatusChanged(deviceId, ConnectionStatus.Disconnected)
    }

    override suspend fun sendKey(input: KeyInput, mode: PressMode): Result<Unit> =
        remoteClient?.sendKey(input, mode) ?: Result.failure(IllegalStateException("Not connected"))

    override suspend fun keyDown(input: KeyInput): Result<Unit> =
        remoteClient?.keyDown(input) ?: Result.failure(IllegalStateException("Not connected"))

    override suspend fun keyUp(input: KeyInput): Result<Unit> =
        remoteClient?.keyUp(input) ?: Result.failure(IllegalStateException("Not connected"))

    override suspend fun sendText(text: String, submit: Boolean): Result<Unit> =
        remoteClient?.sendText(text, submit) ?: Result.failure(IllegalStateException("Not connected"))

    override suspend fun launchApp(target: LaunchTarget): Result<Unit> =
        remoteClient?.launchApp(target) ?: Result.failure(IllegalStateException("Not connected"))

    override suspend fun listLaunchableApps(): Result<List<AppEntry>> =
        Result.failure(UnsupportedOperationException(DeckError.UnsupportedOperation("listInstalledApps", protocol).message))

    override suspend fun queryPowerState(): Result<PowerState> =
        Result.success(PowerState.UNKNOWN)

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

    private fun startPairing(record: DeviceRecord, token: Int) {
        val pairingPort = record.endpoint.pairingPort
            ?: DeviceEndpoint.DEFAULT_ATV_PAIRING_PORT
        callbacks.onStatusChanged(deviceId, ConnectionStatus.Connecting(1))
        val client = AtvV2PairingClient(identity, config, ioDispatcher)

        workJob = scope.launch {
            mutex.withLock {
                if (generation.get() != token || manualDisconnect) return@launch
                pairingClient = client
            }
            val outcome = client.pair(
                host = record.endpoint.host,
                pairingPort = pairingPort,
                onCodeRequested = {
                    if (generation.get() == token && !manualDisconnect) {
                        callbacks.onStatusChanged(
                            deviceId,
                            ConnectionStatus.AwaitingAuthorization(PairingChallenge.EnterHexCode(6))
                        )
                    }
                },
                onCodeRejected = { reason ->
                    if (generation.get() == token && !manualDisconnect) {
                        callbacks.onPairingRejected(deviceId, reason)
                    }
                }
            )
            mutex.withLock { if (pairingClient === client) pairingClient = null }
            if (generation.get() != token || manualDisconnect) return@launch

            when (outcome) {
                is AtvPairingResult.Paired -> {
                    val updated = record.copy(
                        isTrusted = true,
                        pinnedCertSha256 = outcome.pinnedCertSha256,
                        model = outcome.serverName ?: record.model
                    )
                    mutex.withLock {
                        pairingAttempts = 0
                        activeRecord = updated
                    }
                    callbacks.onCertPinUpdated(
                        deviceId = deviceId,
                        pinnedCertSha256 = outcome.pinnedCertSha256,
                        pairingPort = pairingPort,
                        isTrusted = true
                    )
                    connectControl(updated, outcome.pinnedCertSha256, retryCount = 0, token = token)
                }
                is AtvPairingResult.Rejected -> {
                    val attempts = mutex.withLock { ++pairingAttempts }
                    if (attempts >= MAX_PAIRING_RETRIES) {
                        callbacks.onStatusChanged(
                            deviceId,
                            ConnectionStatus.Error(DeckError.PairingFailed("Too many rejected pairing attempts."))
                        )
                    } else {
                        startPairing(record, token = token)
                    }
                }
                is AtvPairingResult.Failed -> {
                    callbacks.onStatusChanged(deviceId, ConnectionStatus.Error(outcome.error))
                }
            }
        }
    }

    private fun connectControl(
        record: DeviceRecord,
        pinnedSha256: String,
        retryCount: Int,
        token: Int
    ) {
        callbacks.onStatusChanged(
            deviceId,
            if (retryCount == 0) ConnectionStatus.Connecting(1) else ConnectionStatus.Reconnecting(retryCount)
        )
        workJob = scope.launch {
            val result = AtvV2RemoteClient.connect(
                host = record.endpoint.host,
                port = record.endpoint.port,
                identity = identity,
                pinnedCertSha256 = pinnedSha256,
                config = config,
                ioDispatcher = ioDispatcher,
                clock = clock,
                onVolumeChanged = { vol -> callbacks.onVolumeChanged(deviceId, vol) },
                onLatencyMs = { lat ->
                    if (generation.get() == token && !manualDisconnect) {
                        callbacks.onLatencyUpdated(deviceId, lat)
                    }
                },
                onDisconnected = { err ->
                    scope.launch { handleUnexpectedDisconnect(token, err) }
                }
            )
            if (generation.get() != token || manualDisconnect) {
                (result as? AtvConnectResult.Connected)?.client?.close()
                return@launch
            }

            when (result) {
                is AtvConnectResult.Connected -> {
                    connectedSinceMs = clock.nowMs()
                    model = result.deviceModel ?: record.model
                    mutex.withLock { remoteClient = result.client }
                    callbacks.onProbed(
                        deviceId,
                        ProbedMetadata(
                            model = model,
                            pinnedCertSha256 = pinnedSha256,
                            capabilities = DeviceCapabilities(
                                supportsVolumeFeedback = true,
                                supportsNativeLongPress = true
                            )
                        )
                    )
                    callbacks.onStatusChanged(
                        deviceId,
                        ConnectionStatus.Connected(connectedSinceMs, model, null)
                    )
                }
                is AtvConnectResult.Failed -> {
                    if (result.error is DeckError.CertificateMismatch) {
                        val unpaired = record.copy(isTrusted = false, pinnedCertSha256 = null)
                        mutex.withLock {
                            activeRecord = unpaired
                            pairingAttempts = 0
                        }
                        callbacks.onCertPinUpdated(
                            deviceId = deviceId,
                            pinnedCertSha256 = null,
                            pairingPort = record.endpoint.pairingPort,
                            isTrusted = false
                        )
                        startPairing(unpaired, token)
                    } else if (config.autoReconnect && retryCount < config.maxReconnectAttempts) {
                        scheduleReconnect(record, pinnedSha256, retryCount + 1, result.error, token)
                    } else {
                        callbacks.onStatusChanged(deviceId, ConnectionStatus.Error(result.error))
                    }
                }
            }
        }
    }

    private suspend fun handleUnexpectedDisconnect(token: Int, error: DeckError?) {
        val record = mutex.withLock {
            if (generation.get() != token || manualDisconnect) return
            remoteClient = null
            activeRecord
        } ?: return
        callbacks.onDisconnected(deviceId, manual = false, error = error)
        val pin = record.pinnedCertSha256
        if (config.autoReconnect && !pin.isNullOrBlank() && config.maxReconnectAttempts > 0) {
            scheduleReconnect(record, pin, retryCount = 1, lastError = error, token = token)
        } else {
            callbacks.onStatusChanged(
                deviceId,
                if (error != null) ConnectionStatus.Error(error) else ConnectionStatus.Disconnected
            )
        }
    }

    private fun scheduleReconnect(
        record: DeviceRecord,
        pinnedSha256: String,
        retryCount: Int,
        lastError: DeckError?,
        token: Int
    ) {
        val delayMs = config.reconnectBaseDelayMs * (1L shl (retryCount - 1).coerceAtMost(4))
        callbacks.onStatusChanged(deviceId, ConnectionStatus.Reconnecting(retryCount, lastError))
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(delayMs)
            val newToken = mutex.withLock {
                if (generation.get() != token || manualDisconnect) return@withLock null
                generation.incrementAndGet()
            } ?: return@launch
            connectControl(record, pinnedSha256, retryCount, newToken)
        }
    }

    private fun tearDownLocked() {
        generation.incrementAndGet()
        reconnectJob?.cancel()
        reconnectJob = null
        workJob?.cancel()
        workJob = null
        pairingClient?.cancel()
        pairingClient = null
        remoteClient?.close()
        remoteClient = null
    }

    private companion object {
        const val MAX_PAIRING_RETRIES = 5
    }
}

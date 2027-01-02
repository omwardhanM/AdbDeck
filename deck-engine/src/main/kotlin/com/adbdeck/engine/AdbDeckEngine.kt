package com.adbdeck.engine

import com.adbdeck.adb.AdbCrypto
import com.adbdeck.adb.AdbDeckException
import com.adbdeck.adb.AdbTcpTransportProvider
import com.adbdeck.core.model.AppEntry
import com.adbdeck.core.model.AppShortcut
import com.adbdeck.core.model.BroadcastResult
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeckEvent
import com.adbdeck.core.model.DeckState
import com.adbdeck.core.model.DeviceCategory
import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.KeyGroup
import com.adbdeck.core.model.KeyInput
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PairingSecret
import com.adbdeck.core.model.PowerState
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.model.VolumeState
import com.adbdeck.core.ports.Clock
import com.adbdeck.core.ports.DiscoveryProvider
import com.adbdeck.core.ports.KeyStoreProvider
import com.adbdeck.core.ports.NetworkMonitor
import com.adbdeck.core.ports.ProbedMetadata
import com.adbdeck.core.ports.StaticNetworkMonitor
import com.adbdeck.core.ports.StoredKeyPair
import com.adbdeck.core.ports.SystemClock
import com.adbdeck.core.ports.TextStorage
import com.adbdeck.core.ports.TransportCallbacks
import com.adbdeck.core.ports.TransportProvider
import com.adbdeck.core.ports.TransportSession
import com.adbdeck.core.validation.EndpointParseResult
import com.adbdeck.core.validation.EndpointParser
import com.adbdeck.discovery.DeviceRegistryMerger
import com.adbdeck.discovery.DiscoveryCoordinator
import com.adbdeck.discovery.PortProbe
import com.adbdeck.discovery.SubnetScanner
import com.adbdeck.discovery.TcpPortProbe
import com.adbdeck.registry.DeviceProfileClassifier
import com.adbdeck.registry.DeviceRepository
import com.adbdeck.registry.DiscoveryPatch
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Single UI-agnostic multi-protocol facade for AdbDeck.
 *
 * Drives all registered [TransportProvider]s (`ADB_TCP`, `ATV_V2`, `ADB_TLS`)
 * through one unified warm session pool (LRU eviction, instant switching,
 * parallel broadcast, typed [PairingChallenge] prompts, and live [VolumeState]).
 */
class AdbDeckEngine(
    private val keyStore: KeyStoreProvider,
    registryStorage: TextStorage,
    discoveryProviders: List<DiscoveryProvider> = emptyList(),
    private val networkMonitor: NetworkMonitor = StaticNetworkMonitor(),
    val config: DeckConfig = DeckConfig(),
    portProbe: PortProbe = TcpPortProbe,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = SystemClock,
    extraTransportProviders: List<TransportProvider> = emptyList(),
    adbCrypto: AdbCrypto? = null,
    private val cryptoRef: AtomicReference<AdbCrypto> = AtomicReference(adbCrypto ?: AdbCrypto.loadOrCreate(keyStore))
) {
    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val repository = DeviceRepository(registryStorage)
    private val providers: Map<DeviceProtocol, TransportProvider> = buildMap {
        put(DeviceProtocol.ADB_TCP, AdbTcpTransportProvider({ cryptoRef.get() }, config, ioDispatcher, clock))
        extraTransportProviders.forEach { put(it.protocol, it) }
    }

    private val sessionsMutex = Mutex()
    private val sessions = linkedMapOf<DeviceId, TransportSession>()
    private val publishLock = Any()
    private val batchPersistInFlight = AtomicBoolean(false)

    private val statuses = ConcurrentHashMap<DeviceId, ConnectionStatus>()
    private val powerStates = ConcurrentHashMap<DeviceId, PowerState>()
    private val volumeStates = ConcurrentHashMap<DeviceId, VolumeState>()
    private val manuallyDisconnected = ConcurrentHashMap.newKeySet<DeviceId>()

    private val _state = MutableStateFlow(DeckState())
    val state: StateFlow<DeckState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<DeckEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<DeckEvent> = _events.asSharedFlow()

    private val transportCallbacks = object : TransportCallbacks {
        override fun onStatusChanged(deviceId: DeviceId, status: ConnectionStatus) {
            if (repository.current().devices.none { it.id == deviceId }) return
            statuses[deviceId] = status
            when (status) {
                is ConnectionStatus.AwaitingAuthorization ->
                    _events.tryEmit(DeckEvent.AuthorizationRequired(deviceId, status.challenge))
                is ConnectionStatus.Error ->
                    _events.tryEmit(DeckEvent.ErrorOccurred(deviceId, status.error))
                else -> Unit
            }
            publishState()
        }

        override fun onCertPinUpdated(
            deviceId: DeviceId,
            pinnedCertSha256: String?,
            pairingPort: Int?,
            isTrusted: Boolean
        ) {
            scope.launch {
                repository.updateDevice(deviceId) { existing ->
                    existing.copy(
                        endpoint = existing.endpoint.copy(
                            pairingPort = pairingPort ?: existing.endpoint.pairingPort
                        ),
                        pinnedCertSha256 = pinnedCertSha256,
                        isTrusted = isTrusted
                    )
                }
                publishState()
            }
        }

        override fun onLatencyUpdated(deviceId: DeviceId, latencyMs: Long) {
            val updated = statuses.computeIfPresent(deviceId) { _, st ->
                val cur = st as? ConnectionStatus.Connected ?: return@computeIfPresent st
                if (cur.lastLatencyMs == latencyMs) cur else cur.copy(lastLatencyMs = latencyMs)
            } as? ConnectionStatus.Connected ?: return
            if (updated.lastLatencyMs != latencyMs) return
            // Fast-path: patch only this device's latency without re-running discovery merge/sort.
            synchronized(publishLock) {
                val snap = _state.value
                val nextDevices = snap.devices.map { d ->
                    if (d.device.id == deviceId && d.status is ConnectionStatus.Connected) d.copy(status = updated) else d
                }
                _state.value = snap.copy(devices = nextDevices)
            }
        }

        override fun onProbed(deviceId: DeviceId, metadata: ProbedMetadata) {
            scope.launch {
                if (repository.current().devices.none { it.id == deviceId }) return@launch
                val now = clock.nowMs()
                var updatedModel = metadata.model
                var found = false
                repository.updateDevice(deviceId) { existing ->
                    found = true
                    val profile = DeviceProfileClassifier.classifyProfile(
                        model = metadata.model ?: existing.model,
                        manufacturer = metadata.manufacturer ?: existing.manufacturer,
                        brand = metadata.brand ?: existing.brand,
                        productName = metadata.productName,
                        friendlyName = existing.friendlyName
                    )
                    val inferredCategory = DeviceProfileClassifier.classifyCategory(profile, existing.friendlyName)
                    val nextCategory = if (existing.isManual && existing.category != DeviceCategory.TV) {
                        existing.category
                    } else {
                        inferredCategory
                    }
                    val nextFriendly = if (
                        existing.friendlyName == existing.endpoint.host ||
                        existing.friendlyName.startsWith("adb-", ignoreCase = true) ||
                        existing.friendlyName.equals(DiscoveredEndpoint.ADB_DEVICE_FALLBACK_NAME, ignoreCase = true)
                    ) {
                        metadata.model?.takeIf { it.isNotBlank() } ?: existing.friendlyName
                    } else {
                        existing.friendlyName
                    }
                    updatedModel = metadata.model ?: existing.model
                    existing.copy(
                        friendlyName = nextFriendly,
                        model = metadata.model ?: existing.model,
                        manufacturer = metadata.manufacturer ?: existing.manufacturer,
                        brand = metadata.brand ?: existing.brand,
                        sdkInt = metadata.sdkInt ?: existing.sdkInt,
                        profile = profile,
                        category = nextCategory,
                        isTrusted = true,
                        pinnedCertSha256 = metadata.pinnedCertSha256 ?: existing.pinnedCertSha256,
                        lastConnectedAtMs = now,
                        capabilities = metadata.capabilities
                    )
                }
                if (!found) return@launch
                publishState()
                _events.tryEmit(DeckEvent.DeviceConnected(deviceId, updatedModel, metadata.capabilities))
            }
        }

        override fun onVolumeChanged(deviceId: DeviceId, volume: VolumeState) {
            if (repository.current().devices.none { it.id == deviceId }) return
            volumeStates[deviceId] = volume
            _events.tryEmit(DeckEvent.VolumeChanged(deviceId, volume))
            publishState()
        }

        override fun onPairingRejected(deviceId: DeviceId, reason: String) {
            _events.tryEmit(DeckEvent.PairingRejected(deviceId, reason))
        }

        override fun onDisconnected(deviceId: DeviceId, manual: Boolean, error: DeckError?) {
            powerStates.remove(deviceId)
            volumeStates.remove(deviceId)
            _events.tryEmit(DeckEvent.DeviceDisconnected(deviceId, manual, error))
            publishState()
        }

        override fun onTextCharsSkipped(deviceId: DeviceId, skippedCount: Int) {
            _events.tryEmit(DeckEvent.TextUnsupportedCharsSkipped(deviceId, skippedCount))
        }
    }

    private val subnetScanner = SubnetScanner(
        concurrency = config.subnetScanConcurrency,
        timeoutMs = config.subnetScanTimeoutMs,
        probe = portProbe,
        ioDispatcher = ioDispatcher,
        clock = clock
    )

    private val discoveryCoordinator = DiscoveryCoordinator(
        providers = discoveryProviders,
        subnetScanner = subnetScanner,
        scope = scope
    )

    private val started = AtomicBoolean(false)

    fun supportedProtocols(): Set<DeviceProtocol> = providers.keys

    fun start() {
        if (!started.compareAndSet(false, true)) return
        discoveryCoordinator.start()
        publishState()
        scope.launch {
            discoveryCoordinator.endpoints.collect { publishState() }
        }
        scope.launch {
            discoveryCoordinator.scanState.collect { scan ->
                synchronized(publishLock) {
                    _state.value = _state.value.copy(scan = scan)
                }
            }
        }
        scope.launch {
            networkMonitor.isWifiConnected.collect { wifi ->
                synchronized(publishLock) {
                    _state.value = _state.value.copy(isWifiConnected = wifi)
                }
            }
        }
        networkMonitor.start {
            discoveryCoordinator.restart()
            scope.launch { reconnectDisconnectedWarmSessions() }
        }
    }

    fun onForeground() {
        scope.launch { reconnectDisconnectedWarmSessions() }
    }

    fun onBackground() = Unit

    fun importAdbKey(keyPair: StoredKeyPair): Result<Unit> = runCatching {
        val imported = AdbCrypto.importKeyPair(keyStore, keyPair)
        cryptoRef.set(imported)
    }

    fun exportAdbKey(): StoredKeyPair = cryptoRef.get().exportKeyPair()

    // ── Discovery ─────────────────────────────────────────────────────────────

    fun startDiscovery() = discoveryCoordinator.start()
    fun stopDiscovery() = discoveryCoordinator.stop()
    fun refreshDiscovery() = discoveryCoordinator.restart()

    fun scanSubnet(prefixOverride: String? = null): Result<String> {
        val prefix = prefixOverride?.trim()?.trimEnd('.')?.takeIf { it.isNotEmpty() }
            ?: networkMonitor.localIpv4SubnetPrefix
            ?: return Result.failure(
                AdbDeckException(
                    DeckError.InvalidEndpoint("No active Wi-Fi IPv4 subnet detected. Pass a prefix like 192.168.29.")
                )
            )
        if (!EndpointParser.isValidSubnetPrefix(prefix)) {
            return Result.failure(
                AdbDeckException(
                    DeckError.InvalidEndpoint("Invalid subnet prefix \"$prefix\". Expected e.g. 192.168.29.")
                )
            )
        }
        discoveryCoordinator.startSubnetScan(
            subnetPrefix = prefix,
            excludeHost = networkMonitor.localIpv4Address,
            onCompleted = { scannedPrefix, foundCount ->
                _events.tryEmit(DeckEvent.SubnetScanCompleted(scannedPrefix, foundCount))
            }
        )
        return Result.success(prefix)
    }

    fun cancelScan() = discoveryCoordinator.cancelScan()

    // ── Device Management ─────────────────────────────────────────────────────

    suspend fun addManualDevice(
        rawEndpoint: String,
        customName: String? = null,
        category: DeviceCategory? = null,
        protocol: DeviceProtocol? = null,
        pairingPort: Int? = null,
        selectAndConnect: Boolean = true
    ): Result<DeviceRecord> {
        val parsed = EndpointParser.parse(
            rawInput = rawEndpoint,
            protocol = protocol,
            pairingPortOverride = pairingPort
        )
        if (parsed is EndpointParseResult.Error) {
            val err = DeckError.InvalidEndpoint(parsed.reason)
            _events.tryEmit(DeckEvent.ErrorOccurred(null, err))
            return Result.failure(AdbDeckException(err))
        }
        val endpoint = (parsed as EndpointParseResult.Success).endpoint
        if (endpoint.protocol !in providers) {
            val err = DeckError.UnsupportedProtocol(endpoint.protocol)
            _events.tryEmit(DeckEvent.ErrorOccurred(null, err))
            return Result.failure(AdbDeckException(err))
        }

        val existing = repository.current().devices.firstOrNull { it.endpoint.key == endpoint.key }
        val profile = DeviceProfileClassifier.classifyProfile(friendlyName = customName ?: existing?.friendlyName)
        val resolvedCategory = category ?: existing?.category ?: DeviceProfileClassifier.classifyCategory(profile, customName)
        val record = (existing ?: DeviceRecord(
            id = DeviceId("${endpoint.protocol.key}:${endpoint.host}:${endpoint.port}"),
            endpoint = endpoint,
            friendlyName = customName?.trim()?.takeIf { it.isNotEmpty() } ?: endpoint.host,
            category = resolvedCategory,
            profile = profile,
            isManual = true
        )).copy(
            endpoint = endpoint.copy(pairingPort = endpoint.pairingPort ?: existing?.endpoint?.pairingPort),
            customName = customName?.trim()?.takeIf { it.isNotEmpty() } ?: existing?.customName,
            category = resolvedCategory,
            isManual = true
        )
        val snapshot = repository.upsertDevice(record, setActive = selectAndConnect)
        val saved = snapshot.devices.first { it.endpoint.key == endpoint.key }
        publishState()
        if (selectAndConnect) {
            touchLru(saved.id)
            connectRecord(saved)
        }
        return Result.success(saved)
    }

    suspend fun adoptDiscoveredDevice(
        endpoint: DiscoveredEndpoint,
        customName: String? = null,
        selectAndConnect: Boolean = true
    ): Result<DeviceRecord> {
        val protocol = endpoint.protocol
        if (protocol !in providers) {
            val err = if (protocol == DeviceProtocol.ADB_TLS) {
                DeckError.TlsRequired(endpoint.host, endpoint.port)
            } else {
                DeckError.UnsupportedProtocol(protocol)
            }
            _events.tryEmit(DeckEvent.ErrorOccurred(null, err))
            return Result.failure(AdbDeckException(err))
        }

        val targetEndpoint = DeviceEndpoint(
            host = endpoint.host,
            port = endpoint.port,
            protocol = protocol,
            pairingPort = endpoint.pairingPort
                ?: if (protocol == DeviceProtocol.ATV_V2) DeviceEndpoint.DEFAULT_ATV_PAIRING_PORT else null
        )
        val profile = DeviceProfileClassifier.classifyProfile(friendlyName = endpoint.serviceName)
        val category = DeviceProfileClassifier.classifyCategory(profile, endpoint.serviceName)
        val record = DeviceRecord(
            id = DeviceId("${protocol.key}:${targetEndpoint.host}:${targetEndpoint.port}"),
            endpoint = targetEndpoint,
            friendlyName = endpoint.displayName,
            customName = customName?.trim()?.takeIf { it.isNotEmpty() },
            category = category,
            profile = profile,
            isManual = false,
            nsdServiceName = endpoint.serviceName.takeIf { it != targetEndpoint.host }
        )
        val snapshot = repository.upsertDevice(record, setActive = selectAndConnect)
        val saved = snapshot.devices.first { it.endpoint.key == targetEndpoint.key }
        publishState()
        if (selectAndConnect) {
            touchLru(saved.id)
            connectRecord(saved)
        }
        return Result.success(saved)
    }

    suspend fun pairWirelessAdb(
        host: String,
        pairingPort: Int,
        pinCode: String,
        connectPort: Int = DeviceEndpoint.DEFAULT_ADB_PORT,
        customName: String? = null
    ): Result<DeviceRecord> {
        val added = addManualDevice(
            rawEndpoint = "$host:$connectPort",
            customName = customName,
            protocol = DeviceProtocol.ADB_TLS,
            pairingPort = pairingPort,
            selectAndConnect = true
        ).getOrElse { return Result.failure(it) }
        submitPairingSecret(added.id, PairingSecret(code = pinCode, pairingPort = pairingPort))
            .onFailure { return Result.failure(it) }
        return Result.success(added)
    }

    suspend fun submitPairingSecret(deviceId: DeviceId, secret: PairingSecret): Result<Unit> {
        val session = sessionsMutex.withLock { sessions[deviceId] }
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(deviceId)))
        return session.submitPairingSecret(secret)
    }

    suspend fun cancelPairing(deviceId: DeviceId? = null) {
        val targetId = deviceId ?: repository.current().activeDeviceId ?: return
        sessionsMutex.withLock { sessions[targetId] }?.cancelPairing()
    }

    suspend fun selectDevice(deviceId: DeviceId, autoConnect: Boolean = true): Result<Unit> {
        val device = repository.current().devices.firstOrNull { it.id == deviceId }
            ?: return Result.failure(AdbDeckException(DeckError.DeviceNotFound(deviceId)))
        repository.setActiveDevice(deviceId)
        touchLru(deviceId)
        publishState()
        if (autoConnect) {
            connectRecord(device)
        }
        return Result.success(Unit)
    }

    suspend fun connect(deviceId: DeviceId? = null): Result<Unit> {
        val targetId = resolveTargetId(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.DeviceNotFound(DeviceId(""))))
        val device = repository.current().devices.firstOrNull { it.id == targetId }
            ?: return Result.failure(AdbDeckException(DeckError.DeviceNotFound(targetId)))
        connectRecord(device)
        return Result.success(Unit)
    }

    suspend fun disconnect(deviceId: DeviceId? = null) {
        val targetId = resolveTargetId(deviceId) ?: return
        manuallyDisconnected.add(targetId)
        sessionsMutex.withLock { sessions[targetId] }?.disconnect()
    }

    suspend fun reconnect(deviceId: DeviceId? = null): Result<Unit> {
        val targetId = resolveTargetId(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.DeviceNotFound(DeviceId(""))))
        val device = repository.current().devices.firstOrNull { it.id == targetId }
            ?: return Result.failure(AdbDeckException(DeckError.DeviceNotFound(targetId)))
        manuallyDisconnected.remove(targetId)
        sessionsMutex.withLock { sessions[targetId] }?.disconnect()
        connectRecord(device)
        return Result.success(Unit)
    }

    suspend fun renameDevice(deviceId: DeviceId, customName: String?) {
        repository.updateDevice(deviceId) {
            it.copy(customName = customName?.trim()?.takeIf { name -> name.isNotEmpty() })
        }
        publishState()
    }

    suspend fun updateDevice(
        deviceId: DeviceId,
        customName: String? = null,
        clearCustomName: Boolean = false,
        category: DeviceCategory? = null,
        endpoint: DeviceEndpoint? = null
    ) {
        if (endpoint != null && endpoint.protocol !in providers) {
            val err = DeckError.UnsupportedProtocol(endpoint.protocol)
            _events.tryEmit(DeckEvent.ErrorOccurred(deviceId, err))
            return
        }
        if (endpoint != null && repository.current().devices.any { it.id != deviceId && it.endpoint.key == endpoint.key }) {
            val err = DeckError.InvalidEndpoint("Another saved device already uses ${endpoint.host}:${endpoint.port}.")
            _events.tryEmit(DeckEvent.ErrorOccurred(deviceId, err))
            return
        }
        var endpointChanged = false
        repository.updateDevice(deviceId) { existing ->
            val nextEndpoint = endpoint ?: existing.endpoint
            if (nextEndpoint != existing.endpoint) endpointChanged = true
            val nextCustomName = when {
                clearCustomName -> null
                customName != null -> customName.trim().takeIf { it.isNotEmpty() }
                else -> existing.customName
            }
            existing.copy(
                customName = nextCustomName,
                category = category ?: existing.category,
                endpoint = nextEndpoint
            )
        }
        if (endpointChanged) {
            val old = sessionsMutex.withLock { sessions.remove(deviceId) }
            old?.close()
            statuses[deviceId] = ConnectionStatus.Disconnected
            powerStates.remove(deviceId)
            volumeStates.remove(deviceId)
        }
        publishState()
    }

    suspend fun removeDevice(deviceId: DeviceId) {
        // Remove from repository first so racing transport callbacks immediately see device is gone.
        repository.removeDevice(deviceId)
        manuallyDisconnected.remove(deviceId)
        val removed = sessionsMutex.withLock { sessions.remove(deviceId) }
        removed?.close()
        statuses.remove(deviceId)
        powerStates.remove(deviceId)
        volumeStates.remove(deviceId)
        publishState()
    }

    // ── Input Commands ────────────────────────────────────────────────────────

    suspend fun sendKey(
        key: RemoteKey,
        mode: PressMode = PressMode.TAP,
        deviceId: DeviceId? = null
    ): Result<Unit> {
        val (_, session) = resolveSession(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(resolveTargetId(deviceId) ?: DeviceId(""))))
        return session.sendKey(KeyInput.Standard(key), mode)
    }

    suspend fun sendRawKeyCode(
        code: Int,
        mode: PressMode = PressMode.TAP,
        deviceId: DeviceId? = null
    ): Result<Unit> {
        val (_, session) = resolveSession(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(resolveTargetId(deviceId) ?: DeviceId(""))))
        return session.sendKey(KeyInput.Raw(code), mode)
    }

    suspend fun keyDown(key: RemoteKey, deviceId: DeviceId? = null): Result<Unit> {
        val (_, session) = resolveSession(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(resolveTargetId(deviceId) ?: DeviceId(""))))
        return session.keyDown(KeyInput.Standard(key))
    }

    suspend fun keyUp(key: RemoteKey, deviceId: DeviceId? = null): Result<Unit> {
        val (_, session) = resolveSession(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(resolveTargetId(deviceId) ?: DeviceId(""))))
        return session.keyUp(KeyInput.Standard(key))
    }

    suspend fun broadcastKey(
        deviceIds: Set<DeviceId>,
        key: RemoteKey,
        mode: PressMode = PressMode.TAP
    ): BroadcastResult = coroutineScope {
        val input = KeyInput.Standard(key)
        val outcomes = deviceIds.map { id ->
            async {
                val session = sessionsMutex.withLock { sessions[id] }
                val res = session?.sendKey(input, mode)
                    ?: Result.failure(AdbDeckException(DeckError.NotConnected(id)))
                id to res
            }
        }.awaitAll()

        val succeeded = linkedSetOf<DeviceId>()
        val failed = linkedMapOf<DeviceId, DeckError>()
        for ((id, res) in outcomes) {
            if (res.isSuccess) succeeded.add(id)
            else {
                val ex = res.exceptionOrNull()
                failed[id] = (ex as? AdbDeckException)?.error
                    ?: DeckError.Io(ex?.message ?: "Broadcast command failed")
            }
        }
        val result = BroadcastResult(succeeded, failed)
        _events.tryEmit(DeckEvent.CommandBatchCompleted(key, result))
        result
    }

    suspend fun sendText(
        text: String,
        submit: Boolean = false,
        deviceId: DeviceId? = null
    ): Result<Unit> {
        val (_, session) = resolveSession(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(resolveTargetId(deviceId) ?: DeviceId(""))))
        return session.sendText(text, submit)
    }

    suspend fun launchApp(target: LaunchTarget, deviceId: DeviceId? = null): Result<Unit> {
        val (_, session) = resolveSession(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(resolveTargetId(deviceId) ?: DeviceId(""))))
        return session.launchApp(target)
    }

    suspend fun launchShortcut(shortcutId: String, deviceId: DeviceId? = null): Result<Unit> {
        val shortcut = repository.current().shortcuts.firstOrNull { it.id == shortcutId }
            ?: return Result.failure(AdbDeckException(DeckError.Io("Shortcut not found: $shortcutId")))
        return launchApp(shortcut.target, deviceId = deviceId ?: shortcut.deviceId)
    }

    // ── Device Inspection ─────────────────────────────────────────────────────

    suspend fun listInstalledApps(deviceId: DeviceId? = null): Result<List<AppEntry>> {
        val id = resolveTargetId(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(DeviceId(""))))
        val session = sessionsMutex.withLock { sessions[id] }
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(id)))
        return session.listLaunchableApps().onSuccess { apps ->
            _events.tryEmit(DeckEvent.AppsLoaded(id, apps))
        }
    }

    suspend fun clearRecentApps(deviceId: DeviceId? = null): Result<Int> {
        val id = resolveTargetId(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(DeviceId(""))))
        val session = sessionsMutex.withLock { sessions[id] }
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(id)))
        return session.clearRecentApps()
    }

    suspend fun refreshPowerState(deviceId: DeviceId? = null): Result<PowerState> {
        val id = resolveTargetId(deviceId)
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(DeviceId(""))))
        val session = sessionsMutex.withLock { sessions[id] }
            ?: return Result.failure(AdbDeckException(DeckError.NotConnected(id)))
        return session.queryPowerState().onSuccess { st ->
            powerStates[id] = st
            publishState()
        }
    }

    fun recommendedKeyGroups(deviceId: DeviceId? = null): List<KeyGroup> {
        val id = resolveTargetId(deviceId)
        val profile = id?.let { target ->
            repository.current().devices.firstOrNull { it.id == target }?.profile
        }
        return DeviceProfileClassifier.recommendedKeyGroups(
            profile ?: com.adbdeck.core.model.DeviceProfile.GENERIC_ANDROID_TV
        )
    }

    // ── Shortcuts ─────────────────────────────────────────────────────────────

    suspend fun addShortcut(
        label: String,
        target: LaunchTarget,
        deviceId: DeviceId? = null,
        id: String = "custom:${UUID.randomUUID()}"
    ): AppShortcut {
        val shortcut = AppShortcut(id = id, label = label.trim(), target = target, deviceId = deviceId)
        repository.addShortcut(shortcut)
        publishState()
        return shortcut
    }

    suspend fun removeShortcut(shortcutId: String) {
        repository.removeShortcut(shortcutId)
        publishState()
    }

    suspend fun reorderShortcuts(orderedIds: List<String>) {
        repository.reorderShortcuts(orderedIds)
        publishState()
    }

    suspend fun shutdown() {
        discoveryCoordinator.stop()
        networkMonitor.stop()
        val all = sessionsMutex.withLock {
            val list = sessions.values.toList()
            sessions.clear()
            list
        }
        all.forEach { it.close() }
        scope.cancel()
    }

    private suspend fun connectRecord(record: DeviceRecord) {
        manuallyDisconnected.remove(record.id)
        val provider = providers[record.endpoint.protocol] ?: run {
            val err = DeckError.UnsupportedProtocol(record.endpoint.protocol)
            statuses[record.id] = ConnectionStatus.Error(err)
            _events.tryEmit(DeckEvent.ErrorOccurred(record.id, err))
            publishState()
            return
        }
        val evicted = mutableListOf<TransportSession>()
        val session = sessionsMutex.withLock {
            val existing = sessions.remove(record.id)
            val chosen = if (existing != null && existing.protocol == record.endpoint.protocol) {
                existing
            } else {
                existing?.let(evicted::add)
                provider.createSession(record.id, transportCallbacks)
            }
            sessions[record.id] = chosen
            val activeId = repository.current().activeDeviceId
            while (sessions.size > config.maxWarmSessions) {
                val victimKey = sessions.keys.firstOrNull { it != activeId && it != record.id } ?: break
                sessions.remove(victimKey)?.let(evicted::add)
            }
            chosen
        }
        evicted.forEach { victim ->
            victim.close()
            statuses[victim.deviceId] = ConnectionStatus.Disconnected
            powerStates.remove(victim.deviceId)
            volumeStates.remove(victim.deviceId)
            publishState()
        }
        val stillOwner = sessionsMutex.withLock { sessions[record.id] === session }
        if (stillOwner) {
            session.connect(record)
        }
    }

    private suspend fun reconnectDisconnectedWarmSessions() {
        val activeIds = sessionsMutex.withLock { sessions.keys.toList() }
        val devicesById = repository.current().devices.associateBy { it.id }
        for (id in activeIds) {
            if (id in manuallyDisconnected) continue
            val st = statuses[id]
            if (st is ConnectionStatus.Connected ||
                st is ConnectionStatus.Connecting ||
                st is ConnectionStatus.Reconnecting ||
                st is ConnectionStatus.AwaitingAuthorization
            ) {
                continue
            }
            devicesById[id]?.let { connectRecord(it) }
        }
    }

    private suspend fun resolveSession(explicit: DeviceId?): Pair<DeviceId, TransportSession>? {
        val id = resolveTargetId(explicit) ?: return null
        val session = sessionsMutex.withLock {
            val s = sessions[id] ?: return@withLock null
            sessions.remove(id)
            sessions[id] = s
            s
        } ?: return null
        return id to session
    }

    private suspend fun touchLru(deviceId: DeviceId) {
        sessionsMutex.withLock {
            val s = sessions.remove(deviceId) ?: return
            sessions[deviceId] = s
        }
    }

    private fun resolveTargetId(explicit: DeviceId?): DeviceId? =
        explicit ?: repository.current().activeDeviceId

    private fun publishState() = synchronized(publishLock) {
        val snapshot = repository.current()
        val savedById = snapshot.devices.associateBy { it.id }
        val merged = DeviceRegistryMerger.merge(
            savedDevices = snapshot.devices,
            discoveredEndpoints = discoveryCoordinator.endpoints.value,
            statuses = statuses,
            powerStates = powerStates,
            volumeStates = volumeStates,
            activeDeviceId = snapshot.activeDeviceId,
            excludeHost = networkMonitor.localIpv4Address
        )
        if (merged.updatedSavedDevices.isNotEmpty() && batchPersistInFlight.compareAndSet(false, true)) {
            val patches = merged.updatedSavedDevices.mapNotNull { updated ->
                val prev = savedById[updated.id] ?: return@mapNotNull null
                DiscoveryPatch(
                    id = updated.id,
                    expectedHost = prev.endpoint.host,
                    expectedPort = prev.endpoint.port,
                    host = updated.endpoint.host,
                    port = updated.endpoint.port,
                    pairingPort = updated.endpoint.pairingPort,
                    friendlyName = updated.friendlyName,
                    nsdServiceName = updated.nsdServiceName
                )
            }
            if (patches.isNotEmpty()) {
                scope.launch {
                    try {
                        repository.applyDiscoveryPatches(patches)
                    } finally {
                        batchPersistInFlight.set(false)
                    }
                }
            } else {
                batchPersistInFlight.set(false)
            }
        }
        _state.value = DeckState(
            activeDeviceId = snapshot.activeDeviceId,
            devices = merged.devices,
            nearby = merged.nearby,
            shortcuts = snapshot.shortcuts,
            scan = discoveryCoordinator.scanState.value,
            isWifiConnected = networkMonitor.isWifiConnected.value
        )
    }
}

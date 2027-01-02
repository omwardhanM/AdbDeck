package io.github.omwardhanm.adbdeck.state

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.omwardhanm.adbdeck.BuildConfig
import io.github.omwardhanm.adbdeck.service.KeepAliveService
import com.adbdeck.android.AndroidAdbDeckFactory
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckEvent
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PairingChallenge
import com.adbdeck.core.model.PairingSecret
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.validation.EndpointParser
import com.adbdeck.engine.AdbDeckEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

class AdbDeckViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = UiPrefs(application)
    private val engine: AdbDeckEngine = AndroidAdbDeckFactory.create(application)

    private val bannerSeq = AtomicLong(0L)
    private var bannerJob: Job? = null
    private var appsLoadJob: Job? = null
    private var lastKeepAliveSignature: String? = null
    // Hold a strong ref here so KeepAliveService's WeakReference isn't GC'd while ViewModel lives.
    private val disconnectHandler: () -> Unit = { disconnectAllActive() }

    private val _uiState = MutableStateFlow(
        DeckUiState(
            themeMode = prefs.loadThemeMode(),
            dynamicColor = prefs.loadDynamicColor(),
            hapticsEnabled = prefs.loadHapticsEnabled(),
            keepRunningInBackground = prefs.loadKeepRunningInBackground(),
            seenNearbyKeys = prefs.loadSeenNearbyKeys(),
            activeTab = prefs.loadLastTab()
        )
    )
    val uiState: StateFlow<DeckUiState> = _uiState.asStateFlow()

    init {
        KeepAliveService.setDisconnectCallback(disconnectHandler)
        engine.start()
        viewModelScope.launch {
            engine.state.collect { deck ->
                var newlySeen: Set<String>? = null
                _uiState.update { current ->
                    val pairing = current.pairing?.let { p ->
                        val status = deck.devices.firstOrNull { it.device.id == p.deviceId }?.status
                        when (status) {
                            is ConnectionStatus.AwaitingAuthorization -> {
                                if (status.challenge != p.challenge) {
                                    p.copy(challenge = status.challenge, busy = false, errorMessage = null)
                                } else {
                                    p
                                }
                            }
                            null, ConnectionStatus.Disconnected -> null
                            else -> p
                        }
                    }
                    val closePairing = current.activeSheet == ActiveSheet.PAIRING && pairing == null
                    val nextSeen = if (current.activeSheet == ActiveSheet.DEVICES && deck.nearby.isNotEmpty()) {
                        mergeSeenNearbyKeys(current.seenNearbyKeys, deck.nearby)?.also { newlySeen = it }
                            ?: current.seenNearbyKeys
                    } else {
                        current.seenNearbyKeys
                    }
                    current.copy(
                        deck = deck,
                        pairing = pairing,
                        activeSheet = if (closePairing) ActiveSheet.NONE else current.activeSheet,
                        seenNearbyKeys = nextSeen
                    )
                }
                newlySeen?.let(prefs::saveSeenNearbyKeys)
                syncKeepAlive()
            }
        }
        viewModelScope.launch {
            engine.events.collect(::handleDeckEvent)
        }
    }

    fun onForeground() {
        KeepAliveService.setAppInForeground(true)
        engine.onForeground()
        syncKeepAlive(force = true)
    }

    fun onBackground() {
        KeepAliveService.setAppInForeground(false)
        engine.onBackground()
    }

    override fun onCleared() {
        super.onCleared()
        KeepAliveService.setDisconnectCallback(null)
        KeepAliveService.stop(getApplication())
        // Dedicated scope because viewModelScope is already cancelled in onCleared().
        CoroutineScope(Dispatchers.IO).launch {
            engine.shutdown()
        }
    }

    // ── Preferences & Navigation ──────────────────────────────────────────────

    fun setThemeMode(mode: ThemeMode) {
        prefs.saveThemeMode(mode)
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        prefs.saveDynamicColor(enabled)
        _uiState.update { it.copy(dynamicColor = enabled) }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        prefs.saveHapticsEnabled(enabled)
        _uiState.update { it.copy(hapticsEnabled = enabled) }
    }

    fun setKeepRunningInBackground(enabled: Boolean) {
        prefs.saveKeepRunningInBackground(enabled)
        _uiState.update { it.copy(keepRunningInBackground = enabled) }
        syncKeepAlive(force = true)
    }

    fun setActiveTab(tab: DeckTab) {
        prefs.saveLastTab(tab)
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun openSheet(sheet: ActiveSheet) {
        var newlySeen: Set<String>? = null
        _uiState.update { current ->
            val nextSeen = if (sheet == ActiveSheet.DEVICES && current.deck.nearby.isNotEmpty()) {
                mergeSeenNearbyKeys(current.seenNearbyKeys, current.deck.nearby)?.also { newlySeen = it }
                    ?: current.seenNearbyKeys
            } else {
                current.seenNearbyKeys
            }
            current.copy(activeSheet = sheet, seenNearbyKeys = nextSeen)
        }
        newlySeen?.let(prefs::saveSeenNearbyKeys)
        if (sheet == ActiveSheet.APPS) {
            val activeId = _uiState.value.deck.activeDeviceId
            if (activeId != null && _uiState.value.apps.loadedForDeviceId != activeId) {
                refreshInstalledApps()
            }
        }
    }

    fun closeSheet() {
        _uiState.update { current ->
            current.copy(
                activeSheet = ActiveSheet.NONE,
                textSkipWarning = null
            )
        }
    }

    fun dismissBanner() {
        bannerJob?.cancel()
        _uiState.update { it.copy(banner = null) }
    }

    // ── Remote Input ──────────────────────────────────────────────────────────

    fun sendKey(key: RemoteKey, mode: PressMode = PressMode.TAP) {
        viewModelScope.launch {
            engine.sendKey(key, mode)
        }
    }

    fun keyDown(key: RemoteKey) {
        viewModelScope.launch {
            engine.keyDown(key)
        }
    }

    fun keyUp(key: RemoteKey) {
        viewModelScope.launch {
            engine.keyUp(key)
        }
    }

    fun sendText(text: String, submit: Boolean, onResult: (Boolean) -> Unit = {}) {
        if (text.isEmpty() && !submit) {
            onResult(true)
            return
        }
        _uiState.update { it.copy(textSkipWarning = null) }
        viewModelScope.launch {
            engine.sendText(text, submit).fold(
                onSuccess = { onResult(true) },
                onFailure = { err ->
                    showBanner(err.message ?: "Failed to send text", BannerTone.ERROR)
                    onResult(false)
                }
            )
        }
    }

    fun launchShortcut(shortcutId: String) {
        viewModelScope.launch {
            engine.launchShortcut(shortcutId).onFailure { err ->
                showBanner(err.message ?: "Could not launch shortcut", BannerTone.ERROR)
            }
        }
    }

    fun launchApp(target: LaunchTarget) {
        viewModelScope.launch {
            engine.launchApp(target).onFailure { err ->
                showBanner(err.message ?: "Could not launch app", BannerTone.ERROR)
            }
        }
    }

    // ── Devices & Discovery ───────────────────────────────────────────────────

    fun scanDevices() {
        engine.refreshDiscovery()
        engine.scanSubnet().fold(
            onSuccess = { prefix -> showBanner("Scanning $prefix.x & mDNS…", BannerTone.INFO) },
            onFailure = { err -> showBanner(err.message ?: "Refreshing mDNS…", BannerTone.WARNING) }
        )
    }

    fun cancelScan() {
        engine.cancelScan()
    }

    fun selectDevice(deviceId: DeviceId) {
        viewModelScope.launch {
            engine.selectDevice(deviceId, autoConnect = true).onFailure { err ->
                showBanner(err.message ?: "Device selection failed", BannerTone.ERROR)
            }
        }
    }

    fun disconnectDevice(deviceId: DeviceId) {
        viewModelScope.launch { engine.disconnect(deviceId) }
    }

    fun reconnectActive() {
        val activeId = engine.state.value.activeDeviceId ?: return
        reconnectDevice(activeId)
    }

    private fun disconnectAllActive() {
        val targetIds = engine.state.value.devices
            .filter {
                it.status is ConnectionStatus.Connected ||
                    it.status is ConnectionStatus.Connecting ||
                    it.status is ConnectionStatus.Reconnecting ||
                    it.status is ConnectionStatus.AwaitingAuthorization
            }
            .map { it.device.id }
        if (targetIds.isEmpty()) return
        viewModelScope.launch {
            targetIds.forEach { engine.disconnect(it) }
        }
    }

    fun reconnectDevice(deviceId: DeviceId) {
        viewModelScope.launch {
            engine.reconnect(deviceId).onFailure { err ->
                showBanner(err.message ?: "Reconnect failed", BannerTone.ERROR)
            }
        }
    }

    fun renameDevice(deviceId: DeviceId, newName: String) {
        viewModelScope.launch {
            if (newName.isBlank()) {
                engine.updateDevice(deviceId, clearCustomName = true)
            } else {
                engine.renameDevice(deviceId, newName.trim())
            }
        }
    }

    fun removeDevice(deviceId: DeviceId) {
        viewModelScope.launch {
            engine.removeDevice(deviceId)
            showBanner("Device removed", BannerTone.INFO)
        }
    }

    fun addManualDevice(
        rawEndpoint: String,
        customName: String?,
        protocol: DeviceProtocol?,
        pairingPortRaw: String?,
        onResult: (Result<Unit>) -> Unit
    ) {
        val pairingPort = pairingPortRaw?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
        if (!pairingPortRaw.isNullOrBlank() && (pairingPort == null || pairingPort !in 1..65535)) {
            onResult(Result.failure(IllegalArgumentException("Enter a port between 1 and 65535")))
            return
        }
        viewModelScope.launch {
            val res = engine.addManualDevice(
                rawEndpoint = rawEndpoint.trim(),
                customName = customName?.trim()?.takeIf { it.isNotEmpty() },
                protocol = protocol,
                pairingPort = pairingPort,
                selectAndConnect = true
            )
            res.fold(
                onSuccess = {
                    onResult(Result.success(Unit))
                    if (_uiState.value.activeSheet == ActiveSheet.DEVICES) {
                        closeSheet()
                    }
                },
                onFailure = { onResult(Result.failure(it)) }
            )
        }
    }

    fun adoptDiscovered(endpoint: DiscoveredEndpoint) {
        viewModelScope.launch {
            engine.adoptDiscoveredDevice(endpoint, selectAndConnect = true).fold(
                onSuccess = {
                    if (_uiState.value.activeSheet == ActiveSheet.DEVICES) {
                        closeSheet()
                    }
                },
                onFailure = { err ->
                    showBanner(err.message ?: "Could not add device", BannerTone.ERROR)
                }
            )
        }
    }

    // ── Pairing ───────────────────────────────────────────────────────────────

    fun openPairingForDevice(deviceId: DeviceId) {
        val dev = _uiState.value.deck.devices.firstOrNull { it.device.id == deviceId } ?: return
        val status = dev.status as? ConnectionStatus.AwaitingAuthorization ?: return
        _uiState.update {
            it.copy(
                activeSheet = ActiveSheet.PAIRING,
                pairing = PairingSheetState(
                    deviceId = deviceId,
                    deviceName = dev.device.displayName,
                    challenge = status.challenge
                )
            )
        }
    }

    fun submitPairingSecret(code: String, pairingPortRaw: String? = null) {
        val pairing = _uiState.value.pairing ?: return
        val cleaned = when (val c = pairing.challenge) {
            is PairingChallenge.EnterHexCode -> DeckUiFormat.sanitizeHexCode(code, c.length)
            is PairingChallenge.EnterWirelessPin -> DeckUiFormat.sanitizeNumericPin(code, c.length)
            PairingChallenge.ConfirmOnDevice -> return
        }
        val port = pairingPortRaw?.trim()?.takeIf { it.isNotEmpty() }?.toIntOrNull()
            ?: (pairing.challenge as? PairingChallenge.EnterWirelessPin)?.pairingPort

        if (pairing.challenge is PairingChallenge.EnterWirelessPin) {
            if (!EndpointParser.isValidPinCode(cleaned, pairing.challenge.length)) {
                _uiState.update {
                    it.copy(pairing = pWithError(it.pairing, "Enter all ${pairing.challenge.length} digits."))
                }
                return
            }
            if (port == null || port !in 1..65535) {
                _uiState.update {
                    it.copy(pairing = pWithError(it.pairing, "Enter a port between 1 and 65535."))
                }
                return
            }
        } else if (pairing.challenge is PairingChallenge.EnterHexCode && cleaned.length != pairing.challenge.length) {
            _uiState.update {
                it.copy(pairing = pWithError(it.pairing, "Enter all ${pairing.challenge.length} hex characters."))
            }
            return
        }

        _uiState.update { it.copy(pairing = it.pairing?.copy(busy = true, errorMessage = null)) }
        viewModelScope.launch {
            engine.submitPairingSecret(pairing.deviceId, PairingSecret(code = cleaned, pairingPort = port))
                .onFailure { err ->
                    _uiState.update {
                        it.copy(
                            pairing = it.pairing?.copy(
                                busy = false,
                                errorMessage = err.message ?: "Pairing failed"
                            )
                        )
                    }
                }
        }
    }

    fun cancelPairing() {
        val id = _uiState.value.pairing?.deviceId
        viewModelScope.launch {
            engine.cancelPairing(id)
        }
        _uiState.update { current ->
            current.copy(
                pairing = null,
                activeSheet = if (current.activeSheet == ActiveSheet.PAIRING) ActiveSheet.NONE else current.activeSheet
            )
        }
    }

    // ── Apps & Shortcuts ──────────────────────────────────────────────────────

    fun refreshInstalledApps() {
        loadInstalledApps(forceConnected = false)
    }

    private fun loadInstalledApps(forceConnected: Boolean) {
        val active = engine.state.value.activeDevice ?: return
        val deviceId = active.device.id
        val deviceChanged = _uiState.value.apps.loadedForDeviceId != deviceId
        if (!forceConnected && active.status !is ConnectionStatus.Connected) {
            appsLoadJob?.cancel()
            _uiState.update {
                it.copy(
                    apps = it.apps.copy(
                        loading = false,
                        items = if (deviceChanged) emptyList() else it.apps.items,
                        loadedForDeviceId = if (deviceChanged) null else it.apps.loadedForDeviceId,
                        error = DeckUiFormat.appsDisconnectedMessage(active.device.displayName)
                    )
                )
            }
            return
        }
        appsLoadJob?.cancel()
        _uiState.update {
            it.copy(
                apps = it.apps.copy(
                    loading = true,
                    items = if (deviceChanged) emptyList() else it.apps.items,
                    loadedForDeviceId = if (deviceChanged) null else it.apps.loadedForDeviceId,
                    error = null
                )
            )
        }
        appsLoadJob = viewModelScope.launch {
            engine.listInstalledApps(deviceId).fold(
                onSuccess = { list ->
                    if (engine.state.value.activeDeviceId != deviceId) return@fold
                    _uiState.update {
                        it.copy(
                            apps = it.apps.copy(
                                loading = false,
                                items = list.sortedBy { app -> (app.label ?: app.packageName).lowercase() },
                                error = null,
                                loadedForDeviceId = deviceId
                            )
                        )
                    }
                },
                onFailure = { err ->
                    if (engine.state.value.activeDeviceId != deviceId) return@fold
                    val msg = err.message.orEmpty()
                    val friendly = when {
                        err is UnsupportedOperationException || msg.contains("not supported", ignoreCase = true) ->
                            DeckUiFormat.appsUnsupportedMessage(active.device.endpoint.protocol, active.device.displayName)
                        msg.startsWith("Device not connected:") ->
                            DeckUiFormat.appsDisconnectedMessage(active.device.displayName)
                        msg.isNotBlank() -> msg
                        else -> DeckUiFormat.appsDisconnectedMessage(active.device.displayName)
                    }
                    _uiState.update {
                        it.copy(
                            apps = it.apps.copy(
                                loading = false,
                                items = emptyList(),
                                loadedForDeviceId = null,
                                error = friendly
                            )
                        )
                    }
                }
            )
        }
    }

    fun updateAppSearchQuery(query: String) {
        _uiState.update { it.copy(apps = it.apps.copy(query = query)) }
    }

    fun togglePinApp(label: String, packageName: String, activityName: String?) {
        val existing = _uiState.value.deck.shortcuts.firstOrNull {
            val t = it.target
            t is LaunchTarget.Package &&
                t.packageName == packageName &&
                (t.activityName.orEmpty() == activityName.orEmpty())
        }
        viewModelScope.launch {
            if (existing != null) {
                engine.removeShortcut(existing.id)
                showBanner("Unpinned ${existing.label}", BannerTone.INFO)
            } else {
                engine.addShortcut(
                    label = label,
                    target = LaunchTarget.Package(packageName, activityName)
                )
                showBanner("Pinned $label", BannerTone.SUCCESS)
            }
        }
    }

    fun removeShortcut(shortcutId: String) {
        viewModelScope.launch { engine.removeShortcut(shortcutId) }
    }

    fun moveShortcut(shortcutId: String, delta: Int) {
        val list = _uiState.value.deck.shortcuts
        val idx = list.indexOfFirst { it.id == shortcutId }
        if (idx < 0) return
        val next = (idx + delta).coerceIn(0, list.lastIndex)
        if (next == idx) return
        val mutable = list.map { it.id }.toMutableList()
        val item = mutable.removeAt(idx)
        mutable.add(next, item)
        viewModelScope.launch { engine.reorderShortcuts(mutable) }
    }

    fun refreshPowerState() {
        viewModelScope.launch {
            engine.refreshPowerState().onFailure { err ->
                showBanner(err.message ?: "Power query unavailable", BannerTone.WARNING)
            }
        }
    }

    fun clearBackgroundApps() {
        val snap = _uiState.value
        if (snap.apps.clearing) return
        val active = engine.state.value.activeDevice ?: return
        if (active.status !is ConnectionStatus.Connected) {
            showBanner(DeckUiFormat.appsDisconnectedMessage(active.device.displayName), BannerTone.WARNING)
            return
        }
        val protocol = active.device.endpoint.protocol
        if (protocol != DeviceProtocol.ADB_TCP && protocol != DeviceProtocol.ADB_TLS) {
            showBanner("Clearing background apps requires ADB.", BannerTone.WARNING)
            return
        }
        val deviceId = active.device.id
        _uiState.update { it.copy(apps = it.apps.copy(clearing = true)) }
        viewModelScope.launch {
            try {
                engine.clearRecentApps(deviceId).fold(
                    onSuccess = { count ->
                        val msg = when (count) {
                            0 -> "No background apps to clear"
                            1 -> "Closed 1 background app"
                            else -> "Closed $count background apps"
                        }
                        showBanner(msg, BannerTone.SUCCESS)
                    },
                    onFailure = { err ->
                        showBanner(err.message ?: "Couldn't clear background apps", BannerTone.ERROR)
                    }
                )
            } finally {
                _uiState.update { it.copy(apps = it.apps.copy(clearing = false)) }
            }
        }
    }

    fun checkForUpdates() {
        if (_uiState.value.update.checking) return
        _uiState.update {
            it.copy(update = it.update.copy(checking = true, statusMessage = null))
        }
        viewModelScope.launch {
            val result = UpdateChecker.fetchLatestRelease(
                currentVersion = BuildConfig.VERSION_NAME,
                userAgent = "AdbDeck/${BuildConfig.VERSION_NAME}",
                preferredAbis = Build.SUPPORTED_ABIS.toList()
            )
            _uiState.update { current ->
                when (result) {
                    is UpdateCheckResult.UpdateAvailable -> current.copy(
                        update = UpdateUiState(
                            checking = false,
                            available = result.update,
                            statusMessage = null
                        )
                    )
                    UpdateCheckResult.UpToDate -> current.copy(
                        update = UpdateUiState(
                            checking = false,
                            available = null,
                            statusMessage = "Up to date · v${BuildConfig.VERSION_NAME}"
                        )
                    )
                    is UpdateCheckResult.Failed -> current.copy(
                        update = current.update.copy(
                            checking = false,
                            statusMessage = result.message
                        )
                    )
                }
            }
        }
    }

    // ── Events ────────────────────────────────────────────────────────────────

    private fun handleDeckEvent(event: DeckEvent) {
        when (event) {
            is DeckEvent.AuthorizationRequired -> {
                val dev = engine.state.value.devices.firstOrNull { it.device.id == event.deviceId }
                val name = dev?.device?.displayName ?: event.deviceId.value
                _uiState.update { current ->
                    current.copy(
                        activeSheet = ActiveSheet.PAIRING,
                        pairing = PairingSheetState(
                            deviceId = event.deviceId,
                            deviceName = name,
                            challenge = event.challenge,
                            errorMessage = null,
                            busy = false
                        )
                    )
                }
            }
            is DeckEvent.PairingRejected -> {
                _uiState.update { current ->
                    val updatedPairing = if (current.pairing?.deviceId == event.deviceId) {
                        current.pairing.copy(busy = false, errorMessage = event.reason)
                    } else current.pairing
                    current.copy(pairing = updatedPairing)
                }
            }
            is DeckEvent.DeviceConnected -> {
                val liveDeck = engine.state.value
                val shouldRefreshApps = _uiState.value.activeSheet == ActiveSheet.APPS &&
                    liveDeck.activeDeviceId == event.deviceId
                _uiState.update { current ->
                    val closePair = current.pairing?.deviceId == event.deviceId
                    current.copy(
                        pairing = if (closePair) null else current.pairing,
                        activeSheet = if (closePair && current.activeSheet == ActiveSheet.PAIRING) ActiveSheet.NONE else current.activeSheet
                    )
                }
                if (shouldRefreshApps) {
                    loadInstalledApps(forceConnected = true)
                }
                val label = liveDeck.devices.firstOrNull { it.device.id == event.deviceId }?.device?.displayName
                    ?: event.model
                    ?: "Device"
                showBanner("Connected to $label", BannerTone.SUCCESS)
            }
            is DeckEvent.ErrorOccurred -> {
                showBanner(event.error.message, BannerTone.ERROR)
                _uiState.update { current ->
                    val pairing = current.pairing?.let {
                        if (it.deviceId == event.deviceId) it.copy(busy = false, errorMessage = event.error.message) else it
                    }
                    current.copy(pairing = pairing)
                }
            }
            is DeckEvent.SubnetScanCompleted -> {
                showBanner("Found ${event.foundCount} on ${event.subnetPrefix}.x", BannerTone.INFO)
            }
            is DeckEvent.TextUnsupportedCharsSkipped -> {
                val noun = if (event.skippedCount == 1) "char" else "chars"
                _uiState.update {
                    it.copy(textSkipWarning = "Skipped ${event.skippedCount} unsupported $noun")
                }
            }
            is DeckEvent.DeviceDisconnected -> {
                val err = event.error
                if (!event.manual && err != null) {
                    showBanner("Disconnected: ${err.message}", BannerTone.WARNING)
                }
            }
            is DeckEvent.CommandBatchCompleted,
            is DeckEvent.AppsLoaded,
            is DeckEvent.VolumeChanged -> Unit
        }
    }

    private fun mergeSeenNearbyKeys(
        existing: Set<String>,
        nearby: List<DiscoveredEndpoint>
    ): Set<String>? {
        val keys = nearby.map(DeckUiFormat::nearbyKey)
        if (keys.all { it in existing }) return null
        return HashSet(existing).apply { addAll(keys) }
    }

    private fun syncKeepAlive(force: Boolean = false) {
        val snap = _uiState.value
        val connected = snap.deck.devices.filter { it.status is ConnectionStatus.Connected }
        if (!snap.keepRunningInBackground || connected.isEmpty()) {
            if (lastKeepAliveSignature != null || force) {
                lastKeepAliveSignature = null
                KeepAliveService.stop(getApplication())
            }
            return
        }
        val activeConnected = connected.firstOrNull { it.isActive } ?: connected.first()
        val title = if (connected.size == 1) {
            "Connected to ${activeConnected.device.displayName}"
        } else {
            "${connected.size} devices connected"
        }
        val subtitle = "${DeckUiFormat.protocolBadge(activeConnected.device.endpoint.protocol)} · Active"
        val sig = "$title|$subtitle"
        if (!force && sig == lastKeepAliveSignature) return
        lastKeepAliveSignature = sig
        KeepAliveService.sync(getApplication(), title, subtitle)
    }

    private fun pWithError(p: PairingSheetState?, message: String): PairingSheetState? =
        p?.copy(busy = false, errorMessage = message)

    private fun showBanner(message: String, tone: BannerTone) {
        val id = bannerSeq.incrementAndGet()
        _uiState.update { it.copy(banner = StatusBanner(id, message, tone)) }
        bannerJob?.cancel()
        bannerJob = viewModelScope.launch {
            delay(2_800L)
            _uiState.update { if (it.banner?.id == id) it.copy(banner = null) else it }
        }
    }
}

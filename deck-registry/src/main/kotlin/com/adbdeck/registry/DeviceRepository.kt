package com.adbdeck.registry

import com.adbdeck.core.model.AppShortcut
import com.adbdeck.core.model.DeviceCapabilities
import com.adbdeck.core.model.DeviceCategory
import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProfile
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.ports.TextStorage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class RegistrySnapshot(
    val devices: List<DeviceRecord> = emptyList(),
    val activeDeviceId: DeviceId? = null,
    val shortcuts: List<AppShortcut> = DefaultShortcuts.all()
)

object DefaultShortcuts {
    fun all(): List<AppShortcut> = listOf(
        AppShortcut("builtin:youtube", "YouTube", LaunchTarget.Package("com.google.android.youtube.tv")),
        AppShortcut("builtin:netflix", "Netflix", LaunchTarget.Package("com.netflix.ninja")),
        AppShortcut("builtin:prime", "Prime Video", LaunchTarget.Package("com.amazon.amazonvideo.livingroom")),
        AppShortcut("builtin:jiohotstar", "JioHotstar", LaunchTarget.Package("in.startv.hotstar")),
        AppShortcut("builtin:jiotvplus", "JioTV+", LaunchTarget.Package("com.jio.media.jiotvplus")),
        AppShortcut("builtin:sonyliv", "SonyLIV", LaunchTarget.Package("com.sonyliv")),
        AppShortcut("builtin:spotify", "Spotify", LaunchTarget.Package("com.spotify.tv.android"))
    )
}

object RegistryCodec {
    private const val SCHEMA_VERSION = 2

    fun encode(snapshot: RegistrySnapshot): String {
        val root = MinimalJson.objOf(
            "schemaVersion" to MinimalJson.num(SCHEMA_VERSION),
            "activeDeviceId" to MinimalJson.str(snapshot.activeDeviceId?.value),
            "devices" to JsonValue.Arr(snapshot.devices.map(::encodeDevice)),
            "shortcuts" to JsonValue.Arr(snapshot.shortcuts.map(::encodeShortcut))
        )
        return MinimalJson.stringify(root)
    }

    fun decode(json: String?): RegistrySnapshot {
        if (json.isNullOrBlank()) return RegistrySnapshot()
        val root = MinimalJson.parse(json) as? JsonValue.Obj ?: return RegistrySnapshot()
        val devices = root.arr("devices")?.items
            ?.mapNotNull { decodeDevice(it as? JsonValue.Obj) }
            ?.distinctBy { it.id }
            .orEmpty()
        val shortcutsArr = root.arr("shortcuts")
        val shortcuts = if (shortcutsArr != null) {
            shortcutsArr.items.mapNotNull { decodeShortcut(it as? JsonValue.Obj) }
        } else {
            DefaultShortcuts.all()
        }
        val activeId = root.string("activeDeviceId")?.takeIf { it.isNotBlank() }?.let(::DeviceId)
            ?.takeIf { id -> devices.any { it.id == id } }
        return RegistrySnapshot(devices = devices, activeDeviceId = activeId, shortcuts = shortcuts)
    }

    private fun encodeDevice(d: DeviceRecord): JsonValue.Obj = MinimalJson.objOf(
        "id" to MinimalJson.str(d.id.value),
        "protocol" to MinimalJson.str(d.endpoint.protocol.key),
        "host" to MinimalJson.str(d.endpoint.host),
        "port" to MinimalJson.num(d.endpoint.port),
        "pairingPort" to (d.endpoint.pairingPort?.let(MinimalJson::num) ?: JsonValue.Null),
        "friendlyName" to MinimalJson.str(d.friendlyName),
        "customName" to MinimalJson.str(d.customName),
        "model" to MinimalJson.str(d.model),
        "manufacturer" to MinimalJson.str(d.manufacturer),
        "brand" to MinimalJson.str(d.brand),
        "sdkInt" to (d.sdkInt?.let(MinimalJson::num) ?: JsonValue.Null),
        "category" to MinimalJson.str(d.category.key),
        "profile" to MinimalJson.str(d.profile.key),
        "isManual" to MinimalJson.bool(d.isManual),
        "isTrusted" to MinimalJson.bool(d.isTrusted),
        "lastConnectedAtMs" to MinimalJson.num(d.lastConnectedAtMs),
        "nsdServiceName" to MinimalJson.str(d.nsdServiceName),
        "pinnedCertSha256" to MinimalJson.str(d.pinnedCertSha256),
        "capabilities" to MinimalJson.objOf(
            "shellV2" to MinimalJson.bool(d.capabilities.shellV2),
            "cmdInput" to MinimalJson.bool(d.capabilities.cmdInput),
            "multiKeyEvent" to MinimalJson.bool(d.capabilities.multiKeyEvent),
            "longPressFlag" to MinimalJson.bool(d.capabilities.longPressFlag),
            "wakefulnessQuery" to MinimalJson.bool(d.capabilities.wakefulnessQuery),
            "leanbackQuery" to MinimalJson.bool(d.capabilities.leanbackQuery),
            "supportsVolumeFeedback" to MinimalJson.bool(d.capabilities.supportsVolumeFeedback),
            "supportsNativeLongPress" to MinimalJson.bool(d.capabilities.supportsNativeLongPress),
            "maxPayloadBytes" to MinimalJson.num(d.capabilities.maxPayloadBytes)
        )
    )

    private fun decodeDevice(obj: JsonValue.Obj?): DeviceRecord? {
        obj ?: return null
        val host = obj.string("host")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        // Schema v1 lacked "protocol"; default cleanly to ADB_TCP.
        val protocol = DeviceProtocol.fromKey(obj.string("protocol"))
        val port = obj.int("port")?.takeIf { it in 1..65535 } ?: protocol.defaultPort
        val pairingPort = obj.int("pairingPort")?.takeIf { it in 1..65535 }
        val id = obj.string("id")?.takeIf { it.isNotBlank() } ?: "${protocol.key}:$host:$port"
        val capsObj = obj.obj("capabilities")
        val caps = if (capsObj != null) {
            DeviceCapabilities(
                shellV2 = capsObj.bool("shellV2") ?: false,
                cmdInput = capsObj.bool("cmdInput") ?: false,
                multiKeyEvent = capsObj.bool("multiKeyEvent") ?: false,
                longPressFlag = capsObj.bool("longPressFlag") ?: false,
                wakefulnessQuery = capsObj.bool("wakefulnessQuery") ?: false,
                leanbackQuery = capsObj.bool("leanbackQuery") ?: false,
                supportsVolumeFeedback = capsObj.bool("supportsVolumeFeedback") ?: false,
                supportsNativeLongPress = capsObj.bool("supportsNativeLongPress") ?: false,
                maxPayloadBytes = capsObj.int("maxPayloadBytes")
                    ?.takeIf { it > 0 } ?: DeviceCapabilities.DEFAULT_MAX_PAYLOAD_BYTES
            )
        } else {
            DeviceCapabilities()
        }
        return DeviceRecord(
            id = DeviceId(id),
            endpoint = DeviceEndpoint(
                host = host,
                port = port,
                protocol = protocol,
                pairingPort = pairingPort
            ),
            friendlyName = obj.string("friendlyName")?.takeIf { it.isNotBlank() } ?: host,
            customName = obj.string("customName")?.takeIf { it.isNotBlank() },
            model = obj.string("model")?.takeIf { it.isNotBlank() },
            manufacturer = obj.string("manufacturer")?.takeIf { it.isNotBlank() },
            brand = obj.string("brand")?.takeIf { it.isNotBlank() },
            sdkInt = obj.int("sdkInt")?.takeIf { it > 0 },
            category = DeviceCategory.fromKey(obj.string("category")),
            profile = DeviceProfile.fromKey(obj.string("profile")),
            isManual = obj.bool("isManual") ?: false,
            isTrusted = obj.bool("isTrusted") ?: false,
            lastConnectedAtMs = obj.long("lastConnectedAtMs") ?: 0L,
            nsdServiceName = obj.string("nsdServiceName")?.takeIf { it.isNotBlank() },
            pinnedCertSha256 = obj.string("pinnedCertSha256")?.takeIf { it.isNotBlank() },
            capabilities = caps
        )
    }

    private fun encodeShortcut(s: AppShortcut): JsonValue.Obj {
        val targetObj = when (val t = s.target) {
            is LaunchTarget.Package -> MinimalJson.objOf(
                "type" to MinimalJson.str("package"),
                "packageName" to MinimalJson.str(t.packageName),
                "activityName" to MinimalJson.str(t.activityName)
            )
            is LaunchTarget.Uri -> MinimalJson.objOf(
                "type" to MinimalJson.str("uri"),
                "uri" to MinimalJson.str(t.uri)
            )
        }
        return MinimalJson.objOf(
            "id" to MinimalJson.str(s.id),
            "label" to MinimalJson.str(s.label),
            "deviceId" to MinimalJson.str(s.deviceId?.value),
            "target" to targetObj
        )
    }

    private fun decodeShortcut(obj: JsonValue.Obj?): AppShortcut? {
        obj ?: return null
        val id = obj.string("id")?.takeIf { it.isNotBlank() } ?: return null
        val label = obj.string("label")?.takeIf { it.isNotBlank() } ?: return null
        val targetObj = obj.obj("target") ?: return null
        val target = when (targetObj.string("type")) {
            "package" -> {
                val pkg = targetObj.string("packageName")?.takeIf { it.isNotBlank() } ?: return null
                LaunchTarget.Package(pkg, targetObj.string("activityName")?.takeIf { it.isNotBlank() })
            }
            "uri" -> {
                val uri = targetObj.string("uri")?.takeIf { it.isNotBlank() } ?: return null
                LaunchTarget.Uri(uri)
            }
            else -> return null
        }
        val deviceId = obj.string("deviceId")?.takeIf { it.isNotBlank() }?.let(::DeviceId)
        return AppShortcut(id = id, label = label, target = target, deviceId = deviceId)
    }
}

data class DiscoveryPatch(
    val id: DeviceId,
    val expectedHost: String,
    val expectedPort: Int,
    val host: String,
    val port: Int,
    val pairingPort: Int?,
    val friendlyName: String,
    val nsdServiceName: String?
)

class DeviceRepository(private val storage: TextStorage) {
    private val mutex = Mutex()

    @Volatile
    private var snapshot: RegistrySnapshot = RegistryCodec.decode(storage.read())

    fun current(): RegistrySnapshot = snapshot

    suspend fun upsertDevice(device: DeviceRecord, setActive: Boolean = false): RegistrySnapshot = mutex.withLock {
        // Match by endpoint key (not mutable host-derived id) to avoid DHCP record hijacking.
        val index = snapshot.devices.indexOfFirst { it.endpoint.key == device.endpoint.key }
        val updatedList = if (index >= 0) {
            val prev = snapshot.devices[index]
            val incomingFriendly = device.friendlyName.trim()
            val prevFriendly = prev.friendlyName.trim()
            val keepPrevFriendly = prevFriendly.isNotEmpty() &&
                prevFriendly != prev.endpoint.host &&
                !prevFriendly.startsWith("adb-", ignoreCase = true) &&
                !prevFriendly.equals("ADB Device", ignoreCase = true) &&
                (incomingFriendly.isEmpty() ||
                    incomingFriendly == device.endpoint.host ||
                    incomingFriendly.startsWith("adb-", ignoreCase = true) ||
                    incomingFriendly.equals("ADB Device", ignoreCase = true))
            val merged = device.copy(
                id = prev.id,
                endpoint = device.endpoint.copy(
                    pairingPort = device.endpoint.pairingPort ?: prev.endpoint.pairingPort
                ),
                friendlyName = if (keepPrevFriendly) prev.friendlyName else device.friendlyName,
                customName = device.customName ?: prev.customName,
                model = device.model ?: prev.model,
                manufacturer = device.manufacturer ?: prev.manufacturer,
                brand = device.brand ?: prev.brand,
                sdkInt = device.sdkInt ?: prev.sdkInt,
                profile = if (device.model == null && prev.model != null) prev.profile else device.profile,
                nsdServiceName = device.nsdServiceName ?: prev.nsdServiceName,
                pinnedCertSha256 = device.pinnedCertSha256 ?: prev.pinnedCertSha256,
                isManual = prev.isManual || device.isManual,
                isTrusted = prev.isTrusted || device.isTrusted,
                lastConnectedAtMs = maxOf(prev.lastConnectedAtMs, device.lastConnectedAtMs),
                capabilities = if (device.model == null && prev.model != null) prev.capabilities else device.capabilities
            )
            snapshot.devices.toMutableList().apply { set(index, merged) }
        } else {
            snapshot.devices + device
        }
        val targetId = if (index >= 0) snapshot.devices[index].id else device.id
        val next = snapshot.copy(
            devices = updatedList,
            activeDeviceId = if (setActive) targetId else snapshot.activeDeviceId
        )
        commitIfChangedLocked(next)
    }

    suspend fun updateDevice(
        deviceId: DeviceId,
        transform: (DeviceRecord) -> DeviceRecord
    ): RegistrySnapshot = mutex.withLock {
        var changed = false
        val updated = snapshot.devices.map { d ->
            if (d.id == deviceId) {
                val next = transform(d)
                if (next != d) changed = true
                next
            } else {
                d
            }
        }
        if (changed) {
            commitIfChangedLocked(snapshot.copy(devices = updated))
        } else {
            snapshot
        }
    }

    suspend fun applyDiscoveryPatches(patches: List<DiscoveryPatch>): RegistrySnapshot = mutex.withLock {
        if (patches.isEmpty()) return snapshot
        val byId = patches.associateBy { it.id }
        var changed = false
        val updated = snapshot.devices.map { current ->
            val patch = byId[current.id] ?: return@map current
            // Skip if user/probe concurrently changed host or port since the merge snapshot.
            if (current.endpoint.host != patch.expectedHost || current.endpoint.port != patch.expectedPort) {
                return@map current
            }
            val next = current.copy(
                endpoint = current.endpoint.copy(
                    host = patch.host,
                    port = patch.port,
                    pairingPort = patch.pairingPort ?: current.endpoint.pairingPort
                ),
                friendlyName = if (current.friendlyName == current.endpoint.host ||
                    current.friendlyName.startsWith("adb-", ignoreCase = true) ||
                    current.friendlyName.equals("ADB Device", ignoreCase = true)
                ) {
                    patch.friendlyName
                } else {
                    current.friendlyName
                },
                nsdServiceName = current.nsdServiceName ?: patch.nsdServiceName
            )
            if (next != current) changed = true
            next
        }
        if (changed) commitIfChangedLocked(snapshot.copy(devices = updated)) else snapshot
    }

    suspend fun removeDevice(deviceId: DeviceId): RegistrySnapshot = mutex.withLock {
        val remaining = snapshot.devices.filterNot { it.id == deviceId }
        val nextActive = if (snapshot.activeDeviceId == deviceId) {
            remaining.maxByOrNull { it.lastConnectedAtMs }?.id
        } else {
            snapshot.activeDeviceId
        }
        commitIfChangedLocked(snapshot.copy(devices = remaining, activeDeviceId = nextActive))
    }

    suspend fun setActiveDevice(deviceId: DeviceId?): RegistrySnapshot = mutex.withLock {
        if (deviceId != null && snapshot.devices.none { it.id == deviceId }) return snapshot
        if (snapshot.activeDeviceId == deviceId) return snapshot
        commitIfChangedLocked(snapshot.copy(activeDeviceId = deviceId))
    }

    suspend fun addShortcut(shortcut: AppShortcut): RegistrySnapshot = mutex.withLock {
        val idx = snapshot.shortcuts.indexOfFirst { it.id == shortcut.id }
        val nextList = if (idx >= 0) {
            snapshot.shortcuts.toMutableList().apply { set(idx, shortcut) }
        } else {
            snapshot.shortcuts + shortcut
        }
        commitIfChangedLocked(snapshot.copy(shortcuts = nextList))
    }

    suspend fun removeShortcut(shortcutId: String): RegistrySnapshot = mutex.withLock {
        commitIfChangedLocked(snapshot.copy(shortcuts = snapshot.shortcuts.filterNot { it.id == shortcutId }))
    }

    suspend fun reorderShortcuts(orderedIds: List<String>): RegistrySnapshot = mutex.withLock {
        val byId = snapshot.shortcuts.associateBy { it.id }
        val orderedSet = orderedIds.toHashSet()
        val reordered = buildList {
            orderedIds.forEach { id -> byId[id]?.let(::add) }
            snapshot.shortcuts.forEach { s -> if (s.id !in orderedSet) add(s) }
        }
        commitIfChangedLocked(snapshot.copy(shortcuts = reordered))
    }

    private fun commitIfChangedLocked(next: RegistrySnapshot): RegistrySnapshot {
        if (next == snapshot) return snapshot
        storage.write(RegistryCodec.encode(next))
        snapshot = next
        return next
    }
}

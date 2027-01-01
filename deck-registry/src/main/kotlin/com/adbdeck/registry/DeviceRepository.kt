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
            sdkInt = obj.int("sdkInt"),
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

class DeviceRepository(private val storage: TextStorage) {
    private val mutex = Mutex()
    private var snapshot: RegistrySnapshot = RegistryCodec.decode(storage.read())

    fun current(): RegistrySnapshot = snapshot

    suspend fun upsertDevice(device: DeviceRecord, setActive: Boolean = false): RegistrySnapshot = mutex.withLock {
        val index = snapshot.devices.indexOfFirst {
            it.id == device.id || it.endpoint.key == device.endpoint.key
        }
        val updatedList = if (index >= 0) {
            val prev = snapshot.devices[index]
            val merged = device.copy(
                id = prev.id,
                endpoint = device.endpoint.copy(
                    pairingPort = device.endpoint.pairingPort ?: prev.endpoint.pairingPort
                ),
                customName = device.customName ?: prev.customName,
                nsdServiceName = device.nsdServiceName ?: prev.nsdServiceName,
                pinnedCertSha256 = device.pinnedCertSha256 ?: prev.pinnedCertSha256,
                isManual = prev.isManual || device.isManual,
                isTrusted = prev.isTrusted || device.isTrusted,
                lastConnectedAtMs = maxOf(prev.lastConnectedAtMs, device.lastConnectedAtMs)
            )
            snapshot.devices.toMutableList().apply { set(index, merged) }
        } else {
            snapshot.devices + device
        }
        val targetId = if (index >= 0) snapshot.devices[index].id else device.id
        snapshot = snapshot.copy(
            devices = updatedList,
            activeDeviceId = if (setActive) targetId else snapshot.activeDeviceId
        )
        persistLocked()
        snapshot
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
            snapshot = snapshot.copy(devices = updated)
            persistLocked()
        }
        snapshot
    }

    suspend fun applyBatchUpdates(updates: List<DeviceRecord>): RegistrySnapshot = mutex.withLock {
        if (updates.isEmpty()) return snapshot
        val byId = updates.associateBy { it.id }
        snapshot = snapshot.copy(
            devices = snapshot.devices.map { byId[it.id] ?: it }
        )
        persistLocked()
        snapshot
    }

    suspend fun removeDevice(deviceId: DeviceId): RegistrySnapshot = mutex.withLock {
        val remaining = snapshot.devices.filterNot { it.id == deviceId }
        val nextActive = if (snapshot.activeDeviceId == deviceId) {
            remaining.maxByOrNull { it.lastConnectedAtMs }?.id
        } else {
            snapshot.activeDeviceId
        }
        snapshot = snapshot.copy(devices = remaining, activeDeviceId = nextActive)
        persistLocked()
        snapshot
    }

    suspend fun setActiveDevice(deviceId: DeviceId?): RegistrySnapshot = mutex.withLock {
        if (snapshot.activeDeviceId == deviceId) return snapshot
        snapshot = snapshot.copy(activeDeviceId = deviceId)
        persistLocked()
        snapshot
    }

    suspend fun addShortcut(shortcut: AppShortcut): RegistrySnapshot = mutex.withLock {
        val withoutDup = snapshot.shortcuts.filterNot { it.id == shortcut.id }
        snapshot = snapshot.copy(shortcuts = withoutDup + shortcut)
        persistLocked()
        snapshot
    }

    suspend fun removeShortcut(shortcutId: String): RegistrySnapshot = mutex.withLock {
        snapshot = snapshot.copy(shortcuts = snapshot.shortcuts.filterNot { it.id == shortcutId })
        persistLocked()
        snapshot
    }

    suspend fun reorderShortcuts(orderedIds: List<String>): RegistrySnapshot = mutex.withLock {
        val byId = snapshot.shortcuts.associateBy { it.id }
        val orderedSet = orderedIds.toHashSet()
        val reordered = buildList {
            orderedIds.forEach { id -> byId[id]?.let(::add) }
            snapshot.shortcuts.forEach { s -> if (s.id !in orderedSet) add(s) }
        }
        snapshot = snapshot.copy(shortcuts = reordered)
        persistLocked()
        snapshot
    }

    private fun persistLocked() {
        storage.write(RegistryCodec.encode(snapshot))
    }
}

package com.adbdeck.core.model

@JvmInline
value class DeviceId(val value: String) {
    override fun toString(): String = value
}

enum class DeviceProtocol(val key: String, val defaultPort: Int) {
    ADB_TCP("adb_tcp", 5555),
    ATV_V2("atv_v2", 6466),
    ADB_TLS("adb_tls", 5555);

    companion object {
        fun fromKey(raw: String?): DeviceProtocol =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: ADB_TCP
    }
}

enum class DeviceCategory(val key: String) {
    TV("tv"),
    STB("stb"),
    STREAMING_BOX("streaming_box"),
    OTHER("other");

    companion object {
        fun fromKey(raw: String?): DeviceCategory =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: TV
    }
}

enum class DeviceProfile(val key: String) {
    GENERIC_ANDROID_TV("generic_android_tv"),
    GOOGLE_TV("google_tv"),
    JIO_STB("jio_stb"),
    AIRTEL_XSTREAM("airtel_xstream"),
    OTHER_STB("other_stb");

    companion object {
        fun fromKey(raw: String?): DeviceProfile =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: GENERIC_ANDROID_TV
    }
}

data class DeviceEndpoint(
    val host: String,
    val port: Int = DEFAULT_ADB_PORT,
    val protocol: DeviceProtocol = DeviceProtocol.ADB_TCP,
    val pairingPort: Int? = null
) {
    init {
        require(host.isNotBlank()) { "Endpoint host must not be blank" }
        require(port in 1..65535) { "Endpoint port must be in 1..65535, got $port" }
        pairingPort?.let { require(it in 1..65535) { "Pairing port must be in 1..65535, got $it" } }
    }

    val key: String get() = "${protocol.key}:$host:$port"

    companion object {
        const val DEFAULT_ADB_PORT = 5555
        const val DEFAULT_ATV_REMOTE_PORT = 6466
        const val DEFAULT_ATV_PAIRING_PORT = 6467
    }
}

data class DeviceCapabilities(
    val shellV2: Boolean = false,
    val cmdInput: Boolean = false,
    val multiKeyEvent: Boolean = false,
    val longPressFlag: Boolean = false,
    val wakefulnessQuery: Boolean = false,
    val leanbackQuery: Boolean = false,
    val supportsVolumeFeedback: Boolean = false,
    val supportsNativeLongPress: Boolean = false,
    val maxPayloadBytes: Int = DEFAULT_MAX_PAYLOAD_BYTES
) {
    companion object {
        const val DEFAULT_MAX_PAYLOAD_BYTES = 256 * 1024
    }
}

data class DeviceRecord(
    val id: DeviceId,
    val endpoint: DeviceEndpoint,
    val friendlyName: String,
    val customName: String? = null,
    val model: String? = null,
    val manufacturer: String? = null,
    val brand: String? = null,
    val sdkInt: Int? = null,
    val category: DeviceCategory = DeviceCategory.TV,
    val profile: DeviceProfile = DeviceProfile.GENERIC_ANDROID_TV,
    val isManual: Boolean = false,
    val isTrusted: Boolean = false,
    val lastConnectedAtMs: Long = 0L,
    val nsdServiceName: String? = null,
    val pinnedCertSha256: String? = null,
    val capabilities: DeviceCapabilities = DeviceCapabilities()
) {
    val displayName: String
        get() {
            customName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            val friendly = friendlyName.trim()
            val cleanModel = model?.trim()?.takeIf { it.isNotEmpty() }
            if (friendly.isEmpty() ||
                friendly == endpoint.host ||
                friendly.startsWith("adb-", ignoreCase = true) ||
                friendly.equals(DiscoveredEndpoint.ADB_DEVICE_FALLBACK_NAME, ignoreCase = true)
            ) {
                if (cleanModel != null) return cleanModel
            }
            return friendly.ifEmpty { cleanModel ?: endpoint.host }
        }
}

enum class DiscoverySource(val key: String) {
    MDNS_ADB("mdns_adb"),
    MDNS_ADB_TLS("mdns_adb_tls"),
    MDNS_ADB_TLS_PAIRING("mdns_adb_tls_pairing"),
    MDNS_ATV_REMOTE2("mdns_atv_remote2"),
    SUBNET_PROBE("subnet_probe");

    companion object {
        fun fromKey(raw: String?): DiscoverySource =
            entries.firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: SUBNET_PROBE
    }
}

data class DiscoveredEndpoint(
    val id: String,
    val host: String,
    val port: Int,
    val serviceName: String,
    val source: DiscoverySource,
    val requiresTls: Boolean = false,
    val pairingPort: Int? = null,
    val isReachable: Boolean = true,
    val discoveredAtMs: Long = 0L,
    val displayNameOverride: String? = null
) {
    val protocol: DeviceProtocol
        get() = when (source) {
            DiscoverySource.MDNS_ATV_REMOTE2 -> DeviceProtocol.ATV_V2
            DiscoverySource.MDNS_ADB_TLS, DiscoverySource.MDNS_ADB_TLS_PAIRING -> DeviceProtocol.ADB_TLS
            DiscoverySource.MDNS_ADB, DiscoverySource.SUBNET_PROBE -> DeviceProtocol.ADB_TCP
        }

    val displayName: String
        get() = displayNameOverride?.trim()?.takeIf { it.isNotEmpty() } ?: serviceName.ifBlank { host }

    companion object {
        const val ADB_DEVICE_FALLBACK_NAME = "ADB Device"
    }
}

data class VolumeState(
    val level: Int,
    val maxLevel: Int,
    val muted: Boolean
)

data class PairingSecret(
    val code: String,
    val pairingPort: Int? = null
)

data class AppEntry(
    val packageName: String,
    val activityName: String? = null,
    val label: String? = null
) {
    val componentName: String?
        get() = activityName?.takeIf { it.isNotBlank() }?.let { "$packageName/$it" }
}

sealed interface LaunchTarget {
    data class Package(
        val packageName: String,
        val activityName: String? = null
    ) : LaunchTarget {
        init {
            require(packageName.isNotBlank()) { "Package name must not be blank" }
        }
    }

    data class Uri(val uri: String) : LaunchTarget {
        init {
            require(uri.isNotBlank()) { "URI must not be blank" }
        }
    }
}

data class AppShortcut(
    val id: String,
    val label: String,
    val target: LaunchTarget,
    val deviceId: DeviceId? = null
)

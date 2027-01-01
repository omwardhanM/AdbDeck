package io.github.omwardhanm.adbdeck.state

import com.adbdeck.core.model.AppEntry
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckState
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProfile
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.KeyGroup
import com.adbdeck.core.model.PairingChallenge
import com.adbdeck.core.model.PowerState

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark");

    companion object {
        fun fromKey(raw: String?): ThemeMode =
            entries.firstOrNull { it.key == raw } ?: SYSTEM
    }
}

enum class DeckTab(val key: String, val label: String) {
    DECK("deck", "Deck"),
    NUM("num", "Num"),
    MEDIA("media", "Media");

    companion object {
        fun fromKey(raw: String?): DeckTab =
            entries.firstOrNull { it.key == raw } ?: DECK
    }
}

enum class ActiveSheet {
    NONE,
    DEVICES,
    APPS,
    KEYBOARD,
    PAIRING,
    SETTINGS
}

enum class BannerTone {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

data class StatusBanner(
    val id: Long,
    val message: String,
    val tone: BannerTone = BannerTone.INFO
)

data class AppsSheetState(
    val loading: Boolean = false,
    val items: List<AppEntry> = emptyList(),
    val error: String? = null,
    val query: String = "",
    val loadedForDeviceId: DeviceId? = null
)

data class PairingSheetState(
    val deviceId: DeviceId,
    val deviceName: String,
    val challenge: PairingChallenge,
    val errorMessage: String? = null,
    val busy: Boolean = false
)

data class UpdateUiState(
    val checking: Boolean = false,
    val available: AvailableUpdate? = null,
    val statusMessage: String? = null
)

data class DeckUiState(
    val deck: DeckState = DeckState(),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val keepRunningInBackground: Boolean = false,
    val showRunningNotification: Boolean = false,
    val seenNearbyKeys: Set<String> = emptySet(),
    val activeTab: DeckTab = DeckTab.DECK,
    val activeSheet: ActiveSheet = ActiveSheet.NONE,
    val apps: AppsSheetState = AppsSheetState(),
    val pairing: PairingSheetState? = null,
    val update: UpdateUiState = UpdateUiState(),
    val banner: StatusBanner? = null,
    val textSkipWarning: String? = null
) {
    val activeDeviceConnected: Boolean
        get() = deck.activeDevice?.status is ConnectionStatus.Connected

    val showStbColorRow: Boolean
        get() = DeckUiFormat.isStbProfile(deck.activeDevice?.device?.profile)

    val unseenNearbyCount: Int
        get() = deck.nearby.count { DeckUiFormat.nearbyKey(it) !in seenNearbyKeys }
}

object DeckUiFormat {
    fun nearbyKey(endpoint: DiscoveredEndpoint): String =
        "${endpoint.protocol.key}:${endpoint.host}:${endpoint.port}"

    fun protocolBadge(protocol: DeviceProtocol): String = when (protocol) {
        DeviceProtocol.ADB_TCP -> "ADB"
        DeviceProtocol.ATV_V2 -> "ATV"
        DeviceProtocol.ADB_TLS -> "TLS"
    }

    fun protocolDescription(protocol: DeviceProtocol): String = when (protocol) {
        DeviceProtocol.ADB_TCP -> "Classic ADB · TCP 5555"
        DeviceProtocol.ATV_V2 -> "Android TV Remote v2 · 6466"
        DeviceProtocol.ADB_TLS -> "Wireless Debugging · TLS"
    }

    fun profileLabel(profile: DeviceProfile): String = when (profile) {
        DeviceProfile.JIO_STB -> "Jio STB"
        DeviceProfile.AIRTEL_XSTREAM -> "Airtel Xstream"
        DeviceProfile.OTHER_STB -> "Set-Top Box"
        DeviceProfile.GOOGLE_TV -> "Google TV"
        DeviceProfile.GENERIC_ANDROID_TV -> "Android TV"
    }

    fun isStbProfile(profile: DeviceProfile?): Boolean = when (profile) {
        DeviceProfile.JIO_STB,
        DeviceProfile.AIRTEL_XSTREAM,
        DeviceProfile.OTHER_STB -> true
        else -> false
    }

    fun statusLabel(status: ConnectionStatus): String = when (status) {
        is ConnectionStatus.Connected -> {
            val ms = status.lastLatencyMs
            if (ms != null) "Connected · ${ms}ms" else "Connected"
        }
        is ConnectionStatus.Connecting -> "Connecting…"
        is ConnectionStatus.AwaitingAuthorization -> when (status.challenge) {
            PairingChallenge.ConfirmOnDevice -> "Allow on TV"
            is PairingChallenge.EnterHexCode -> "Enter hex code"
            is PairingChallenge.EnterWirelessPin -> "Enter 6-digit PIN"
        }
        is ConnectionStatus.Reconnecting -> "Reconnecting (${status.attempt})"
        is ConnectionStatus.Error -> status.error.message
        ConnectionStatus.Disconnected -> "Disconnected"
    }

    fun powerLabel(state: PowerState): String = when (state) {
        PowerState.AWAKE -> "Awake"
        PowerState.ASLEEP -> "Asleep"
        PowerState.DOZING -> "Dozing"
        PowerState.UNKNOWN -> "Unknown"
    }

    fun sanitizeHexCode(raw: String, maxLength: Int = 6): String =
        raw.uppercase().filter { it in '0'..'9' || it in 'A'..'F' }.take(maxLength)

    fun sanitizeNumericPin(raw: String, maxLength: Int = 6): String =
        raw.filter { it.isDigit() }.take(maxLength)

    fun defaultTabForGroups(groups: List<KeyGroup>): DeckTab =
        if (groups.indexOf(KeyGroup.STB_CHANNELS) in 0..3 && groups.contains(KeyGroup.STB_COLOR)) {
            DeckTab.NUM
        } else {
            DeckTab.DECK
        }

    fun appsDisconnectedMessage(deviceName: String?): String =
        if (!deviceName.isNullOrBlank()) {
            "Connect to $deviceName to browse installed apps."
        } else {
            "Connect to a TV or STB to browse installed apps."
        }

    fun appsUnsupportedMessage(protocol: DeviceProtocol?, deviceName: String?): String {
        val proto = protocol?.let { protocolBadge(it) } ?: "this protocol"
        val target = deviceName?.takeIf { it.isNotBlank() } ?: "this device"
        return "Installed app browsing isn't supported over $proto on $target. Use pinned shortcuts or switch to ADB (port 5555)."
    }

    fun capabilityBadges(
        shellV2: Boolean,
        cmdInput: Boolean,
        multiKey: Boolean,
        volumeFeedback: Boolean,
        nativeLongPress: Boolean
    ): List<String> = buildList {
        if (shellV2) add("shell_v2")
        if (cmdInput) add("cmd input")
        if (multiKey) add("multi-key")
        if (volumeFeedback) add("volume")
        if (nativeLongPress) add("native hold")
    }
}

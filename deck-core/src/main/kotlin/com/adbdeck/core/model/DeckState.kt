package com.adbdeck.core.model

sealed class DeckError(open val message: String) {
    data class ConnectionRefused(val host: String, val port: Int) :
        DeckError("Connection refused at $host:$port")

    data class Timeout(val operation: String, val timeoutMs: Long) :
        DeckError("Timed out during $operation after ${timeoutMs}ms")

    data class Unreachable(val host: String, val port: Int) :
        DeckError("Device unreachable at $host:$port")

    data object AuthRejected :
        DeckError("ADB authorization was rejected by the device")

    data object AuthPromptTimedOut :
        DeckError("Timed out waiting for authorization on the device screen")

    data class PairingFailed(val reason: String) :
        DeckError("Pairing failed: $reason")

    data class CertificateMismatch(val expectedSha256: String, val actualSha256: String) :
        DeckError("Device TLS certificate changed — re-pair to trust the new identity")

    data class TlsRequired(val host: String, val port: Int) :
        DeckError("Device at $host:$port requires ADB TLS / Wireless Debugging pairing")

    data class UnsupportedProtocol(val protocol: DeviceProtocol) :
        DeckError("No transport registered for protocol ${protocol.key}")

    data class UnsupportedOperation(val operation: String, val protocol: DeviceProtocol) :
        DeckError("$operation is not supported over ${protocol.key}")

    data class ProtocolError(val detail: String) :
        DeckError("Protocol error: $detail")

    data object StreamClosed :
        DeckError("Transport stream closed")

    data class DeviceNotFound(val deviceId: DeviceId) :
        DeckError("Device not found: ${deviceId.value}")

    data class NotConnected(val deviceId: DeviceId) :
        DeckError("Device not connected: ${deviceId.value}")

    data class InvalidEndpoint(val reason: String) :
        DeckError(reason)

    data class CommandFailed(val exitCode: Int, val stderr: String) :
        DeckError("Command failed (exit=$exitCode): ${stderr.ifBlank { "no output" }}")

    data class Io(override val message: String) : DeckError(message)
}

sealed interface PairingChallenge {
    data object ConfirmOnDevice : PairingChallenge
    data class EnterHexCode(val length: Int = 6) : PairingChallenge
    data class EnterWirelessPin(val length: Int = 6, val pairingPort: Int? = null) : PairingChallenge
}

sealed interface ConnectionStatus {
    data object Disconnected : ConnectionStatus

    data class Connecting(val attempt: Int = 1) : ConnectionStatus

    data class AwaitingAuthorization(
        val challenge: PairingChallenge = PairingChallenge.ConfirmOnDevice
    ) : ConnectionStatus

    data class Connected(
        val sinceMs: Long,
        val model: String? = null,
        val lastLatencyMs: Long? = null
    ) : ConnectionStatus

    data class Reconnecting(
        val attempt: Int,
        val lastError: DeckError? = null
    ) : ConnectionStatus

    data class Error(val error: DeckError) : ConnectionStatus
}

data class DeviceState(
    val device: DeviceRecord,
    val status: ConnectionStatus = ConnectionStatus.Disconnected,
    val isOnline: Boolean = false,
    val powerState: PowerState = PowerState.UNKNOWN,
    val volume: VolumeState? = null,
    val isActive: Boolean = false
)

data class ScanState(
    val isScanning: Boolean = false,
    val scanned: Int = 0,
    val total: Int = 0,
    val subnetPrefix: String? = null
)

data class DeckState(
    val activeDeviceId: DeviceId? = null,
    val devices: List<DeviceState> = emptyList(),
    val nearby: List<DiscoveredEndpoint> = emptyList(),
    val shortcuts: List<AppShortcut> = emptyList(),
    val scan: ScanState = ScanState(),
    val isWifiConnected: Boolean = true
) {
    val activeDevice: DeviceState?
        get() = activeDeviceId?.let { id -> devices.firstOrNull { it.device.id == id } }
}

data class BroadcastResult(
    val succeeded: Set<DeviceId>,
    val failed: Map<DeviceId, DeckError>
)

sealed interface DeckEvent {
    data class DeviceConnected(
        val deviceId: DeviceId,
        val model: String?,
        val capabilities: DeviceCapabilities
    ) : DeckEvent

    data class DeviceDisconnected(
        val deviceId: DeviceId,
        val manual: Boolean,
        val error: DeckError? = null
    ) : DeckEvent

    data class AuthorizationRequired(
        val deviceId: DeviceId,
        val challenge: PairingChallenge = PairingChallenge.ConfirmOnDevice
    ) : DeckEvent

    data class PairingRejected(
        val deviceId: DeviceId,
        val reason: String
    ) : DeckEvent

    data class VolumeChanged(
        val deviceId: DeviceId,
        val volume: VolumeState
    ) : DeckEvent

    data class ErrorOccurred(
        val deviceId: DeviceId?,
        val error: DeckError
    ) : DeckEvent

    data class AppsLoaded(
        val deviceId: DeviceId,
        val apps: List<AppEntry>
    ) : DeckEvent

    data class CommandBatchCompleted(
        val key: RemoteKey,
        val result: BroadcastResult
    ) : DeckEvent

    data class SubnetScanCompleted(
        val subnetPrefix: String,
        val foundCount: Int
    ) : DeckEvent

    data class TextUnsupportedCharsSkipped(
        val deviceId: DeviceId,
        val skippedCount: Int
    ) : DeckEvent
}

data class DeckConfig(
    val maxWarmSessions: Int = 4,
    val heartbeatIntervalMs: Long = 25_000L,
    val autoReconnect: Boolean = true,
    val maxReconnectAttempts: Int = 4,
    val reconnectBaseDelayMs: Long = 1_000L,
    val repeatInitialDelayMs: Long = 350L,
    val repeatIntervalMs: Long = 90L,
    val connectTimeoutMs: Long = 4_000L,
    val handshakeTimeoutMs: Long = 8_000L,
    val authPromptTimeoutMs: Long = 90_000L,
    val shellTimeoutMs: Long = 5_000L,
    val subnetScanConcurrency: Int = 32,
    val subnetScanTimeoutMs: Int = 300,
    val keyLabel: String = "AdbDeck@android",
    val clientName: String = "AdbDeck"
) {
    init {
        require(maxWarmSessions >= 1) { "maxWarmSessions must be >= 1" }
        require(heartbeatIntervalMs >= 1_000L) { "heartbeatIntervalMs must be >= 1000" }
        require(maxReconnectAttempts >= 0) { "maxReconnectAttempts must be >= 0" }
        require(reconnectBaseDelayMs in 1L..60_000L) { "reconnectBaseDelayMs must be in 1..60000" }
        require(repeatInitialDelayMs in 1L..10_000L) { "repeatInitialDelayMs must be in 1..10000" }
        require(repeatIntervalMs in 1L..10_000L) { "repeatIntervalMs must be in 1..10000" }
        require(connectTimeoutMs in 1L..Int.MAX_VALUE.toLong()) { "connectTimeoutMs must fit in positive Int" }
        require(handshakeTimeoutMs in 1L..Int.MAX_VALUE.toLong()) { "handshakeTimeoutMs must fit in positive Int" }
        require(authPromptTimeoutMs in 1L..Int.MAX_VALUE.toLong()) { "authPromptTimeoutMs must fit in positive Int" }
        require(shellTimeoutMs in 1L..Int.MAX_VALUE.toLong()) { "shellTimeoutMs must fit in positive Int" }
        require(subnetScanConcurrency in 1..128) { "subnetScanConcurrency must be in 1..128" }
        require(subnetScanTimeoutMs in 1..60_000) { "subnetScanTimeoutMs must be in 1..60000" }
    }
}

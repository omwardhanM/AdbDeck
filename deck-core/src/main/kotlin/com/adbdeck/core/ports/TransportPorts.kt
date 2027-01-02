package com.adbdeck.core.ports

import com.adbdeck.core.model.AppEntry
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeviceCapabilities
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.KeyInput
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PairingSecret
import com.adbdeck.core.model.PowerState
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.VolumeState

data class StoredCertificatePair(
    val privatePkcs8: ByteArray,
    val certificateDer: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StoredCertificatePair) return false
        return privatePkcs8.contentEquals(other.privatePkcs8) &&
            certificateDer.contentEquals(other.certificateDer)
    }

    override fun hashCode(): Int =
        31 * privatePkcs8.contentHashCode() + certificateDer.contentHashCode()
}

interface CertificateStoreProvider {
    fun load(): StoredCertificatePair?
    fun save(pair: StoredCertificatePair)
}

class InMemoryCertificateStore : CertificateStoreProvider {
    @Volatile
    private var stored: StoredCertificatePair? = null
    override fun load(): StoredCertificatePair? = stored?.let {
        StoredCertificatePair(it.privatePkcs8.copyOf(), it.certificateDer.copyOf())
    }
    override fun save(pair: StoredCertificatePair) {
        stored = StoredCertificatePair(pair.privatePkcs8.copyOf(), pair.certificateDer.copyOf())
    }
}

data class ProbedMetadata(
    val model: String? = null,
    val manufacturer: String? = null,
    val brand: String? = null,
    val productName: String? = null,
    val deviceName: String? = null,
    val sdkInt: Int? = null,
    val pinnedCertSha256: String? = null,
    val capabilities: DeviceCapabilities = DeviceCapabilities()
)

interface TransportCallbacks {
    fun onStatusChanged(deviceId: DeviceId, status: ConnectionStatus)
    fun onProbed(deviceId: DeviceId, metadata: ProbedMetadata)
    fun onCertPinUpdated(
        deviceId: DeviceId,
        pinnedCertSha256: String?,
        pairingPort: Int?,
        isTrusted: Boolean
    ) {}
    fun onLatencyUpdated(deviceId: DeviceId, latencyMs: Long) {}
    fun onVolumeChanged(deviceId: DeviceId, volume: VolumeState)
    fun onPairingRejected(deviceId: DeviceId, reason: String)
    fun onDisconnected(deviceId: DeviceId, manual: Boolean, error: DeckError?)
    fun onTextCharsSkipped(deviceId: DeviceId, skippedCount: Int)
}

interface TransportSession {
    val deviceId: DeviceId
    val protocol: DeviceProtocol

    suspend fun connect(record: DeviceRecord)
    suspend fun submitPairingSecret(secret: PairingSecret): Result<Unit>
    suspend fun cancelPairing()
    suspend fun sendKey(input: KeyInput, mode: PressMode = PressMode.TAP): Result<Unit>
    suspend fun keyDown(input: KeyInput): Result<Unit>
    suspend fun keyUp(input: KeyInput): Result<Unit>
    suspend fun sendText(text: String, submit: Boolean = false): Result<Unit>
    suspend fun launchApp(target: LaunchTarget): Result<Unit>
    suspend fun listLaunchableApps(): Result<List<AppEntry>>
    suspend fun clearRecentApps(): Result<Int> =
        Result.failure(UnsupportedOperationException(DeckError.UnsupportedOperation("clearRecentApps", protocol).message))
    suspend fun queryPowerState(): Result<PowerState>
    suspend fun disconnect()
    suspend fun close()
}

interface TransportProvider {
    val protocol: DeviceProtocol
    fun createSession(deviceId: DeviceId, callbacks: TransportCallbacks): TransportSession
}

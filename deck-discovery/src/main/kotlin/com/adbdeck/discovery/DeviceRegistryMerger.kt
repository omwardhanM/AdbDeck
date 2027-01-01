package com.adbdeck.discovery

import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.DeviceState
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.DiscoverySource
import com.adbdeck.core.model.PowerState
import com.adbdeck.core.model.VolumeState

data class MergeResult(
    val devices: List<DeviceState>,
    val nearby: List<DiscoveredEndpoint>,
    val updatedSavedDevices: List<DeviceRecord>
)

object DeviceRegistryMerger {

    fun merge(
        savedDevices: List<DeviceRecord>,
        discoveredEndpoints: List<DiscoveredEndpoint>,
        statuses: Map<DeviceId, ConnectionStatus>,
        powerStates: Map<DeviceId, PowerState>,
        volumeStates: Map<DeviceId, VolumeState> = emptyMap(),
        activeDeviceId: DeviceId?,
        excludeHost: String? = null
    ): MergeResult {
        val pairedTlsHosts = discoveredEndpoints
            .filter { it.source == DiscoverySource.MDNS_ADB_TLS_PAIRING }
            .associateBy { it.host }

        val normalizedInput = discoveredEndpoints
            .filterNot { it.source == DiscoverySource.MDNS_ADB_TLS_PAIRING }
            .map { ep ->
                when (ep.source) {
                    DiscoverySource.MDNS_ATV_REMOTE2 -> ep.copy(
                        port = ep.port.takeIf { it != DeviceEndpoint.DEFAULT_ATV_PAIRING_PORT }
                            ?: DeviceEndpoint.DEFAULT_ATV_REMOTE_PORT,
                        pairingPort = ep.pairingPort ?: DeviceEndpoint.DEFAULT_ATV_PAIRING_PORT
                    )
                    DiscoverySource.MDNS_ADB_TLS -> ep.copy(
                        pairingPort = ep.pairingPort ?: pairedTlsHosts[ep.host]?.port
                    )
                    else -> ep
                }
            }

        val dedupedLive = deduplicateLive(normalizedInput)
        val liveByKey = dedupedLive.associateBy { liveKey(it) }
        val liveByProtoPortName = dedupedLive
            .filter { it.serviceName.isNotBlank() }
            .groupBy { Triple(it.protocol, it.port, it.serviceName) }
        val tlsByName = dedupedLive
            .filter { it.protocol == DeviceProtocol.ADB_TLS && it.serviceName.isNotBlank() }
            .groupBy { it.serviceName }
        val matchedLiveKeys = hashSetOf<String>()
        val updatedSaved = mutableListOf<DeviceRecord>()

        val mergedSaved = savedDevices.map { saved ->
            val status = statuses[saved.id] ?: ConnectionStatus.Disconnected
            val isConnected = status is ConnectionStatus.Connected
            val match = findMatchingEndpoint(saved, isConnected, liveByKey, liveByProtoPortName, tlsByName)
            if (match != null) {
                matchedLiveKeys.add(liveKey(match))
            }

            // Never rewrite the host/port of a live connected device from mDNS drift.
            val resolvedHost = if (!isConnected && match != null) match.host else saved.endpoint.host
            val resolvedPort = if (!isConnected && match != null && saved.endpoint.protocol == DeviceProtocol.ADB_TLS) {
                match.port
            } else {
                saved.endpoint.port
            }
            val resolvedPairingPort = if (!isConnected) match?.pairingPort ?: saved.endpoint.pairingPort else saved.endpoint.pairingPort
            val resolvedFriendly = if (!isConnected && match != null) {
                chooseBetterName(saved.friendlyName, match.serviceName, match.host)
            } else {
                saved.friendlyName
            }
            val resolvedNsdName = saved.nsdServiceName ?: match?.serviceName?.takeIf {
                match.source != DiscoverySource.SUBNET_PROBE && it.isNotBlank() && it != match.host
            }

            val updatedRecord = saved.copy(
                endpoint = saved.endpoint.copy(
                    host = resolvedHost,
                    port = resolvedPort,
                    pairingPort = resolvedPairingPort
                ),
                friendlyName = resolvedFriendly,
                nsdServiceName = resolvedNsdName
            )
            if (resolvedHost != saved.endpoint.host ||
                resolvedPort != saved.endpoint.port ||
                resolvedPairingPort != saved.endpoint.pairingPort ||
                resolvedFriendly != saved.friendlyName ||
                resolvedNsdName != saved.nsdServiceName
            ) {
                updatedSaved.add(updatedRecord)
            }

            val isOnline = isConnected || (match?.isReachable == true)

            DeviceState(
                device = updatedRecord,
                status = status,
                isOnline = isOnline,
                powerState = powerStates[saved.id] ?: PowerState.UNKNOWN,
                volume = volumeStates[saved.id],
                isActive = activeDeviceId == saved.id
            )
        }.sortedWith(
            compareByDescending<DeviceState> { it.isActive }
                .thenByDescending { it.status is ConnectionStatus.Connected }
                .thenByDescending {
                    it.status is ConnectionStatus.Connecting ||
                        it.status is ConnectionStatus.AwaitingAuthorization ||
                        it.status is ConnectionStatus.Reconnecting
                }
                .thenByDescending { it.isOnline }
                .thenByDescending { it.device.lastConnectedAtMs }
                .thenBy { it.device.displayName.lowercase() }
        )

        val atvNamesByHost = linkedMapOf<String, String>()
        dedupedLive
            .filter { it.source == DiscoverySource.MDNS_ATV_REMOTE2 && !isGenericDeviceName(it.serviceName, it.host) }
            .forEach { atvNamesByHost.putIfAbsent(it.host, it.serviceName.trim()) }
        mergedSaved
            .map { it.device }
            .filter { it.endpoint.protocol == DeviceProtocol.ATV_V2 && !isGenericDeviceName(it.displayName, it.endpoint.host) }
            .forEach { atvNamesByHost.putIfAbsent(it.endpoint.host, it.displayName.trim()) }

        val nearby = dedupedLive
            .filter { liveKey(it) !in matchedLiveKeys && (excludeHost == null || it.host != excludeHost) }
            .map { ep ->
                if (isGenericDeviceName(ep.serviceName, ep.host)) {
                    val friendly = atvNamesByHost[ep.host]
                        ?: if (ep.protocol == DeviceProtocol.ADB_TCP || ep.protocol == DeviceProtocol.ADB_TLS) {
                            DiscoveredEndpoint.ADB_DEVICE_FALLBACK_NAME
                        } else {
                            null
                        }
                    if (friendly != null) ep.copy(displayNameOverride = friendly) else ep
                } else {
                    ep
                }
            }
            .sortedWith(
                compareBy<DiscoveredEndpoint> { protocolPriority(it.protocol) }
                    .thenBy { sourcePriority(it.source) }
                    .thenBy { it.displayName.lowercase() }
            )

        return MergeResult(
            devices = mergedSaved,
            nearby = nearby,
            updatedSavedDevices = updatedSaved
        )
    }

    private fun deduplicateLive(endpoints: List<DiscoveredEndpoint>): List<DiscoveredEndpoint> {
        val byKey = linkedMapOf<String, DiscoveredEndpoint>()
        for (ep in endpoints) {
            if (ep.host.isBlank()) continue
            val key = liveKey(ep)
            val existing = byKey[key]
            if (existing == null) {
                byKey[key] = ep
            } else {
                val winner = if (sourcePriority(ep.source) < sourcePriority(existing.source)) ep else existing
                val other = if (winner === ep) existing else ep
                byKey[key] = winner.copy(
                    serviceName = chooseBetterName(winner.serviceName, other.serviceName, winner.host),
                    requiresTls = winner.requiresTls || other.requiresTls,
                    pairingPort = winner.pairingPort ?: other.pairingPort,
                    isReachable = winner.isReachable || other.isReachable,
                    discoveredAtMs = maxOf(winner.discoveredAtMs, other.discoveredAtMs),
                    displayNameOverride = winner.displayNameOverride ?: other.displayNameOverride
                )
            }
        }
        return byKey.values.toList()
    }

    private fun findMatchingEndpoint(
        saved: DeviceRecord,
        isConnected: Boolean,
        liveByKey: Map<String, DiscoveredEndpoint>,
        liveByProtoPortName: Map<Triple<DeviceProtocol, Int, String>, List<DiscoveredEndpoint>>,
        tlsByName: Map<String, List<DiscoveredEndpoint>>
    ): DiscoveredEndpoint? {
        liveByKey[saved.endpoint.key]?.let { return it }
        if (isConnected) return null

        val nsdName = saved.nsdServiceName
        if (!nsdName.isNullOrBlank()) {
            // Only match by NSD name if unique among live endpoints to avoid colliding identical-model STBs.
            val nameMatches = liveByProtoPortName[Triple(saved.endpoint.protocol, saved.endpoint.port, nsdName)]
            if (nameMatches != null && nameMatches.size == 1) return nameMatches[0]

            // Android 11+ Wireless Debugging rotates its connect port on toggle/reboot.
            if (saved.endpoint.protocol == DeviceProtocol.ADB_TLS) {
                val tlsMatches = tlsByName[nsdName]
                if (tlsMatches != null && tlsMatches.size == 1) return tlsMatches[0]
            }
        }
        return null
    }

    private fun isGenericDeviceName(name: String, host: String): Boolean {
        val trimmed = name.trim()
        return trimmed.isEmpty() ||
            trimmed == host ||
            trimmed.startsWith("adb-", ignoreCase = true) ||
            trimmed.equals(DiscoveredEndpoint.ADB_DEVICE_FALLBACK_NAME, ignoreCase = true)
    }

    private fun chooseBetterName(primary: String, fallback: String, host: String): String {
        val p = primary.trim()
        val f = fallback.trim()
        if (isGenericDeviceName(p, host) && !isGenericDeviceName(f, host)) {
            return f
        }
        if (p.isEmpty() || p == host) {
            if (f.isNotEmpty() && f != host) return f
        }
        return p.ifEmpty { f.ifEmpty { host } }
    }

    private fun liveKey(endpoint: DiscoveredEndpoint): String =
        "${endpoint.protocol.key}:${endpoint.host}:${endpoint.port}"

    private fun protocolPriority(protocol: DeviceProtocol): Int = when (protocol) {
        DeviceProtocol.ADB_TCP -> 0
        DeviceProtocol.ATV_V2 -> 1
        DeviceProtocol.ADB_TLS -> 2
    }

    private fun sourcePriority(source: DiscoverySource): Int = when (source) {
        DiscoverySource.MDNS_ADB -> 0
        DiscoverySource.MDNS_ATV_REMOTE2 -> 1
        DiscoverySource.MDNS_ADB_TLS -> 2
        DiscoverySource.MDNS_ADB_TLS_PAIRING -> 3
        DiscoverySource.SUBNET_PROBE -> 4
    }
}

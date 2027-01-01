package com.adbdeck.discovery

import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeviceCategory
import com.adbdeck.core.model.DeviceEndpoint
import com.adbdeck.core.model.DeviceId
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.DeviceRecord
import com.adbdeck.core.model.DiscoveredEndpoint
import com.adbdeck.core.model.DiscoverySource
import com.adbdeck.core.model.PowerState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryTest {

    @Test
    fun subnetScanner_reportsProgressExcludesSelfAndFindsOpenHosts() = runBlocking {
        val scanner = SubnetScanner(
            concurrency = 8,
            timeoutMs = 50,
            probe = PortProbe { host, port, _ -> port == 5555 && (host == "192.168.29.201" || host == "192.168.29.200") }
        )
        var lastScanned = 0
        var lastTotal = 0
        val found = scanner.scan(
            subnetPrefix = "192.168.29",
            excludeHost = "192.168.29.200",
            hosts = 195..214,
            onProgress = { s, t ->
                lastScanned = s
                lastTotal = t
            }
        )
        assertEquals(19, lastTotal)
        assertEquals(19, lastScanned)
        assertEquals(listOf("192.168.29.201"), found.map { it.host })
        assertEquals(DiscoverySource.SUBNET_PROBE, found[0].source)
    }

    @Test
    fun merger_preservesAtvV2PortsAndPairsTlsEndpoints() {
        val savedStb = DeviceRecord(
            id = DeviceId("adb_tcp:192.168.29.201:5555"),
            endpoint = DeviceEndpoint("192.168.29.201", 5555, DeviceProtocol.ADB_TCP),
            friendlyName = "JHSD200",
            customName = "Jio STB",
            category = DeviceCategory.STB,
            nsdServiceName = "JioSTB-Box",
            lastConnectedAtMs = 500L
        )
        val live = listOf(
            // Saved STB moved to .205 via DHCP
            DiscoveredEndpoint(
                id = "mdns_adb:JioSTB-Box:5555",
                host = "192.168.29.205",
                port = 5555,
                serviceName = "JioSTB-Box",
                source = DiscoverySource.MDNS_ADB
            ),
            // Duplicate subnet probe at .205:5555
            DiscoveredEndpoint(
                id = "probe:192.168.29.205:5555",
                host = "192.168.29.205",
                port = 5555,
                serviceName = "192.168.29.205",
                source = DiscoverySource.SUBNET_PROBE
            ),
            // First-class Android TV Remote v2 endpoint keeps port 6466 + pairingPort 6467
            DiscoveredEndpoint(
                id = "mdns_atv_remote2:Sony TV:6466",
                host = "192.168.29.50",
                port = 6466,
                serviceName = "Sony TV",
                source = DiscoverySource.MDNS_ATV_REMOTE2
            ),
            // Wireless Debugging connect + pairing pair on same host
            DiscoveredEndpoint(
                id = "mdns_adb_tls:PixelTV:41235",
                host = "192.168.29.77",
                port = 41235,
                serviceName = "PixelTV",
                source = DiscoverySource.MDNS_ADB_TLS,
                requiresTls = true
            ),
            DiscoveredEndpoint(
                id = "mdns_adb_tls_pairing:PixelTV:37891",
                host = "192.168.29.77",
                port = 37891,
                serviceName = "PixelTV",
                source = DiscoverySource.MDNS_ADB_TLS_PAIRING,
                requiresTls = true
            )
        )

        val result = DeviceRegistryMerger.merge(
            savedDevices = listOf(savedStb),
            discoveredEndpoints = live,
            statuses = mapOf(savedStb.id to ConnectionStatus.Disconnected),
            powerStates = mapOf(savedStb.id to PowerState.AWAKE),
            activeDeviceId = savedStb.id
        )

        assertEquals(1, result.devices.size)
        assertEquals("192.168.29.205", result.devices[0].device.endpoint.host)
        assertEquals(5555, result.devices[0].device.endpoint.port)
        assertTrue(result.devices[0].isOnline)
        assertEquals(1, result.updatedSavedDevices.size)

        assertEquals(2, result.nearby.size)
        val sony = result.nearby.first { it.serviceName == "Sony TV" }
        assertEquals(DeviceProtocol.ATV_V2, sony.protocol)
        assertEquals(6466, sony.port)
        assertEquals(6467, sony.pairingPort)
        assertFalse(sony.requiresTls)

        val tlsDev = result.nearby.first { it.serviceName == "PixelTV" }
        assertEquals(DeviceProtocol.ADB_TLS, tlsDev.protocol)
        assertTrue(tlsDev.requiresTls)
        assertEquals(41235, tlsDev.port)
        assertEquals(37891, tlsDev.pairingPort)
    }

    @Test
    fun merger_doesNotRewriteConnectedDeviceHostOnMdnsDrift() {
        val saved = DeviceRecord(
            id = DeviceId("adb_tcp:192.168.29.201:5555"),
            endpoint = DeviceEndpoint("192.168.29.201", 5555, DeviceProtocol.ADB_TCP),
            friendlyName = "JHSD200",
            nsdServiceName = "JioSTB-Box"
        )
        val drifted = DiscoveredEndpoint(
            id = "mdns_adb:JioSTB-Box:5555",
            host = "192.168.29.205",
            port = 5555,
            serviceName = "JioSTB-Box",
            source = DiscoverySource.MDNS_ADB
        )

        val result = DeviceRegistryMerger.merge(
            savedDevices = listOf(saved),
            discoveredEndpoints = listOf(drifted),
            statuses = mapOf(saved.id to ConnectionStatus.Connected(1L, "JHSD200", 4L)),
            powerStates = emptyMap(),
            activeDeviceId = saved.id
        )

        assertEquals("192.168.29.201", result.devices.single().device.endpoint.host)
        assertTrue(result.devices.single().isOnline)
        assertTrue(result.updatedSavedDevices.isEmpty())
    }

    @Test
    fun merger_rejectsAmbiguousNsdServiceNameCollisions() {
        val saved = DeviceRecord(
            id = DeviceId("adb_tcp:192.168.29.10:5555"),
            endpoint = DeviceEndpoint("192.168.29.10", 5555, DeviceProtocol.ADB_TCP),
            friendlyName = "Living Jio",
            nsdServiceName = "JHSD200"
        )
        val live1 = DiscoveredEndpoint(
            id = "mdns_adb:JHSD200:11",
            host = "192.168.29.11",
            port = 5555,
            serviceName = "JHSD200",
            source = DiscoverySource.MDNS_ADB
        )
        val live2 = DiscoveredEndpoint(
            id = "mdns_adb:JHSD200:12",
            host = "192.168.29.12",
            port = 5555,
            serviceName = "JHSD200",
            source = DiscoverySource.MDNS_ADB
        )

        val result = DeviceRegistryMerger.merge(
            savedDevices = listOf(saved),
            discoveredEndpoints = listOf(live1, live2),
            statuses = mapOf(saved.id to ConnectionStatus.Disconnected),
            powerStates = emptyMap(),
            activeDeviceId = null
        )

        assertEquals("192.168.29.10", result.devices.single().device.endpoint.host)
        assertFalse(result.devices.single().isOnline)
        assertTrue(result.updatedSavedDevices.isEmpty())
        assertEquals(2, result.nearby.size)
    }

    @Test
    fun merger_excludesOwnHostFromNearbyEndpoints() {
        val ownPhone = DiscoveredEndpoint(
            id = "mdns_adb_tls:adb-phone:44949",
            host = "192.168.29.203",
            port = 44949,
            serviceName = "adb-phone",
            source = DiscoverySource.MDNS_ADB_TLS,
            requiresTls = true
        )
        val tv = DiscoveredEndpoint(
            id = "mdns_atv_remote2:LivingTV:6466",
            host = "192.168.29.202",
            port = 6466,
            serviceName = "LivingTV",
            source = DiscoverySource.MDNS_ATV_REMOTE2
        )

        val result = DeviceRegistryMerger.merge(
            savedDevices = emptyList(),
            discoveredEndpoints = listOf(ownPhone, tv),
            statuses = emptyMap(),
            powerStates = emptyMap(),
            activeDeviceId = null,
            excludeHost = "192.168.29.203"
        )

        assertEquals(listOf("192.168.29.202"), result.nearby.map { it.host })
    }

    @Test
    fun merger_usesAtvNameForSameHostOrFallsBackToAdbDevice() {
        val tvAdb = DiscoveredEndpoint(
            id = "mdns_adb:adb-TVSERIAL01:5555",
            host = "192.168.29.202",
            port = 5555,
            serviceName = "adb-TVSERIAL01",
            source = DiscoverySource.MDNS_ADB
        )
        val tvAtv = DiscoveredEndpoint(
            id = "mdns_atv_remote2:Living Room TV:6466",
            host = "192.168.29.202",
            port = 6466,
            serviceName = "Living Room TV",
            source = DiscoverySource.MDNS_ATV_REMOTE2
        )
        val stbAdb = DiscoveredEndpoint(
            id = "mdns_adb:adb-STBSERIAL1:5555",
            host = "192.168.29.201",
            port = 5555,
            serviceName = "adb-STBSERIAL1",
            source = DiscoverySource.MDNS_ADB
        )
        val tlsOnly = DiscoveredEndpoint(
            id = "mdns_adb_tls:adb-RP12345:41235",
            host = "192.168.29.209",
            port = 41235,
            serviceName = "adb-RP12345",
            source = DiscoverySource.MDNS_ADB_TLS,
            requiresTls = true
        )

        val result = DeviceRegistryMerger.merge(
            savedDevices = emptyList(),
            discoveredEndpoints = listOf(tvAdb, tvAtv, stbAdb, tlsOnly),
            statuses = emptyMap(),
            powerStates = emptyMap(),
            activeDeviceId = null
        )

        val tvAdbOut = result.nearby.first { it.host == "192.168.29.202" && it.protocol == DeviceProtocol.ADB_TCP }
        assertEquals("Living Room TV", tvAdbOut.displayName)
        assertEquals("adb-TVSERIAL01", tvAdbOut.serviceName)

        val stbOut = result.nearby.first { it.host == "192.168.29.201" }
        assertEquals("ADB Device", stbOut.displayName)
        assertEquals("adb-STBSERIAL1", stbOut.serviceName)

        val tlsOut = result.nearby.first { it.host == "192.168.29.209" }
        assertEquals("ADB Device", tlsOut.displayName)
    }

    @Test
    fun subnetScanner_rejectsInvalidConfigurationAndPrefix() {
        var threw = false
        try {
            SubnetScanner(concurrency = 0)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            SubnetScanner(timeoutMs = 0)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)

        threw = false
        try {
            runBlocking {
                SubnetScanner().scan("not-a-subnet")
            }
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun discoveryCoordinator_scanTokenAndStopClearStaleProbedEndpoints() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val firstScanStarted = CompletableDeferred<Unit>()
        val scanCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val scanner = SubnetScanner(
            concurrency = 1,
            timeoutMs = 50,
            probe = PortProbe { host, port, _ ->
                if (scanCalls.getAndIncrement() == 0) {
                    firstScanStarted.complete(Unit)
                    runBlocking { gate.await() }
                }
                port == 5555 && host == "192.168.29.10"
            }
        )
        val dummyProvider = object : com.adbdeck.core.ports.DiscoveryProvider {
            override val endpoints: StateFlow<List<DiscoveredEndpoint>> = MutableStateFlow(emptyList())
            override fun start() = Unit
            override fun stop() = Unit
            override fun restart() = Unit
        }
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default + kotlinx.coroutines.SupervisorJob())
        val coordinator = DiscoveryCoordinator(listOf(dummyProvider), scanner, scope)
        try {
            var completedCount = -1
            coordinator.start()
            coordinator.startSubnetScan("192.168.29", onCompleted = { _, count -> completedCount = count })
            withTimeout(2_000L) { firstScanStarted.await() }
            // Stop invalidates the in-flight scanToken and clears probedEndpoints.
            coordinator.stop()
            gate.complete(Unit)
            delay(60L)
            assertFalse(coordinator.scanState.value.isScanning)
            assertTrue(coordinator.endpoints.value.isEmpty())
            assertEquals(-1, completedCount)

            // Fresh scan completes cleanly and reports found count.
            val done = CompletableDeferred<Int>()
            coordinator.startSubnetScan("192.168.29", onCompleted = { _, count -> done.complete(count) })
            val count = withTimeout(3_000L) { done.await() }
            assertEquals(1, count)
            assertEquals(1, coordinator.endpoints.value.size)
            coordinator.cancelScan()
            assertFalse(coordinator.scanState.value.isScanning)
        } finally {
            coordinator.stop()
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
        }
    }
}

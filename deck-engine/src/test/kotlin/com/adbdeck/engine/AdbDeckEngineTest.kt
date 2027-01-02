package com.adbdeck.engine

import com.adbdeck.adb.AdbCrypto
import com.adbdeck.adb.AdbProtocol
import com.adbdeck.adb.ShellV2Codec
import com.adbdeck.core.model.ConnectionStatus
import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckEvent
import com.adbdeck.core.model.DeviceCategory
import com.adbdeck.core.model.DeviceProfile
import com.adbdeck.core.model.DeviceProtocol
import com.adbdeck.core.model.PairingChallenge
import com.adbdeck.core.model.PowerState
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.ports.InMemoryKeyStore
import com.adbdeck.core.ports.InMemoryTextStorage
import com.adbdeck.core.ports.TransportCallbacks
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private class MiniFakeStb(
    private val model: String,
    private val manufacturer: String,
    private val sdk: Int,
    private val requireAuthPublicKey: Boolean = false
) : Closeable {
    private val server = ServerSocket(0, 8, InetAddress.getLoopbackAddress())
    private val remoteIdGen = AtomicInteger(1)
    @Volatile
    private var running = true
    val port: Int get() = server.localPort
    val keyLines = CopyOnWriteArrayList<String>()
    val execCommands = CopyOnWriteArrayList<String>()
    val acceptedConnections = AtomicInteger(0)
    val seenPublicKeys = CopyOnWriteArrayList<String>()

    init {
        Thread({
            while (running) {
                val sock = try { server.accept() } catch (_: Exception) { break }
                acceptedConnections.incrementAndGet()
                Thread {
                    try {
                        val input = sock.getInputStream()
                        val output = sock.getOutputStream()
                        val lock = Any()
                        fun send(cmd: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)) {
                            val bytes = AdbProtocol.encodePacket(cmd, arg0, arg1, payload)
                            synchronized(lock) { output.write(bytes); output.flush() }
                        }
                        while (running && !sock.isClosed) {
                            val pkt = AdbProtocol.readPacket(input)
                            when (pkt.command) {
                                AdbProtocol.A_CNXN -> {
                                    if (requireAuthPublicKey) {
                                        send(AdbProtocol.A_AUTH, AdbProtocol.ADB_AUTH_TOKEN, 0, ByteArray(20) { 0x11 })
                                    } else {
                                        val banner = "device::ro.product.model=$model;features=shell_v2,cmd\u0000"
                                        send(AdbProtocol.A_CNXN, AdbProtocol.CONNECT_VERSION, AdbProtocol.CONNECT_MAXDATA, banner.toByteArray())
                                    }
                                }
                                AdbProtocol.A_AUTH -> {
                                    if (pkt.arg0 == AdbProtocol.ADB_AUTH_SIGNATURE) {
                                        send(AdbProtocol.A_AUTH, AdbProtocol.ADB_AUTH_TOKEN, 0, ByteArray(20) { 0x22 })
                                    } else if (pkt.arg0 == AdbProtocol.ADB_AUTH_RSAPUBLICKEY) {
                                        seenPublicKeys.add(pkt.payload.toString(Charsets.UTF_8).trimEnd('\u0000'))
                                        val banner = "device::ro.product.model=$model;features=shell_v2,cmd\u0000"
                                        send(AdbProtocol.A_CNXN, AdbProtocol.CONNECT_VERSION, AdbProtocol.CONNECT_MAXDATA, banner.toByteArray())
                                    }
                                }
                                AdbProtocol.A_OPEN -> {
                                    val sid = remoteIdGen.getAndIncrement()
                                    val cid = pkt.arg0
                                    val dest = pkt.payload.toString(Charsets.UTF_8).trimEnd('\u0000')
                                    send(AdbProtocol.A_OKAY, sid, cid)
                                    if (dest.startsWith("shell,v2,raw:") && dest.length > "shell,v2,raw:".length) {
                                        val cmd = dest.removePrefix("shell,v2,raw:")
                                        execCommands.add(cmd)
                                        val out = when {
                                            "ro.product.model" in cmd ->
                                                "MODEL=$model\nMFG=$manufacturer\nBRAND=$manufacturer\nSDK=$sdk\nCMD_INPUT=1\nCMD_PKG=1\n"
                                            "query-activities" in cmd -> "com.jio.media.jiotvplus/.MainActivity\n"
                                            "resolve-activity" in cmd -> "com.custom.launcher/.HomeActivity\n"
                                            "dumpsys activity recents" in cmd ->
                                                "  * Recent #0: Task{1 #1}\n    affinity=1001:com.custom.launcher\n    realActivity=com.netflix.ninja/.MainActivity\n  * Recent #1: Task{2 #2}\n    realActivity=com.android.systemui/.Recents\n"
                                            "mWakefulness" in cmd -> "  mWakefulness=Awake\n"
                                            else -> ""
                                        }
                                        send(AdbProtocol.A_WRTE, sid, cid, ShellV2Codec.encodeFrame(ShellV2Codec.ID_STDOUT, out.toByteArray()))
                                        send(AdbProtocol.A_WRTE, sid, cid, ShellV2Codec.encodeFrame(ShellV2Codec.ID_EXIT, byteArrayOf(0)))
                                        send(AdbProtocol.A_CLSE, sid, cid)
                                    }
                                }
                                AdbProtocol.A_WRTE -> {
                                    keyLines.add(pkt.payload.toString(Charsets.UTF_8).trimEnd('\n'))
                                    send(AdbProtocol.A_OKAY, pkt.arg1, pkt.arg0)
                                }
                            }
                        }
                    } catch (_: Exception) {
                    }
                }.apply { isDaemon = true; start() }
            }
        }, "MiniFakeStb-Accept").apply { isDaemon = true; start() }
    }

    override fun close() {
        running = false
        try { server.close() } catch (_: Exception) {}
    }
}

class AdbDeckEngineTest {

    @Test
    fun multiDeviceInstantSwitchBroadcastAndJioClassification() = runBlocking {
        MiniFakeStb(model = "JHSD200", manufacturer = "Reliance", sdk = 28).use { jio ->
            MiniFakeStb(model = "BRAVIA 4K", manufacturer = "Sony", sdk = 33).use { tv ->
                val engine = AdbDeckEngine(
                    keyStore = InMemoryKeyStore(),
                    registryStorage = InMemoryTextStorage(),
                    config = DeckConfig(maxWarmSessions = 4, autoReconnect = false)
                )
                engine.start()
                try {
                    val d1 = engine.addManualDevice("127.0.0.1:${jio.port}", "Living Jio").getOrThrow()
                    val d2 = engine.addManualDevice("127.0.0.1:${tv.port}", "Bedroom TV").getOrThrow()

                    withTimeout(4_000L) {
                        while (engine.state.value.devices.count {
                                it.status is ConnectionStatus.Connected && it.device.sdkInt != null
                            } < 2
                        ) {
                            delay(25L)
                        }
                    }

                    val jioState = engine.state.value.devices.first { it.device.id == d1.id }
                    assertEquals(DeviceProfile.JIO_STB, jioState.device.profile)
                    assertEquals(DeviceCategory.STB, jioState.device.category)
                    assertEquals(false, jioState.device.capabilities.cmdInput)

                    val tvState = engine.state.value.devices.first { it.device.id == d2.id }
                    assertEquals(true, tvState.device.capabilities.cmdInput)

                    // Instant switch without reconnecting (covers both autoConnect=false and warm autoConnect=true)
                    val jioAcceptsBeforeSwitch = jio.acceptedConnections.get()
                    val tvAcceptsBeforeSwitch = tv.acceptedConnections.get()
                    engine.selectDevice(d1.id, autoConnect = false).getOrThrow()
                    assertEquals(d1.id, engine.state.value.activeDeviceId)
                    assertEquals(jioAcceptsBeforeSwitch, jio.acceptedConnections.get())

                    engine.selectDevice(d2.id, autoConnect = true).getOrThrow()
                    assertEquals(d2.id, engine.state.value.activeDeviceId)
                    assertEquals(tvAcceptsBeforeSwitch, tv.acceptedConnections.get())

                    engine.selectDevice(d1.id, autoConnect = true).getOrThrow()
                    assertEquals(d1.id, engine.state.value.activeDeviceId)
                    assertEquals(jioAcceptsBeforeSwitch, jio.acceptedConnections.get())

                    val apps = engine.listInstalledApps(d1.id).getOrThrow()
                    assertEquals("com.jio.media.jiotvplus", apps.single().packageName)
                    assertEquals(PowerState.AWAKE, engine.refreshPowerState(d1.id).getOrThrow())
                    assertEquals(1, engine.clearRecentApps(d1.id).getOrThrow())
                    assertTrue(jio.execCommands.any { "am force-stop 'com.netflix.ninja'" in it && "am kill-all" in it })
                    assertTrue(jio.execCommands.none { "am force-stop 'com.custom.launcher'" in it })

                    val broadcast = engine.broadcastKey(setOf(d1.id, d2.id), RemoteKey.VOLUME_MUTE)
                    assertEquals(setOf(d1.id, d2.id), broadcast.succeeded)
                    withTimeout(2_000L) {
                        while (jio.keyLines.isEmpty() || tv.keyLines.isEmpty()) delay(20L)
                    }
                    assertEquals("input keyevent 164", jio.keyLines.first())
                    assertEquals("cmd input keyevent 164", tv.keyLines.first())

                    // Unregistered protocol reports cleanly without crashing
                    assertTrue(engine.addManualDevice("127.0.0.1:6466", "Unreg TV", protocol = DeviceProtocol.ATV_V2).isFailure)

                    engine.removeDevice(d1.id)
                    assertEquals(d2.id, engine.state.value.activeDeviceId)
                } finally {
                    engine.shutdown()
                }
            }
        }
    }

    @Test
    fun pairingChallengeType_emittedForCustomProtocol() = runBlocking {
        val dummyProvider = object : com.adbdeck.core.ports.TransportProvider {
            override val protocol = DeviceProtocol.ATV_V2
            override fun createSession(
                deviceId: com.adbdeck.core.model.DeviceId,
                callbacks: com.adbdeck.core.ports.TransportCallbacks
            ) = object : com.adbdeck.core.ports.TransportSession {
                override val deviceId = deviceId
                override val protocol = DeviceProtocol.ATV_V2
                override suspend fun connect(record: com.adbdeck.core.model.DeviceRecord) {
                    callbacks.onStatusChanged(deviceId, ConnectionStatus.AwaitingAuthorization(PairingChallenge.EnterHexCode(6)))
                }
                override suspend fun submitPairingSecret(secret: com.adbdeck.core.model.PairingSecret): Result<Unit> {
                    callbacks.onVolumeChanged(deviceId, com.adbdeck.core.model.VolumeState(42, 100, false))
                    callbacks.onStatusChanged(deviceId, ConnectionStatus.Connected(1L, "FakeGTV", 3L))
                    return Result.success(Unit)
                }
                override suspend fun cancelPairing() = Unit
                override suspend fun sendKey(input: com.adbdeck.core.model.KeyInput, mode: com.adbdeck.core.model.PressMode) = Result.success(Unit)
                override suspend fun keyDown(input: com.adbdeck.core.model.KeyInput) = Result.success(Unit)
                override suspend fun keyUp(input: com.adbdeck.core.model.KeyInput) = Result.success(Unit)
                override suspend fun sendText(text: String, submit: Boolean) = Result.success(Unit)
                override suspend fun launchApp(target: com.adbdeck.core.model.LaunchTarget) = Result.success(Unit)
                override suspend fun listLaunchableApps() = Result.success(emptyList<com.adbdeck.core.model.AppEntry>())
                override suspend fun queryPowerState() = Result.success(PowerState.UNKNOWN)
                override suspend fun disconnect() = Unit
                override suspend fun close() = Unit
            }
        }
        val engine = AdbDeckEngine(
            keyStore = InMemoryKeyStore(),
            registryStorage = InMemoryTextStorage(),
            extraTransportProviders = listOf(dummyProvider)
        )
        engine.start()
        try {
            assertEquals(setOf(DeviceProtocol.ADB_TCP, DeviceProtocol.ATV_V2), engine.supportedProtocols())
            val dev = engine.addManualDevice("192.168.29.50:6466", "Google TV").getOrThrow()
            val status = engine.state.value.devices.first { it.device.id == dev.id }.status
            assertTrue(status is ConnectionStatus.AwaitingAuthorization)
            assertTrue((status as ConnectionStatus.AwaitingAuthorization).challenge is PairingChallenge.EnterHexCode)

            engine.submitPairingSecret(dev.id, com.adbdeck.core.model.PairingSecret("A1B2C3")).getOrThrow()
            val after = engine.state.value.devices.first { it.device.id == dev.id }
            assertTrue(after.status is ConnectionStatus.Connected)
            assertEquals(42, after.volume?.level)
            assertTrue(engine.clearRecentApps(dev.id).exceptionOrNull() is UnsupportedOperationException)
        } finally {
            engine.shutdown()
        }
    }

    @Test
    fun lruEvictionPreservesActiveAndManualDisconnectSuppressesReconnect() = runBlocking {
        MiniFakeStb(model = "STB1", manufacturer = "Jio", sdk = 30).use { s1 ->
            MiniFakeStb(model = "STB2", manufacturer = "Sony", sdk = 33).use { s2 ->
                MiniFakeStb(model = "STB3", manufacturer = "TCL", sdk = 33).use { s3 ->
                    val engine = AdbDeckEngine(
                        keyStore = InMemoryKeyStore(),
                        registryStorage = InMemoryTextStorage(),
                        config = DeckConfig(
                            maxWarmSessions = 2,
                            autoReconnect = true,
                            reconnectBaseDelayMs = 150L,
                            maxReconnectAttempts = 2
                        )
                    )
                    engine.start()
                    try {
                        val d1 = engine.addManualDevice("127.0.0.1:${s1.port}", "D1").getOrThrow()
                        val d2 = engine.addManualDevice("127.0.0.1:${s2.port}", "D2").getOrThrow()
                        withTimeout(4_000L) {
                            while (engine.state.value.devices.count { it.status is ConnectionStatus.Connected } < 2) {
                                delay(20L)
                            }
                        }

                        // Keep d1 active so adding d3 (with maxWarmSessions=2) evicts d2, not d1.
                        engine.selectDevice(d1.id, autoConnect = false).getOrThrow()
                        val d3 = engine.addManualDevice("127.0.0.1:${s3.port}", "D3").getOrThrow()
                        withTimeout(4_000L) {
                            while (engine.state.value.devices.firstOrNull { it.device.id == d3.id }?.status !is ConnectionStatus.Connected) {
                                delay(20L)
                            }
                        }

                        val byId = engine.state.value.devices.associateBy { it.device.id }
                        assertTrue(byId[d1.id]?.status is ConnectionStatus.Connected)
                        assertEquals(ConnectionStatus.Disconnected, byId[d2.id]?.status)
                        assertTrue(byId[d3.id]?.status is ConnectionStatus.Connected)

                        // Manual disconnect suppresses auto-reconnect and onForeground warm reconnect
                        val acceptsBefore = s1.acceptedConnections.get()
                        engine.disconnect(d1.id)
                        withTimeout(2_000L) {
                            while (engine.state.value.devices.first { it.device.id == d1.id }.status != ConnectionStatus.Disconnected) {
                                delay(20L)
                            }
                        }
                        engine.onForeground()
                        delay(250L)
                        assertEquals(acceptsBefore, s1.acceptedConnections.get())
                        assertEquals(
                            ConnectionStatus.Disconnected,
                            engine.state.value.devices.first { it.device.id == d1.id }.status
                        )
                    } finally {
                        engine.shutdown()
                    }
                }
            }
        }
    }

    @Test
    fun importAdbKey_swapsLiveKeyForSubsequentConnections() = runBlocking {
        MiniFakeStb(model = "AuthSTB", manufacturer = "Jio", sdk = 30, requireAuthPublicKey = true).use { stb ->
            val replacementCrypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val replacementPair = replacementCrypto.exportKeyPair()
            val expectedPubKey = replacementCrypto.encodeAdbPublicKeyBytes().toString(Charsets.UTF_8).trimEnd('\u0000')

            val engine = AdbDeckEngine(
                keyStore = InMemoryKeyStore(),
                registryStorage = InMemoryTextStorage(),
                config = DeckConfig(autoReconnect = false)
            )
            engine.start()
            try {
                val d1 = engine.addManualDevice("127.0.0.1:${stb.port}", "Auth STB").getOrThrow()
                withTimeout(4_000L) {
                    while (stb.seenPublicKeys.isEmpty()) delay(20L)
                }
                val firstPubKey = stb.seenPublicKeys.first()
                assertTrue(firstPubKey != expectedPubKey)

                engine.importAdbKey(replacementPair).getOrThrow()
                assertEquals(replacementPair, engine.exportAdbKey())

                engine.reconnect(d1.id).getOrThrow()
                withTimeout(4_000L) {
                    while (stb.seenPublicKeys.size < 2) delay(20L)
                }
                assertEquals(expectedPubKey, stb.seenPublicKeys.last())
            } finally {
                engine.shutdown()
            }
        }
    }

    @Test
    fun callbacks_latencyCertPinClearNameAndIgnoreRemovedDeviceStatus() = runBlocking {
        val capturedCallbacks = AtomicReference<TransportCallbacks?>(null)
        val dummyProvider = object : com.adbdeck.core.ports.TransportProvider {
            override val protocol = DeviceProtocol.ATV_V2
            override fun createSession(
                deviceId: com.adbdeck.core.model.DeviceId,
                callbacks: TransportCallbacks
            ) = object : com.adbdeck.core.ports.TransportSession {
                override val deviceId = deviceId
                override val protocol = DeviceProtocol.ATV_V2
                override suspend fun connect(record: com.adbdeck.core.model.DeviceRecord) {
                    capturedCallbacks.set(callbacks)
                    callbacks.onStatusChanged(deviceId, ConnectionStatus.Connected(1L, "TestTV", 5L))
                }
                override suspend fun submitPairingSecret(secret: com.adbdeck.core.model.PairingSecret) = Result.success(Unit)
                override suspend fun cancelPairing() = Unit
                override suspend fun sendKey(input: com.adbdeck.core.model.KeyInput, mode: com.adbdeck.core.model.PressMode) = Result.success(Unit)
                override suspend fun keyDown(input: com.adbdeck.core.model.KeyInput) = Result.success(Unit)
                override suspend fun keyUp(input: com.adbdeck.core.model.KeyInput) = Result.success(Unit)
                override suspend fun sendText(text: String, submit: Boolean) = Result.success(Unit)
                override suspend fun launchApp(target: com.adbdeck.core.model.LaunchTarget) = Result.success(Unit)
                override suspend fun listLaunchableApps() = Result.success(emptyList<com.adbdeck.core.model.AppEntry>())
                override suspend fun queryPowerState() = Result.success(PowerState.UNKNOWN)
                override suspend fun disconnect() = Unit
                override suspend fun close() = Unit
            }
        }
        val engine = AdbDeckEngine(
            keyStore = InMemoryKeyStore(),
            registryStorage = InMemoryTextStorage(),
            extraTransportProviders = listOf(dummyProvider)
        )
        val events = CopyOnWriteArrayList<DeckEvent>()
        val eventJob = launch { engine.events.collect { events.add(it) } }
        engine.start()
        try {
            val dev = engine.addManualDevice("192.168.29.60:6466", "My Alias").getOrThrow()
            val cbs = requireNotNull(capturedCallbacks.get())

            // onLatencyUpdated patches Connected.lastLatencyMs directly.
            cbs.onLatencyUpdated(dev.id, 17L)
            val statusAfterLatency = engine.state.value.devices.first { it.device.id == dev.id }.status as ConnectionStatus.Connected
            assertEquals(17L, statusAfterLatency.lastLatencyMs)

            // onLatencyUpdated must never resurrect a Disconnected device.
            cbs.onStatusChanged(dev.id, ConnectionStatus.Disconnected)
            cbs.onLatencyUpdated(dev.id, 99L)
            assertEquals(
                ConnectionStatus.Disconnected,
                engine.state.value.devices.first { it.device.id == dev.id }.status
            )
            cbs.onStatusChanged(dev.id, ConnectionStatus.Connected(1L, "TestTV", 5L))

            // onCertPinUpdated persists pin without emitting premature DeviceConnected.
            cbs.onCertPinUpdated(dev.id, "abc123", pairingPort = 6469, isTrusted = true)
            withTimeout(2_000L) {
                while (engine.state.value.devices.first { it.device.id == dev.id }.device.pinnedCertSha256 != "abc123") {
                    delay(10L)
                }
            }
            val updated = engine.state.value.devices.first { it.device.id == dev.id }.device
            assertEquals(6469, updated.endpoint.pairingPort)
            assertTrue(updated.isTrusted)
            assertFalse(events.any { it is DeckEvent.DeviceConnected })

            // updateDevice(clearCustomName = true) clears customName back to friendlyName.
            assertEquals("My Alias", updated.customName)
            engine.updateDevice(dev.id, clearCustomName = true)
            val cleared = engine.state.value.devices.first { it.device.id == dev.id }.device
            assertEquals(null, cleared.customName)

            // updateDevice(endpoint = ...) resets live status, power, and volume.
            cbs.onVolumeChanged(dev.id, com.adbdeck.core.model.VolumeState(25, 100, false))
            engine.updateDevice(
                dev.id,
                endpoint = com.adbdeck.core.model.DeviceEndpoint("192.168.29.61", 6466, DeviceProtocol.ATV_V2)
            )
            val afterEndpointChange = engine.state.value.devices.first { it.device.id == dev.id }
            assertEquals("192.168.29.61", afterEndpointChange.device.endpoint.host)
            assertEquals(ConnectionStatus.Disconnected, afterEndpointChange.status)
            assertEquals(null, afterEndpointChange.volume)

            // Stale callbacks after removeDevice must be ignored.
            engine.removeDevice(dev.id)
            assertTrue(engine.state.value.devices.none { it.device.id == dev.id })
            cbs.onStatusChanged(dev.id, ConnectionStatus.Connected(2L, "Ghost", 1L))
            cbs.onVolumeChanged(dev.id, com.adbdeck.core.model.VolumeState(50, 100, false))
            assertTrue(engine.state.value.devices.none { it.device.id == dev.id })

            // Re-adding the same endpoint must not resurrect the stale Connected status.
            val reAdded = engine.addManualDevice("192.168.29.61:6466", selectAndConnect = false).getOrThrow()
            assertEquals(
                ConnectionStatus.Disconnected,
                engine.state.value.devices.first { it.device.id == reAdded.id }.status
            )
        } finally {
            eventJob.cancel()
            engine.shutdown()
        }
    }
}

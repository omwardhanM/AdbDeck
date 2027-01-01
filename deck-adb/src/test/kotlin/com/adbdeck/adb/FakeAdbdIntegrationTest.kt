package com.adbdeck.adb

import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeviceCapabilities
import com.adbdeck.core.model.KeyInput
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.ports.InMemoryKeyStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class FakeAdbdServer(
    private val banner: String = "device::ro.product.name=UHDHybridSTB;ro.product.model=JHSD200;features=shell_v2,cmd\u0000",
    private val requireAuthPrompt: Boolean = false,
    private val respondStls: Boolean = false,
    private val useShellV2: Boolean = true,
    private val firstWriteOkayDelayMs: Long = 0L,
    private val openOkayDelayMs: Long = 0L,
    private val onExecCommand: (String) -> Triple<String, String, Int> = { cmd ->
        when {
            cmd.contains("ro.product.model") -> Triple(
                "MODEL=JHSD200\nMFG=Reliance\nBRAND=Jio\nNAME=UHDHybridSTB\nSDK=31\nCMD_INPUT=1\nCMD_PKG=1\n",
                "",
                0
            )
            else -> Triple("ok:$cmd\n", "", 0)
        }
    }
) : Closeable {
    private val server = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
    private val threads = CopyOnWriteArrayList<Thread>()
    private val sockets = CopyOnWriteArrayList<Socket>()
    private val remoteIdGen = AtomicInteger(100)

    @Volatile
    private var running = true

    val port: Int get() = server.localPort
    val receivedKeyLines = CopyOnWriteArrayList<String>()
    val closedStreamCount = AtomicInteger(0)
    val acceptedConnections = AtomicInteger(0)
    val sawPublicKey = CompletableDeferred<Unit>()
    val openedDestinations = CopyOnWriteArrayList<String>()

    init {
        val acceptThread = Thread({
            while (running) {
                try {
                    val sock = server.accept()
                    sockets.add(sock)
                    acceptedConnections.incrementAndGet()
                    val t = Thread({ handleClient(sock) }, "FakeAdbd-Client").apply {
                        isDaemon = true
                        start()
                    }
                    threads.add(t)
                } catch (_: Exception) {
                    break
                }
            }
        }, "FakeAdbd-Accept").apply {
            isDaemon = true
            start()
        }
        threads.add(acceptThread)
    }

    private fun handleClient(sock: Socket) {
        try {
            val input = sock.getInputStream()
            val output = sock.getOutputStream()
            val writeLock = Any()
            var authStep = 0
            var keyStreamWriteCount = 0
            val openKeyStreams = mutableSetOf<Int>()

            fun send(cmd: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)) {
                val bytes = AdbProtocol.encodePacket(cmd, arg0, arg1, payload)
                synchronized(writeLock) {
                    output.write(bytes)
                    output.flush()
                }
            }

            while (running && !sock.isClosed) {
                val pkt = AdbProtocol.readPacket(input)
                when (pkt.command) {
                    AdbProtocol.A_CNXN -> {
                        if (respondStls) {
                            send(AdbProtocol.A_STLS, 0x01000000, 0)
                        } else {
                            authStep = 1
                            send(AdbProtocol.A_AUTH, AdbProtocol.ADB_AUTH_TOKEN, 0, ByteArray(20) { 0x42 })
                        }
                    }
                    AdbProtocol.A_AUTH -> {
                        if (pkt.arg0 == AdbProtocol.ADB_AUTH_SIGNATURE) {
                            if (requireAuthPrompt && authStep == 1) {
                                authStep = 2
                                send(AdbProtocol.A_AUTH, AdbProtocol.ADB_AUTH_TOKEN, 0, ByteArray(20) { 0x55 })
                            } else {
                                send(
                                    AdbProtocol.A_CNXN,
                                    AdbProtocol.CONNECT_VERSION,
                                    AdbProtocol.CONNECT_MAXDATA,
                                    banner.toByteArray(Charsets.UTF_8)
                                )
                            }
                        } else if (pkt.arg0 == AdbProtocol.ADB_AUTH_RSAPUBLICKEY) {
                            sawPublicKey.complete(Unit)
                            send(
                                AdbProtocol.A_CNXN,
                                AdbProtocol.CONNECT_VERSION,
                                AdbProtocol.CONNECT_MAXDATA,
                                banner.toByteArray(Charsets.UTF_8)
                            )
                        }
                    }
                    AdbProtocol.A_OPEN -> {
                        val clientLocalId = pkt.arg0
                        val serverLocalId = remoteIdGen.getAndIncrement()
                        val dest = pkt.payload.toString(Charsets.UTF_8).trimEnd('\u0000')
                        openedDestinations.add(dest)
                        if (openOkayDelayMs > 0L && dest.startsWith("shell,v2,raw:") && dest.length > "shell,v2,raw:".length) {
                            Thread.sleep(openOkayDelayMs)
                        }
                        send(AdbProtocol.A_OKAY, serverLocalId, clientLocalId)

                        when {
                            dest.startsWith("shell,v2,raw:") && dest.length > "shell,v2,raw:".length -> {
                                val cmd = dest.removePrefix("shell,v2,raw:")
                                val (stdout, stderr, exitCode) = onExecCommand(cmd)
                                Thread {
                                    if (useShellV2) {
                                        if (stdout.isNotEmpty()) {
                                            send(
                                                AdbProtocol.A_WRTE,
                                                serverLocalId,
                                                clientLocalId,
                                                ShellV2Codec.encodeFrame(ShellV2Codec.ID_STDOUT, stdout.toByteArray())
                                            )
                                        }
                                        if (stderr.isNotEmpty()) {
                                            send(
                                                AdbProtocol.A_WRTE,
                                                serverLocalId,
                                                clientLocalId,
                                                ShellV2Codec.encodeFrame(ShellV2Codec.ID_STDERR, stderr.toByteArray())
                                            )
                                        }
                                        send(
                                            AdbProtocol.A_WRTE,
                                            serverLocalId,
                                            clientLocalId,
                                            ShellV2Codec.encodeFrame(ShellV2Codec.ID_EXIT, byteArrayOf(exitCode.toByte()))
                                        )
                                    }
                                    send(AdbProtocol.A_CLSE, serverLocalId, clientLocalId)
                                }.start()
                            }
                            dest.startsWith("shell:") && dest.length > "shell:".length -> {
                                val cmd = dest.removePrefix("shell:")
                                val (stdout, _, _) = onExecCommand(cmd)
                                Thread {
                                    if (stdout.isNotEmpty()) {
                                        send(AdbProtocol.A_WRTE, serverLocalId, clientLocalId, stdout.toByteArray())
                                    }
                                    send(AdbProtocol.A_CLSE, serverLocalId, clientLocalId)
                                }.start()
                            }
                            else -> {
                                synchronized(openKeyStreams) { openKeyStreams.add(clientLocalId) }
                            }
                        }
                    }
                    AdbProtocol.A_WRTE -> {
                        val clientLocalId = pkt.arg0
                        val serverLocalId = pkt.arg1
                        val line = pkt.payload.toString(Charsets.UTF_8).trimEnd('\n', '\r')
                        receivedKeyLines.add(line)
                        val isFirst = synchronized(openKeyStreams) {
                            keyStreamWriteCount++
                            keyStreamWriteCount == 1
                        }
                        if (isFirst && firstWriteOkayDelayMs > 0L) {
                            Thread {
                                Thread.sleep(firstWriteOkayDelayMs)
                                try {
                                    send(AdbProtocol.A_OKAY, serverLocalId, clientLocalId)
                                } catch (_: Exception) {
                                }
                            }.start()
                        } else {
                            send(AdbProtocol.A_OKAY, serverLocalId, clientLocalId)
                        }
                    }
                    AdbProtocol.A_CLSE -> {
                        closedStreamCount.incrementAndGet()
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
    }

    fun dropClients() {
        sockets.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        sockets.clear()
    }

    override fun close() {
        running = false
        dropClients()
        try {
            server.close()
        } catch (_: Exception) {
        }
    }
}

class FakeAdbdIntegrationTest {

    @Test
    fun stlsResponse_failsImmediatelyWithTlsRequired() = runBlocking {
        FakeAdbdServer(respondStls = true).use { fake ->
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val start = System.currentTimeMillis()
            val res = AdbConnection.connect("127.0.0.1", fake.port, crypto)
            val elapsed = System.currentTimeMillis() - start

            assertTrue(res is ConnectResult.Failed)
            assertTrue((res as ConnectResult.Failed).error is DeckError.TlsRequired)
            assertTrue("Expected fast A_STLS rejection, got ${elapsed}ms", elapsed < 2_000L)
        }
    }

    @Test
    fun authPromptAndMultiplexedShellV2Exec_succeedsConcurrently() = runBlocking {
        FakeAdbdServer(requireAuthPrompt = true).use { fake ->
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            var awaitingAuthFired = false
            val res = AdbConnection.connect(
                host = "127.0.0.1",
                port = fake.port,
                crypto = crypto,
                onAwaitingAuthorization = { awaitingAuthFired = true }
            )
            assertTrue("Expected Connected, got $res", res is ConnectResult.Connected)
            assertTrue("Expected onAwaitingAuthorization callback", awaitingAuthFired)
            val conn = (res as ConnectResult.Connected).connection
            try {
                assertTrue(conn.banner.supportsShellV2)
                assertTrue(conn.writeKeyLine("cmd input keyevent 22").isSuccess)
                assertTrue(fake.openedDestinations.contains("shell,raw:"))

                val exec = conn.exec("echo hi").getOrThrow()
                assertEquals("ok:echo hi\n", exec.stdout)
                assertEquals(0, exec.exitCode)
            } finally {
                conn.close()
            }
            withTimeout(2_000L) {
                while (fake.closedStreamCount.get() < 1) delay(10L)
            }
        }
    }

    @Test
    fun legacyBannerWithoutShellV2_disablesPtyEchoOnce() = runBlocking {
        FakeAdbdServer(
            banner = "device::ro.product.model=LegacySTB\u0000",
            useShellV2 = false
        ).use { fake ->
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val conn = (AdbConnection.connect("127.0.0.1", fake.port, crypto) as ConnectResult.Connected).connection
            try {
                assertFalse(conn.banner.supportsShellV2)
                assertTrue(conn.writeKeyLine("input keyevent 22").isSuccess)
                assertTrue(fake.openedDestinations.contains("shell:"))
                assertEquals(listOf("stty -echo", "input keyevent 22"), fake.receivedKeyLines.toList())
            } finally {
                conn.close()
            }
        }
    }

    @Test
    fun keyInjector_coalescesBackloggedTapsAndCancelsRepeatsOnKeyUp() = runBlocking {
        FakeAdbdServer(firstWriteOkayDelayMs = 150L).use { fake ->
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val conn = (AdbConnection.connect("127.0.0.1", fake.port, crypto) as ConnectResult.Connected).connection
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val injector = KeyInjector(
                connection = conn,
                capabilities = DeviceCapabilities(shellV2 = true, cmdInput = true, multiKeyEvent = true, longPressFlag = true),
                scope = scope,
                config = DeckConfig(repeatInitialDelayMs = 80L, repeatIntervalMs = 40L)
            )
            try {
                // Tap 1 dispatches immediately with zero added delay
                injector.enqueueKey(KeyInput.Standard(RemoteKey.DPAD_RIGHT))
                withTimeout(2_000L) {
                    while (fake.receivedKeyLines.isEmpty()) delay(5L)
                }
                // While A_OKAY for tap 1 is delayed (150ms), burst taps 2-5 -> must coalesce into 1 write
                repeat(4) { injector.enqueueKey(KeyInput.Standard(RemoteKey.DPAD_RIGHT)) }
                withTimeout(2_000L) {
                    while (fake.receivedKeyLines.size < 2) delay(20L)
                }
                assertEquals("cmd input keyevent 22", fake.receivedKeyLines[0])
                assertEquals("cmd input keyevent 22 22 22 22", fake.receivedKeyLines[1])

                // Verify keyDown/keyUp stops repeating promptly
                val countBefore = fake.receivedKeyLines.size
                injector.keyDown(KeyInput.Standard(RemoteKey.VOLUME_UP))
                withTimeout(2_000L) {
                    while (fake.receivedKeyLines.size <= countBefore) delay(15L)
                }
                injector.keyUp(KeyInput.Standard(RemoteKey.VOLUME_UP))
                delay(40L) // allow any in-flight write started before keyUp to land
                val countAtRelease = fake.receivedKeyLines.size
                assertTrue(countAtRelease > countBefore)
                delay(160L)
                assertEquals(countAtRelease, fake.receivedKeyLines.size)
            } finally {
                injector.close()
                conn.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun keyInjector_nonAsciiOnlyTextDoesNotStallQueuedDpadKey() = runBlocking {
        FakeAdbdServer().use { fake ->
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val conn = (AdbConnection.connect("127.0.0.1", fake.port, crypto) as ConnectResult.Connected).connection
            val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
            val skippedCount = AtomicInteger(0)
            val injector = KeyInjector(
                connection = conn,
                capabilities = DeviceCapabilities(shellV2 = true, cmdInput = true, multiKeyEvent = true, longPressFlag = true),
                scope = scope,
                onTextCharsSkipped = { skippedCount.addAndGet(it) }
            )
            try {
                injector.enqueueText("🎉🚀", submit = false)
                injector.enqueueKey(KeyInput.Standard(RemoteKey.DPAD_DOWN))
                withTimeout(2_000L) {
                    while (fake.receivedKeyLines.isEmpty()) delay(10L)
                }
                assertEquals(listOf("cmd input keyevent 20"), fake.receivedKeyLines.toList())
                assertTrue("Expected skipped non-ASCII count >= 2, got ${skippedCount.get()}", skippedCount.get() >= 2)
            } finally {
                injector.close()
                conn.close()
                scope.cancel()
            }
        }
    }

    @Test
    fun exec_respectsSingleDeadlineAcrossOpenAndFinish() = runBlocking {
        FakeAdbdServer(
            openOkayDelayMs = 150L,
            onExecCommand = {
                Thread.sleep(200L)
                Triple("too-late\n", "", 0)
            }
        ).use { fake ->
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val conn = (AdbConnection.connect("127.0.0.1", fake.port, crypto) as ConnectResult.Connected).connection
            try {
                val start = System.currentTimeMillis()
                val res = conn.exec("slow", timeoutMs = 250L)
                val elapsed = System.currentTimeMillis() - start

                assertTrue(res.isFailure)
                val err = (res.exceptionOrNull() as? AdbDeckException)?.error
                assertTrue("Expected Timeout, got $err", err is DeckError.Timeout)
                assertTrue("Expected single-deadline timeout near 250ms, got ${elapsed}ms", elapsed < 500L)
            } finally {
                conn.close()
            }
        }
    }

    @Test
    fun close_concurrentWithActiveWritesDoesNotDeadlockOrThrow() = runBlocking {
        FakeAdbdServer().use { fake ->
            val crypto = AdbCrypto.loadOrCreate(InMemoryKeyStore())
            val conn = (AdbConnection.connect("127.0.0.1", fake.port, crypto) as ConnectResult.Connected).connection
            withTimeout(3_000L) {
                val jobs = (1..8).map { idx ->
                    async(Dispatchers.IO) {
                        if (idx == 4) {
                            conn.close()
                        } else {
                            conn.writeKeyLine("cmd input keyevent 22")
                        }
                    }
                }
                jobs.awaitAll()
                conn.close()
            }
            assertFalse(conn.isOpen)
        }
    }
}

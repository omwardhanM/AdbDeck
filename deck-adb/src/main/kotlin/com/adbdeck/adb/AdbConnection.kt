package com.adbdeck.adb

import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.ports.Clock
import com.adbdeck.core.ports.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

data class ShellResult(
    val stdout: String,
    val stderr: String = "",
    val exitCode: Int = 0,
    val truncated: Boolean = false
)

sealed interface ConnectResult {
    data class Connected(val connection: AdbConnection) : ConnectResult
    data class Failed(val error: DeckError) : ConnectResult
}

class AdbDeckException(val error: DeckError) : IOException(error.message)

/**
 * Single multiplexed ADB-over-TCP/IP connection backed by pure JDK sockets and
 * structured coroutines. Provides:
 * - Immediate `A_STLS` detection (fails fast with [DeckError.TlsRequired])
 * - Dedicated low-latency persistent key-injection stream (no PTY echo when `shell_v2` is advertised)
 * - Parallel short-lived `exec()` streams using `shell,v2,raw:` when available
 * - Mutex-serialized writes, per-stream flow control, and guaranteed `A_CLSE` cleanup
 */
class AdbConnection private constructor(
    val host: String,
    val port: Int,
    val banner: AdbBanner,
    val maxPayloadBytes: Int,
    private val socket: Socket,
    private val input: BufferedInputStream,
    private val output: BufferedOutputStream,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: Clock,
    private val onDisconnected: (DeckError?) -> Unit
) {
    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val closed = AtomicBoolean(false)
    private val disconnectNotified = AtomicBoolean(false)
    private val streamIdGen = AtomicInteger(1)
    private val writeMutex = Mutex()
    private val headerWriteScratch = ByteArray(AdbProtocol.HEADER_SIZE)
    private val keyStreamMutex = Mutex()
    private val streams = ConcurrentHashMap<Int, AdbStream>()
    private val lastActivityMsRef = AtomicLong(clock.nowMs())

    @Volatile
    private var keyStream: AdbStream? = null

    @Volatile
    private var agentStream: AdbStream? = null

    @Volatile
    private var agentReady: Boolean = false

    private val agentMutex = Mutex()
    private val agentReadyDeferred = AtomicReference<CompletableDeferred<Boolean>?>(null)
    private val agentPingDeferred = AtomicReference<CompletableDeferred<Boolean>?>(null)

    private var readerJob: Job? = null
    private val controlChannel = Channel<Triple<Int, Int, Int>>(capacity = 128)

    val isOpen: Boolean
        get() = !closed.get() && socket.isConnected && !socket.isClosed

    val isInputAgentActive: Boolean
        get() = agentReady && agentStream?.let { !it.isClosed && it.remoteId != 0 } == true

    val lastActivityMs: Long
        get() = lastActivityMsRef.get()

    private class AdbStream(
        val localId: Int,
        val onData: ((ByteArray) -> Unit)? = null,
        val onClosed: (() -> Unit)? = null
    ) {
        val lock = Any()
        val writeMutex = Mutex()

        @Volatile
        var remoteId: Int = 0

        @Volatile
        var isClosed: Boolean = false

        val openDeferred = CompletableDeferred<Boolean>()
        var writeOkayDeferred: CompletableDeferred<Boolean>? = null

        fun markOpened(peerRemoteId: Int) {
            synchronized(lock) {
                if (isClosed) return
                remoteId = peerRemoteId
                openDeferred.complete(true)
            }
        }

        fun markWriteOkay() {
            synchronized(lock) {
                writeOkayDeferred?.complete(true)
                writeOkayDeferred = null
            }
        }

        fun prepareWriteOkay(): CompletableDeferred<Boolean>? {
            synchronized(lock) {
                if (isClosed || remoteId == 0) return null
                return CompletableDeferred<Boolean>().also { writeOkayDeferred = it }
            }
        }

        fun clearWriteOkay(deferred: CompletableDeferred<Boolean>) {
            synchronized(lock) {
                if (writeOkayDeferred === deferred) {
                    writeOkayDeferred = null
                }
            }
        }

        fun markClosed(): Int {
            val peerId: Int
            val shouldInvokeCallback: Boolean
            synchronized(lock) {
                if (isClosed) return 0
                isClosed = true
                peerId = remoteId
                shouldInvokeCallback = true
                openDeferred.complete(false)
                writeOkayDeferred?.complete(false)
                writeOkayDeferred = null
            }
            if (shouldInvokeCallback) {
                onClosed?.invoke()
            }
            return peerId
        }
    }

    private fun startReader() {
        scope.launch {
            for ((cmd, arg0, arg1) in controlChannel) {
                if (closed.get()) break
                writePacketSafe(cmd, arg0, arg1)
            }
        }
        readerJob = scope.launch {
            val headerScratch = ByteArray(AdbProtocol.HEADER_SIZE)
            var terminalError: DeckError? = null
            try {
                while (isActive && !closed.get()) {
                    val packet = AdbProtocol.readPacket(input, headerScratch)
                    lastActivityMsRef.set(clock.nowMs())
                    when (packet.command) {
                        AdbProtocol.A_OKAY -> {
                            val localId = packet.arg1
                            val stream = streams[localId]
                            if (stream != null) {
                                if (stream.remoteId == 0) {
                                    if (packet.arg0 == 0) {
                                        streams.remove(localId)
                                        stream.markClosed()
                                    } else {
                                        stream.markOpened(packet.arg0)
                                    }
                                } else {
                                    stream.markWriteOkay()
                                }
                            }
                        }
                        AdbProtocol.A_WRTE -> {
                            val localId = packet.arg1
                            val stream = streams[localId]
                            if (stream != null && !stream.isClosed) {
                                val remoteId = stream.remoteId
                                stream.onData?.invoke(packet.payload)
                                if (remoteId != 0) {
                                    controlChannel.trySend(Triple(AdbProtocol.A_OKAY, localId, remoteId))
                                }
                            } else if (packet.arg0 != 0) {
                                controlChannel.trySend(Triple(AdbProtocol.A_CLSE, localId, packet.arg0))
                            }
                        }
                        AdbProtocol.A_CLSE -> {
                            val localId = packet.arg1
                            val stream = streams.remove(localId)
                            if (stream != null) {
                                val peerId = stream.remoteId
                                try {
                                    if (peerId != 0 && !stream.isClosed && !closed.get()) {
                                        withTimeoutOrNull(CONTROL_CLOSE_TIMEOUT_MS) {
                                            writePacketSafe(AdbProtocol.A_CLSE, localId, peerId)
                                        }
                                    }
                                } finally {
                                    stream.markClosed()
                                    if (keyStream === stream) {
                                        keyStream = null
                                    }
                                    if (agentStream === stream) {
                                        agentStream = null
                                        agentReady = false
                                        agentReadyDeferred.getAndSet(null)?.complete(false)
                                        agentPingDeferred.getAndSet(null)?.complete(false)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (!closed.get()) {
                    terminalError = DeckError.Io(e.message ?: "ADB connection closed")
                }
            } catch (e: Exception) {
                if (!closed.get()) {
                    terminalError = DeckError.ProtocolError(e.message ?: "Reader failure")
                }
            } finally {
                val wasAlreadyClosed = closed.getAndSet(true)
                controlChannel.close()
                failAllStreams()
                closeSocketQuietly()
                if (!wasAlreadyClosed && disconnectNotified.compareAndSet(false, true)) {
                    onDisconnected(terminalError)
                }
                scope.cancel()
            }
        }
    }

    suspend fun writeKeyLine(
        commandLine: String,
        openTimeoutMs: Long = DEFAULT_OPEN_TIMEOUT_MS,
        writeTimeoutMs: Long = DEFAULT_WRITE_TIMEOUT_MS
    ): Result<Unit> = keyStreamMutex.withLock {
        if (!isOpen) return Result.failure(AdbDeckException(DeckError.StreamClosed))
        val stream = ensureKeyStreamLocked(openTimeoutMs)
            ?: return Result.failure(AdbDeckException(DeckError.StreamClosed))
        val lineBytes = "$commandLine\n".toByteArray(Charsets.UTF_8)
        val ok = writeToStream(stream, lineBytes, writeTimeoutMs)
        if (!ok) {
            closeStream(stream)
            if (keyStream === stream) keyStream = null
            return Result.failure(AdbDeckException(DeckError.Io("Key stream write failed or timed out")))
        }
        return Result.success(Unit)
    }

    suspend fun ping(timeoutMs: Long = DEFAULT_PING_TIMEOUT_MS): Boolean {
        if (!isOpen) return false
        if (isInputAgentActive) {
            val stream = agentStream ?: return false
            val deferred = CompletableDeferred<Boolean>()
            agentPingDeferred.getAndSet(deferred)?.complete(false)
            val ok = writeToStream(stream, "P\n".toByteArray(Charsets.UTF_8), timeoutMs)
            if (!ok) {
                agentPingDeferred.compareAndSet(deferred, null)
                return false
            }
            return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
        }
        return writeKeyLine(":", openTimeoutMs = timeoutMs, writeTimeoutMs = timeoutMs).isSuccess
    }

    /**
     * Pushes and starts the tiny resident [com.adbdeck.agent.InputAgent] DEX once per device
     * to inject key/text events via `InputManager.injectInputEvent(..., ASYNC)` in < 5ms.
     * Safe to fail: callers keep using `input keyevent` on the fallback shell stream.
     */
    suspend fun startInputAgent(
        dexBytes: ByteArray? = loadBundledInputAgentDex(),
        timeoutMs: Long = DEFAULT_AGENT_START_TIMEOUT_MS
    ): Boolean = agentMutex.withLock {
        if (!isOpen || dexBytes == null || dexBytes.isEmpty()) return false
        if (isInputAgentActive) return true

        val remotePath = REMOTE_AGENT_DEX_PATH
        val tmpB64 = "$remotePath.b64"
        val checkCmd = "[ -s $remotePath ] && [ \"\$(wc -c < $remotePath)\" = \"${dexBytes.size}\" ] && echo OK || echo MISS"
        val check = exec(checkCmd, timeoutMs = DEFAULT_EXEC_TIMEOUT_MS).getOrNull()?.stdout?.trim().orEmpty()
        if (check != "OK") {
            val b64 = AdbCrypto.encodeBase64(dexBytes)
            if (exec("rm -f $tmpB64", timeoutMs = DEFAULT_EXEC_TIMEOUT_MS).isFailure) return false
            var pos = 0
            while (pos < b64.length) {
                val end = minOf(pos + AGENT_PUSH_CHUNK_CHARS, b64.length)
                val chunk = b64.substring(pos, end)
                val res = exec("printf '%s' '$chunk' >> $tmpB64", timeoutMs = DEFAULT_EXEC_TIMEOUT_MS)
                if (res.isFailure) return false
                pos = end
            }
            val decodeCmd = "base64 -d $tmpB64 > $remotePath.tmp && mv $remotePath.tmp $remotePath && rm -f $tmpB64 && wc -c < $remotePath"
            val decodedSize = exec(decodeCmd, timeoutMs = DEFAULT_EXEC_TIMEOUT_MS)
                .getOrNull()?.stdout?.trim()?.toIntOrNull()
            if (decodedSize != dexBytes.size) return false
        }

        val ready = CompletableDeferred<Boolean>()
        agentReadyDeferred.getAndSet(ready)?.complete(false)
        val lineBuf = StringBuilder()
        val localId = streamIdGen.getAndIncrement()
        val stream = AdbStream(
            localId = localId,
            onData = { chunk ->
                synchronized(lineBuf) {
                    if (lineBuf.length + chunk.size > MAX_AGENT_LINE_CHARS) {
                        lineBuf.setLength(0)
                        return@synchronized
                    }
                    lineBuf.append(chunk.toString(Charsets.ISO_8859_1))
                    while (true) {
                        val nl = lineBuf.indexOf('\n')
                        if (nl < 0) break
                        val line = lineBuf.substring(0, nl).trim()
                        lineBuf.delete(0, nl + 1)
                        when {
                            line == "READY" -> agentReadyDeferred.getAndSet(null)?.complete(true)
                            line == "OK" -> agentPingDeferred.getAndSet(null)?.complete(true)
                            line.startsWith("FATAL:") -> agentReadyDeferred.getAndSet(null)?.complete(false)
                        }
                    }
                }
            },
            onClosed = {
                agentReady = false
                if (agentStream?.localId == localId) agentStream = null
                agentReadyDeferred.getAndSet(null)?.complete(false)
                agentPingDeferred.getAndSet(null)?.complete(false)
            }
        )

        val dest = if (banner.supportsShellV2) "shell,raw:\u0000" else "shell:\u0000"
        streams[localId] = stream
        return try {
            writePacket(AdbProtocol.A_OPEN, localId, 0, dest.toByteArray(Charsets.UTF_8))
            val opened = withTimeoutOrNull(DEFAULT_OPEN_TIMEOUT_MS) { stream.openDeferred.await() } ?: false
            if (!opened || stream.remoteId == 0) {
                closeStream(stream)
                return false
            }
            if (!banner.supportsShellV2) {
                if (!writeToStream(stream, "stty -echo\n".toByteArray(Charsets.UTF_8), DEFAULT_OPEN_TIMEOUT_MS)) {
                    closeStream(stream)
                    return false
                }
            }
            val launchCmd = "CLASSPATH=$remotePath app_process / com.adbdeck.agent.InputAgent\n"
            if (!writeToStream(stream, launchCmd.toByteArray(Charsets.UTF_8), DEFAULT_WRITE_TIMEOUT_MS)) {
                closeStream(stream)
                return false
            }
            val isReady = withTimeoutOrNull(timeoutMs) { ready.await() } ?: false
            if (!isReady) {
                agentReadyDeferred.compareAndSet(ready, null)
                closeStream(stream)
                return false
            }
            val attached = synchronized(stream.lock) {
                if (stream.isClosed || !isOpen) {
                    false
                } else {
                    agentStream = stream
                    agentReady = true
                    true
                }
            }
            if (!attached) {
                closeStream(stream)
                return false
            }
            true
        } catch (e: CancellationException) {
            agentReadyDeferred.compareAndSet(ready, null)
            closeStream(stream)
            throw e
        } catch (_: Exception) {
            agentReadyDeferred.compareAndSet(ready, null)
            closeStream(stream)
            false
        }
    }

    suspend fun writeAgentLine(
        line: String,
        writeTimeoutMs: Long = DEFAULT_WRITE_TIMEOUT_MS
    ): Result<Unit> {
        val stream = agentStream
        if (!agentReady || stream == null || stream.isClosed || stream.remoteId == 0) {
            return Result.failure(AdbDeckException(DeckError.StreamClosed))
        }
        val ok = writeToStream(stream, "$line\n".toByteArray(Charsets.UTF_8), writeTimeoutMs)
        if (!ok) {
            agentReady = false
            closeStream(stream)
            if (agentStream === stream) agentStream = null
            return Result.failure(AdbDeckException(DeckError.Io("InputAgent write failed")))
        }
        return Result.success(Unit)
    }

    /**
     * Executes a one-shot command on a dedicated multiplexed stream so it never
     * stalls the persistent key-injection stream. Uses `shell,v2,raw:` when the
     * peer advertises `shell_v2` for accurate stdout, stderr, and exit codes.
     */
    suspend fun exec(
        command: String,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS,
        maxStdoutBytes: Int = DEFAULT_MAX_STDOUT_BYTES,
        maxStderrBytes: Int = DEFAULT_MAX_STDERR_BYTES
    ): Result<ShellResult> {
        if (!isOpen) return Result.failure(AdbDeckException(DeckError.StreamClosed))

        val useV2 = banner.supportsShellV2
        val stdoutCollector = BoundedByteCollector(maxStdoutBytes)
        val stderrCollector = BoundedByteCollector(maxStderrBytes)
        val decoder = if (useV2) ShellV2Decoder() else null
        val closedSignal = CompletableDeferred<Unit>()
        val exitCodeRef = AtomicInteger(0)
        val decodeErrorRef = AtomicReference<Throwable?>(null)

        val localId = streamIdGen.getAndIncrement()
        val stream = AdbStream(
            localId = localId,
            onData = { chunk ->
                try {
                    if (decoder != null) {
                        decoder.feed(chunk) { event ->
                            when (event) {
                                is ShellV2Event.Stdout -> stdoutCollector.append(event.bytes)
                                is ShellV2Event.Stderr -> stderrCollector.append(event.bytes)
                                is ShellV2Event.Exit -> exitCodeRef.set(event.code)
                                is ShellV2Event.Unknown -> Unit
                            }
                        }
                    } else {
                        stdoutCollector.append(chunk)
                    }
                } catch (t: Throwable) {
                    decodeErrorRef.compareAndSet(null, t)
                    closedSignal.complete(Unit)
                }
            },
            onClosed = {
                closedSignal.complete(Unit)
            }
        )

        val destination = if (useV2) "shell,v2,raw:$command\u0000" else "shell:$command\u0000"
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        fun remainingMs(): Long = ((deadlineNs - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)

        streams[localId] = stream
        try {
            writePacket(
                AdbProtocol.A_OPEN,
                localId,
                0,
                destination.toByteArray(Charsets.UTF_8)
            )
            val opened = withTimeoutOrNull(remainingMs()) { stream.openDeferred.await() } ?: false
            if (!opened || stream.remoteId == 0) {
                return Result.failure(
                    AdbDeckException(
                        if (!isOpen || stream.isClosed) DeckError.StreamClosed
                        else DeckError.Timeout("open shell stream", timeoutMs)
                    )
                )
            }
            val remaining = remainingMs()
            val finished = if (remaining <= 0L) {
                closedSignal.isCompleted
            } else {
                withTimeoutOrNull(remaining) {
                    closedSignal.await()
                    true
                } ?: false
            }
            if (!finished) {
                return Result.failure(AdbDeckException(DeckError.Timeout("exec($command)", timeoutMs)))
            }
            decodeErrorRef.get()?.let {
                return Result.failure(AdbDeckException(DeckError.ProtocolError(it.message ?: "shell_v2 decode failed")))
            }
            return Result.success(
                ShellResult(
                    stdout = stdoutCollector.toUtf8String(normalizeCrlf = !useV2),
                    stderr = stderrCollector.toUtf8String(normalizeCrlf = !useV2),
                    exitCode = exitCodeRef.get(),
                    truncated = stdoutCollector.truncated || stderrCollector.truncated
                )
            )
        } catch (e: IOException) {
            return Result.failure(AdbDeckException(DeckError.Io(e.message ?: "exec I/O error")))
        } finally {
            closeStream(stream)
        }
    }

    private suspend fun ensureKeyStreamLocked(openTimeoutMs: Long): AdbStream? {
        val current = keyStream
        if (current != null && !current.isClosed && current.remoteId != 0) {
            return current
        }
        val localId = streamIdGen.getAndIncrement()
        val stream = AdbStream(localId = localId)
        val useRaw = banner.supportsShellV2
        val destination = if (useRaw) "shell,raw:\u0000" else "shell:\u0000"
        streams[localId] = stream
        return try {
            writePacket(
                AdbProtocol.A_OPEN,
                localId,
                0,
                destination.toByteArray(Charsets.UTF_8)
            )
            val opened = withTimeoutOrNull(openTimeoutMs) { stream.openDeferred.await() } ?: false
            if (!opened || stream.remoteId == 0) {
                closeStream(stream)
                return null
            }
            if (!useRaw) {
                // Disable PTY echo on legacy shell streams to cut reverse traffic in half.
                if (!writeToStream(stream, "stty -echo\n".toByteArray(Charsets.UTF_8), openTimeoutMs)) {
                    closeStream(stream)
                    return null
                }
            }
            keyStream = stream
            stream
        } catch (e: CancellationException) {
            closeStream(stream)
            throw e
        } catch (_: Exception) {
            closeStream(stream)
            null
        }
    }

    private suspend fun writeToStream(
        stream: AdbStream,
        bytes: ByteArray,
        timeoutMs: Long
    ): Boolean = stream.writeMutex.withLock {
        var offset = 0
        while (offset < bytes.size) {
            if (closed.get() || stream.isClosed || stream.remoteId == 0) return false
            val end = minOf(offset + maxPayloadBytes, bytes.size)
            val chunk = if (offset == 0 && end == bytes.size) bytes else bytes.copyOfRange(offset, end)
            val okay = stream.prepareWriteOkay() ?: return false
            try {
                writePacket(AdbProtocol.A_WRTE, stream.localId, stream.remoteId, chunk)
            } catch (_: IOException) {
                stream.clearWriteOkay(okay)
                return false
            }
            val acked = withTimeoutOrNull(timeoutMs) { okay.await() } ?: false
            if (!acked) {
                stream.clearWriteOkay(okay)
                return false
            }
            offset = end
        }
        return true
    }

    private suspend fun closeStream(stream: AdbStream) {
        streams.remove(stream.localId)
        val peerId = stream.markClosed()
        if (peerId != 0 && !closed.get()) {
            withContext(NonCancellable) {
                writePacketSafe(AdbProtocol.A_CLSE, stream.localId, peerId)
            }
        }
    }

    private suspend fun writePacketSafe(
        command: Int,
        arg0: Int,
        arg1: Int,
        payload: ByteArray = ByteArray(0)
    ) {
        try {
            writePacket(command, arg0, arg1, payload)
        } catch (_: IOException) {
        }
    }

    private suspend fun writePacket(
        command: Int,
        arg0: Int,
        arg1: Int,
        payload: ByteArray = ByteArray(0)
    ) {
        writeMutex.withLock {
            withContext(ioDispatcher) {
                if (closed.get()) throw IOException("ADB connection closed")
                AdbProtocol.fillHeader(headerWriteScratch, command, arg0, arg1, payload)
                output.write(headerWriteScratch, 0, AdbProtocol.HEADER_SIZE)
                if (payload.isNotEmpty()) {
                    output.write(payload)
                }
                output.flush()
                lastActivityMsRef.set(clock.nowMs())
            }
        }
    }

    private fun failAllStreams() {
        val snapshot = ArrayList(streams.values)
        streams.clear()
        keyStream = null
        agentStream = null
        agentReady = false
        agentReadyDeferred.getAndSet(null)?.complete(false)
        agentPingDeferred.getAndSet(null)?.complete(false)
        snapshot.forEach { it.markClosed() }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        disconnectNotified.set(true)
        controlChannel.close()
        val activeStreams = ArrayList(streams.values)
        failAllStreams()
        readerJob?.cancel()
        scope.cancel()
        // Dispatch blocking socket flush/close onto ioDispatcher so callers on Main never stall.
        CoroutineScope(ioDispatcher).launch {
            if (activeStreams.isNotEmpty() && !socket.isClosed && writeMutex.tryLock()) {
                try {
                    for (stream in activeStreams) {
                        val peerId = stream.remoteId
                        if (peerId != 0) {
                            AdbProtocol.fillHeader(headerWriteScratch, AdbProtocol.A_CLSE, stream.localId, peerId, EMPTY_BYTES)
                            output.write(headerWriteScratch, 0, AdbProtocol.HEADER_SIZE)
                        }
                    }
                    output.flush()
                } catch (_: IOException) {
                } finally {
                    writeMutex.unlock()
                }
            }
            closeSocketQuietly()
        }
    }

    private fun closeSocketQuietly() {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    companion object {
        private const val DEFAULT_OPEN_TIMEOUT_MS = 4_000L
        private const val DEFAULT_WRITE_TIMEOUT_MS = 4_000L
        private const val DEFAULT_PING_TIMEOUT_MS = 4_000L
        private const val DEFAULT_EXEC_TIMEOUT_MS = 5_000L
        private const val DEFAULT_AGENT_START_TIMEOUT_MS = 5_000L
        private const val AGENT_PUSH_CHUNK_CHARS = 1_500
        private const val REMOTE_AGENT_DEX_PATH = "/data/local/tmp/adbdeck-input-v1.dex"
        private const val BUNDLED_AGENT_RESOURCE = "adbdeck/input-agent.bin"
        private const val DEFAULT_MAX_STDOUT_BYTES = 512 * 1024
        private const val DEFAULT_MAX_STDERR_BYTES = 64 * 1024
        private const val MAX_AGENT_LINE_CHARS = 64 * 1024
        private const val CONTROL_CLOSE_TIMEOUT_MS = 1_000L
        private const val A_STLS_VERSION = 0x01000000
        private val EMPTY_BYTES = ByteArray(0)
        private val cachedAgentDex: ByteArray? by lazy {
            AdbConnection::class.java.classLoader?.getResourceAsStream(BUNDLED_AGENT_RESOURCE)?.use { it.readBytes() }
        }

        fun loadBundledInputAgentDex(): ByteArray? = cachedAgentDex

        suspend fun connect(
            host: String,
            port: Int,
            crypto: AdbCrypto,
            config: DeckConfig = DeckConfig(),
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            clock: Clock = SystemClock,
            isCancelled: () -> Boolean = { false },
            onSocketCreated: (Socket) -> Unit = {},
            onAwaitingAuthorization: () -> Unit = {},
            tlsUpgrader: (suspend (Socket) -> Socket)? = null,
            onDisconnected: (DeckError?) -> Unit = {}
        ): ConnectResult = withContext(ioDispatcher) {
            var activeSocket = Socket()
            onSocketCreated(activeSocket)
            var sentSignature = false
            var sentPublicKey = false
            try {
                activeSocket.connect(InetSocketAddress(host, port), config.connectTimeoutMs.toInt())
                activeSocket.tcpNoDelay = true
                activeSocket.keepAlive = true
                activeSocket.soTimeout = config.handshakeTimeoutMs.toInt()

                if (isCancelled()) {
                    closeQuietly(activeSocket)
                    return@withContext ConnectResult.Failed(DeckError.StreamClosed)
                }

                var input = BufferedInputStream(activeSocket.getInputStream(), 16 * 1024)
                var output = BufferedOutputStream(activeSocket.getOutputStream(), 16 * 1024)

                fun sendSync(command: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)) {
                    output.write(AdbProtocol.encodePacket(command, arg0, arg1, payload))
                    output.flush()
                }

                sendSync(
                    AdbProtocol.A_CNXN,
                    AdbProtocol.CONNECT_VERSION,
                    AdbProtocol.CONNECT_MAXDATA,
                    AdbProtocol.CONNECT_PAYLOAD
                )

                val headerScratch = ByteArray(AdbProtocol.HEADER_SIZE)
                while (!isCancelled()) {
                    val packet = AdbProtocol.readPacket(input, headerScratch)
                    when (packet.command) {
                        AdbProtocol.A_STLS -> {
                            if (tlsUpgrader == null) {
                                closeQuietly(activeSocket)
                                return@withContext ConnectResult.Failed(DeckError.TlsRequired(host, port))
                            }
                            sendSync(AdbProtocol.A_STLS, A_STLS_VERSION, 0)
                            val upgraded = tlsUpgrader(activeSocket)
                            activeSocket = upgraded
                            onSocketCreated(upgraded)
                            if (isCancelled()) {
                                closeQuietly(upgraded)
                                return@withContext ConnectResult.Failed(DeckError.StreamClosed)
                            }
                            upgraded.soTimeout = config.handshakeTimeoutMs.toInt()
                            input = BufferedInputStream(upgraded.getInputStream(), 16 * 1024)
                            output = BufferedOutputStream(upgraded.getOutputStream(), 16 * 1024)
                        }
                        AdbProtocol.A_AUTH -> {
                            if (packet.arg0 != AdbProtocol.ADB_AUTH_TOKEN) {
                                continue
                            }
                            when {
                                !sentSignature -> {
                                    sentSignature = true
                                    val sig = crypto.signToken(packet.payload)
                                    sendSync(AdbProtocol.A_AUTH, AdbProtocol.ADB_AUTH_SIGNATURE, 0, sig)
                                }
                                !sentPublicKey -> {
                                    sentPublicKey = true
                                    activeSocket.soTimeout = config.authPromptTimeoutMs.toInt()
                                    onAwaitingAuthorization()
                                    val pubBytes = crypto.encodeAdbPublicKeyBytes(config.keyLabel)
                                    sendSync(AdbProtocol.A_AUTH, AdbProtocol.ADB_AUTH_RSAPUBLICKEY, 0, pubBytes)
                                }
                                else -> {
                                    closeQuietly(activeSocket)
                                    return@withContext ConnectResult.Failed(DeckError.AuthRejected)
                                }
                            }
                        }
                        AdbProtocol.A_CNXN -> {
                            activeSocket.soTimeout = 0
                            val maxPayload = if (packet.arg1 > 0) {
                                minOf(packet.arg1, AdbProtocol.CONNECT_MAXDATA)
                            } else {
                                AdbProtocol.CONNECT_MAXDATA
                            }
                            val banner = AdbProtocol.parseBanner(packet.payload)
                            val connection = AdbConnection(
                                host = host,
                                port = port,
                                banner = banner,
                                maxPayloadBytes = maxPayload,
                                socket = activeSocket,
                                input = input,
                                output = output,
                                ioDispatcher = ioDispatcher,
                                clock = clock,
                                onDisconnected = onDisconnected
                            )
                            connection.startReader()
                            return@withContext ConnectResult.Connected(connection)
                        }
                        else -> {
                            // Ignore unexpected pre-CNXN packets during handshake
                        }
                    }
                }
                closeQuietly(activeSocket)
                ConnectResult.Failed(DeckError.StreamClosed)
            } catch (e: ConnectException) {
                closeQuietly(activeSocket)
                ConnectResult.Failed(DeckError.ConnectionRefused(host, port))
            } catch (e: NoRouteToHostException) {
                closeQuietly(activeSocket)
                ConnectResult.Failed(DeckError.Unreachable(host, port))
            } catch (e: UnknownHostException) {
                closeQuietly(activeSocket)
                ConnectResult.Failed(DeckError.Unreachable(host, port))
            } catch (e: SocketTimeoutException) {
                closeQuietly(activeSocket)
                val err = if (sentPublicKey) {
                    DeckError.AuthPromptTimedOut
                } else {
                    DeckError.Timeout("ADB connect/handshake", config.handshakeTimeoutMs)
                }
                ConnectResult.Failed(err)
            } catch (e: CancellationException) {
                closeQuietly(activeSocket)
                throw e
            } catch (e: AdbDeckException) {
                closeQuietly(activeSocket)
                ConnectResult.Failed(e.error)
            } catch (e: IOException) {
                closeQuietly(activeSocket)
                val err = if (isCancelled()) DeckError.StreamClosed
                else DeckError.Io(e.message ?: "ADB connection failed")
                ConnectResult.Failed(err)
            } catch (e: Exception) {
                closeQuietly(activeSocket)
                ConnectResult.Failed(DeckError.ProtocolError(e.message ?: "Handshake failure"))
            }
        }

        private fun closeQuietly(socket: Socket) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }
}

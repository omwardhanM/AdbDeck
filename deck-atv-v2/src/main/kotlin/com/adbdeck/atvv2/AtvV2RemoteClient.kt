package com.adbdeck.atvv2

import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.KeyInput
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.model.VolumeState
import com.adbdeck.core.ports.Clock
import com.adbdeck.core.ports.SystemClock
import com.adbdeck.tls.TlsContexts
import com.adbdeck.tls.TlsIdentity
import com.adbdeck.tls.TrustMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket

sealed interface AtvConnectResult {
    data class Connected(val client: AtvV2RemoteClient, val deviceModel: String?) : AtvConnectResult
    data class Failed(val error: DeckError) : AtvConnectResult
}

/**
 * Persistent mutual-TLS remote control client for Android TV Remote v2 (port 6466).
 * Verifies the server certificate against the SHA-256 fingerprint pinned during pairing.
 */
class AtvV2RemoteClient private constructor(
    private val socket: SSLSocket,
    private val input: InputStream,
    private val output: OutputStream,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: Clock,
    private val onVolumeChanged: (VolumeState) -> Unit,
    private val onLatencyMs: (Long) -> Unit,
    private val onDisconnected: (DeckError?) -> Unit
) {
    private val scope = CoroutineScope(ioDispatcher + SupervisorJob())
    private val writeMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val disconnectNotified = AtomicBoolean(false)
    private val imeCounter = AtomicInteger(0)

    @Volatile
    private var fieldCounter: Int = 1

    private var readerJob: Job? = null
    private val pongChannel = Channel<Int>(capacity = 32)

    val isOpen: Boolean get() = !closed.get() && !socket.isClosed

    private fun startReader() {
        scope.launch {
            for (val1 in pongChannel) {
                if (closed.get()) break
                sendFrame(AtvV2Messages.remotePingResponse(val1))
            }
        }
        readerJob = scope.launch {
            var error: DeckError? = null
            try {
                while (isActive && !closed.get()) {
                    val frame = ProtoWriter.readFrame(input)
                    for (msg in AtvV2Messages.parseRemoteMessages(frame)) {
                        when (msg) {
                            is AtvV2Messages.IncomingRemoteEvent.PingRequest -> {
                                pongChannel.trySend(msg.val1)
                            }
                            is AtvV2Messages.IncomingRemoteEvent.VolumeUpdate -> {
                                onVolumeChanged(msg.volume)
                            }
                            is AtvV2Messages.IncomingRemoteEvent.ImeFieldSync -> {
                                msg.fieldCounter?.let { if (it >= 0) fieldCounter = it }
                                msg.imeCounter?.let { if (it >= 0) imeCounter.set(it) }
                            }
                            else -> Unit
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (!closed.get()) {
                    error = DeckError.Io(e.message ?: "ATV v2 connection closed")
                }
            } catch (e: Exception) {
                if (!closed.get()) {
                    error = DeckError.ProtocolError(e.message ?: "ATV v2 reader failure")
                }
            } finally {
                val already = closed.getAndSet(true)
                pongChannel.close()
                closeSocketQuietly()
                if (!already && disconnectNotified.compareAndSet(false, true)) {
                    onDisconnected(error)
                }
                scope.cancel()
            }
        }
    }

    suspend fun sendKey(input: KeyInput, mode: PressMode = PressMode.TAP): Result<Unit> {
        val dir = when (mode) {
            PressMode.TAP -> AtvV2Messages.DIR_SHORT
            PressMode.LONG_PRESS -> AtvV2Messages.DIR_START_LONG
        }
        val res = sendFrame(AtvV2Messages.remoteKeyInject(input.code, dir))
        if (mode == PressMode.LONG_PRESS && res.isSuccess) {
            return try {
                delay(LONG_PRESS_HOLD_MS)
                Result.success(Unit)
            } finally {
                withContext(NonCancellable) {
                    if (isOpen) sendFrame(AtvV2Messages.remoteKeyInject(input.code, AtvV2Messages.DIR_END_LONG))
                }
            }
        }
        return res
    }

    suspend fun keyDown(input: KeyInput): Result<Unit> =
        sendFrame(AtvV2Messages.remoteKeyInject(input.code, AtvV2Messages.DIR_START_LONG))

    suspend fun keyUp(input: KeyInput): Result<Unit> =
        sendFrame(AtvV2Messages.remoteKeyInject(input.code, AtvV2Messages.DIR_END_LONG))

    suspend fun sendText(text: String, submit: Boolean = false): Result<Unit> {
        if (text.isNotEmpty()) {
            val res = sendFrame(
                AtvV2Messages.remoteImeText(
                    text = text,
                    imeCounter = imeCounter.incrementAndGet(),
                    fieldCounter = fieldCounter
                )
            )
            if (res.isFailure) return res
        }
        if (submit) {
            return sendFrame(AtvV2Messages.remoteKeyInject(RemoteKey.ENTER.code, AtvV2Messages.DIR_SHORT))
        }
        return Result.success(Unit)
    }

    suspend fun launchApp(target: LaunchTarget): Result<Unit> {
        val uri = when (target) {
            is LaunchTarget.Uri -> target.uri
            is LaunchTarget.Package -> {
                if (!PACKAGE_NAME_REGEX.matches(target.packageName)) {
                    return Result.failure(IllegalArgumentException("Invalid package name: ${target.packageName}"))
                }
                "intent://${target.packageName}#Intent;package=${target.packageName};end"
            }
        }
        return sendFrame(AtvV2Messages.remoteAppLink(uri))
    }

    private suspend fun sendFrame(bytes: ByteArray): Result<Unit> {
        if (!isOpen) return Result.failure(IOException("ATV v2 socket closed"))
        return try {
            val start = clock.nowMs()
            writeMutex.withLock {
                withContext(ioDispatcher) {
                    if (closed.get()) throw IOException("ATV v2 socket closed")
                    output.write(bytes)
                    output.flush()
                }
            }
            onLatencyMs((clock.nowMs() - start).coerceAtLeast(0L))
            Result.success(Unit)
        } catch (e: IOException) {
            if (!closed.getAndSet(true)) {
                pongChannel.close()
                closeSocketQuietly()
                if (disconnectNotified.compareAndSet(false, true)) {
                    onDisconnected(DeckError.Io(e.message ?: "ATV v2 write failed"))
                }
                scope.cancel()
            }
            Result.failure(e)
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        disconnectNotified.set(true)
        pongChannel.close()
        readerJob?.cancel()
        scope.cancel()
        CoroutineScope(ioDispatcher).launch { closeSocketQuietly() }
    }

    private fun closeSocketQuietly() {
        try {
            socket.close()
        } catch (_: IOException) {
        }
    }

    companion object {
        suspend fun connect(
            host: String,
            port: Int,
            identity: TlsIdentity,
            pinnedCertSha256: String,
            config: DeckConfig = DeckConfig(),
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            clock: Clock = SystemClock,
            onVolumeChanged: (VolumeState) -> Unit = {},
            onLatencyMs: (Long) -> Unit = {},
            onDisconnected: (DeckError?) -> Unit = {}
        ): AtvConnectResult = withContext(ioDispatcher) {
            val sslContext = TlsContexts.buildClientSslContext(identity, TrustMode.Pinned(pinnedCertSha256))
            val sock = sslContext.socketFactory.createSocket() as SSLSocket
            try {
                sock.connect(InetSocketAddress(host, port), config.connectTimeoutMs.toInt())
                sock.tcpNoDelay = true
                sock.keepAlive = true
                sock.soTimeout = config.handshakeTimeoutMs.toInt()
                sock.startHandshake()

                val input = BufferedInputStream(sock.getInputStream(), 8 * 1024)
                val output = sock.getOutputStream()

                val deadlineNs = System.nanoTime() + config.handshakeTimeoutMs * 1_000_000L
                fun updateTimeout() {
                    val rem = ((deadlineNs - System.nanoTime()) / 1_000_000L).toInt()
                    if (rem <= 0) throw SocketTimeoutException("ATV v2 handshake deadline exceeded")
                    sock.soTimeout = rem
                }

                // Receive initial RemoteConfigure from TV (replying to any early ping)
                var model: String? = null
                var sawConfigure = false
                while (!sawConfigure) {
                    updateTimeout()
                    val events = AtvV2Messages.parseRemoteMessages(ProtoWriter.readFrame(input))
                    for (ev in events) {
                        when (ev) {
                            is AtvV2Messages.IncomingRemoteEvent.Configure -> {
                                model = ev.model
                                sawConfigure = true
                            }
                            is AtvV2Messages.IncomingRemoteEvent.PingRequest -> {
                                output.write(AtvV2Messages.remotePingResponse(ev.val1))
                                output.flush()
                            }
                            is AtvV2Messages.IncomingRemoteEvent.VolumeUpdate -> onVolumeChanged(ev.volume)
                            is AtvV2Messages.IncomingRemoteEvent.Error ->
                                throw IOException("Remote error ${ev.code}: ${ev.message}")
                            else -> Unit
                        }
                    }
                }

                // Reply with client RemoteConfigure
                output.write(AtvV2Messages.remoteConfigure(model = config.clientName, vendor = "AdbDeck"))
                output.flush()

                // Wait until RemoteSetActive or RemoteStart arrives, handling interleaved pings/volume.
                var handshakeReady = false
                while (!handshakeReady) {
                    updateTimeout()
                    val events = AtvV2Messages.parseRemoteMessages(ProtoWriter.readFrame(input))
                    for (ev in events) {
                        when (ev) {
                            is AtvV2Messages.IncomingRemoteEvent.SetActive -> handshakeReady = true
                            is AtvV2Messages.IncomingRemoteEvent.Started -> if (ev.started) handshakeReady = true
                            is AtvV2Messages.IncomingRemoteEvent.PingRequest -> {
                                output.write(AtvV2Messages.remotePingResponse(ev.val1))
                                output.flush()
                            }
                            is AtvV2Messages.IncomingRemoteEvent.VolumeUpdate -> onVolumeChanged(ev.volume)
                            is AtvV2Messages.IncomingRemoteEvent.Error ->
                                throw IOException("Remote error ${ev.code}: ${ev.message}")
                            else -> Unit
                        }
                    }
                }

                // Activate session
                output.write(AtvV2Messages.remoteSetActive())
                output.flush()

                // Finite read timeout catches silent half-open Wi-Fi drops (TVs ping every ~5 s).
                sock.soTimeout = maxOf(config.heartbeatIntervalMs * 2, MIN_IDLE_TIMEOUT_MS).toInt()
                val client = AtvV2RemoteClient(
                    socket = sock,
                    input = input,
                    output = output,
                    ioDispatcher = ioDispatcher,
                    clock = clock,
                    onVolumeChanged = onVolumeChanged,
                    onLatencyMs = onLatencyMs,
                    onDisconnected = onDisconnected
                )
                client.startReader()
                AtvConnectResult.Connected(client = client, deviceModel = model)
            } catch (e: CancellationException) {
                closeQuietly(sock)
                throw e
            } catch (_: ConnectException) {
                closeQuietly(sock)
                AtvConnectResult.Failed(DeckError.ConnectionRefused(host, port))
            } catch (_: SocketTimeoutException) {
                closeQuietly(sock)
                AtvConnectResult.Failed(DeckError.Timeout("ATV v2 connect", config.handshakeTimeoutMs))
            } catch (e: SSLHandshakeException) {
                closeQuietly(sock)
                val certError = generateSequence<Throwable>(e) { it.cause }
                    .firstOrNull { it is CertificateException }
                if (certError != null) {
                    AtvConnectResult.Failed(
                        DeckError.CertificateMismatch(pinnedCertSha256, certError.message ?: "mismatch")
                    )
                } else {
                    AtvConnectResult.Failed(DeckError.Io(e.message ?: "ATV v2 TLS handshake failed"))
                }
            } catch (e: IOException) {
                closeQuietly(sock)
                AtvConnectResult.Failed(DeckError.Io(e.message ?: "ATV v2 connect I/O error"))
            } catch (e: Exception) {
                closeQuietly(sock)
                AtvConnectResult.Failed(DeckError.ProtocolError(e.message ?: "ATV v2 connect error"))
            }
        }

        private const val LONG_PRESS_HOLD_MS = 550L
        private const val MIN_IDLE_TIMEOUT_MS = 30_000L
        private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z0-9._-]+$")

        private fun closeQuietly(sock: SSLSocket) {
            try {
                sock.close()
            } catch (_: IOException) {
            }
        }
    }
}

package com.adbdeck.adb

import com.adbdeck.core.model.DeckConfig
import com.adbdeck.core.model.DeckError
import com.adbdeck.core.model.DeviceCapabilities
import com.adbdeck.core.model.KeyInput
import com.adbdeck.core.model.LaunchTarget
import com.adbdeck.core.model.PressMode
import com.adbdeck.core.model.RemoteKey
import com.adbdeck.core.ports.Clock
import com.adbdeck.core.ports.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Low-latency per-device command injector.
 *
 * Design rules:
 * - Zero added delay when idle: first key writes immediately.
 * - Smart backlog coalescing: while waiting for `A_OKAY` on an in-flight command,
 *   adjacent coalescible taps merge into one multi-key command when supported.
 * - Zero-overshoot hold/repeat: `keyUp()` cancels the repeat job and immediately
 *   purges un-dispatched repeat items for that keycode from the queue.
 */
class KeyInjector(
    private val connection: AdbConnection,
    private val capabilities: DeviceCapabilities,
    private val scope: CoroutineScope,
    private val config: DeckConfig = DeckConfig(),
    private val clock: Clock = SystemClock,
    private val onLatencyMs: (Long) -> Unit = {},
    private val onTextCharsSkipped: (Int) -> Unit = {},
    private val onWriteFailed: (DeckError) -> Unit = {}
) {
    private sealed interface QueueItem {
        data class KeyTap(
            val code: Int,
            val coalescible: Boolean,
            val isRepeat: Boolean
        ) : QueueItem

        data class KeyDown(val code: Int) : QueueItem
        data class KeyUp(val code: Int) : QueueItem
        data class KeyLongPress(val code: Int) : QueueItem
        data class Text(val text: String, val submit: Boolean) : QueueItem
        data class Launch(val target: LaunchTarget) : QueueItem
        data class RawShell(val commandLine: String) : QueueItem
    }

    private sealed interface DequeueResult {
        data object Empty : DequeueResult
        data object Skip : DequeueResult
        data class ShellCommand(val line: String) : DequeueResult
        data class AgentCommand(val lines: List<String>, val sourceItem: QueueItem? = null) : DequeueResult
        data class ExecCommand(val command: String) : DequeueResult
    }

    private val closed = AtomicBoolean(false)
    private val queueMutex = Mutex()
    private val queue = ArrayDeque<QueueItem>()
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    private val repeatJobs = ConcurrentHashMap<Int, Job>()

    private val consumerJob: Job = scope.launch {
        runConsumerLoop()
    }

    suspend fun enqueueKey(input: KeyInput, mode: PressMode = PressMode.TAP): Boolean {
        val coalescible = input is KeyInput.Standard && input.key.isCoalescible
        val item = when (mode) {
            PressMode.TAP -> QueueItem.KeyTap(
                code = input.code,
                coalescible = coalescible,
                isRepeat = false
            )
            PressMode.LONG_PRESS -> QueueItem.KeyLongPress(code = input.code)
        }
        return enqueue(item)
    }

    suspend fun keyDown(input: KeyInput): Boolean {
        repeatJobs.remove(input.code)?.cancel()
        val coalescible = input is KeyInput.Standard && input.key.isCoalescible
        val repeatable = input is KeyInput.Standard && input.key.isRepeatable
        val accepted = if (connection.isInputAgentActive) {
            enqueue(QueueItem.KeyDown(code = input.code))
        } else {
            enqueue(QueueItem.KeyTap(code = input.code, coalescible = coalescible, isRepeat = false))
        }
        if (!accepted || !repeatable) return accepted

        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(config.repeatInitialDelayMs)
            while (isActive && !closed.get()) {
                enqueueIfRepeatNotBacklogged(
                    QueueItem.KeyTap(
                        code = input.code,
                        coalescible = coalescible,
                        isRepeat = true
                    )
                )
                delay(config.repeatIntervalMs)
            }
        }
        if (closed.get()) {
            job.cancel()
            return false
        }
        repeatJobs.put(input.code, job)?.cancel()
        if (closed.get()) {
            repeatJobs.remove(input.code, job)
            job.cancel()
            return false
        }
        job.start()
        return true
    }

    suspend fun keyUp(input: KeyInput): Boolean {
        repeatJobs.remove(input.code)?.cancel()
        val useAgent = connection.isInputAgentActive
        val accepted = queueMutex.withLock {
            queue.removeAll { it is QueueItem.KeyTap && it.isRepeat && it.code == input.code }
            if (useAgent && !closed.get()) {
                if (queue.size < MAX_QUEUE_SIZE) queue.addLast(QueueItem.KeyUp(code = input.code))
                !closed.get()
            } else {
                !closed.get()
            }
        }
        if (useAgent && accepted) wakeSignal.trySend(Unit)
        return accepted
    }

    suspend fun enqueueText(text: String, submit: Boolean = false): Boolean {
        if (text.isEmpty() && !submit) return true
        return enqueue(QueueItem.Text(text = text, submit = submit))
    }

    suspend fun enqueueLaunch(target: LaunchTarget): Boolean =
        enqueue(QueueItem.Launch(target = target))

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        repeatJobs.values.forEach { it.cancel() }
        repeatJobs.clear()
        consumerJob.cancel()
        wakeSignal.close()
    }

    private suspend fun enqueue(item: QueueItem): Boolean {
        val added = queueMutex.withLock {
            if (closed.get() || queue.size >= MAX_QUEUE_SIZE) return@withLock false
            queue.addLast(item)
            true
        }
        if (added) wakeSignal.trySend(Unit)
        return added
    }

    private suspend fun enqueueIfRepeatNotBacklogged(item: QueueItem.KeyTap) {
        val active = currentCoroutineContext().isActive
        var added = false
        queueMutex.withLock {
            if (!active || closed.get() || repeatJobs[item.code] == null || queue.size >= MAX_QUEUE_SIZE) {
                return@withLock
            }
            val alreadyPending = queue.any { it is QueueItem.KeyTap && it.isRepeat && it.code == item.code }
            if (!alreadyPending) {
                queue.addLast(item)
                added = true
            }
        }
        if (added) wakeSignal.trySend(Unit)
    }

    private suspend fun runConsumerLoop() {
        for (signal in wakeSignal) {
            while (connection.isOpen && !closed.get()) {
                when (val next = dequeueNextCommand()) {
                    DequeueResult.Empty -> break
                    DequeueResult.Skip -> continue
                    is DequeueResult.AgentCommand -> {
                        val startMs = clock.nowMs()
                        var result: Result<Unit> = Result.success(Unit)
                        var failedIndex = -1
                        for ((idx, line) in next.lines.withIndex()) {
                            result = connection.writeAgentLine(line)
                            if (result.isFailure) {
                                failedIndex = idx
                                break
                            }
                        }
                        val elapsedMs = (clock.nowMs() - startMs).coerceAtLeast(0L)
                        if (result.isSuccess) {
                            if (!closed.get()) onLatencyMs(elapsedMs)
                        } else if (connection.isOpen && !closed.get()) {
                            // Agent died mid-command: re-run remaining items over fallback shell stream.
                            val fallback = next.sourceItem
                            if (fallback != null && failedIndex >= 0) {
                                val fallbackItem = if (failedIndex > 0 && fallback is QueueItem.Text && fallback.submit) {
                                    QueueItem.KeyTap(RemoteKey.ENTER.code, coalescible = false, isRepeat = false)
                                } else {
                                    fallback
                                }
                                queueMutex.withLock {
                                    if (!closed.get()) queue.addFirst(fallbackItem)
                                }
                            }
                            continue
                        }
                    }
                    is DequeueResult.ExecCommand -> {
                        val startMs = clock.nowMs()
                        val result = connection.exec(next.command, timeoutMs = config.shellTimeoutMs)
                        val elapsedMs = (clock.nowMs() - startMs).coerceAtLeast(0L)
                        if (result.isSuccess && !closed.get()) {
                            onLatencyMs(elapsedMs)
                        }
                    }
                    is DequeueResult.ShellCommand -> {
                        val startMs = clock.nowMs()
                        val result = connection.writeKeyLine(next.line)
                        val elapsedMs = (clock.nowMs() - startMs).coerceAtLeast(0L)
                        if (result.isSuccess) {
                            if (!closed.get()) onLatencyMs(elapsedMs)
                        } else {
                            if (!closed.get()) {
                                val error = (result.exceptionOrNull() as? AdbDeckException)?.error
                                    ?: DeckError.Io(result.exceptionOrNull()?.message ?: "Write failed")
                                onWriteFailed(error)
                            }
                            return
                        }
                    }
                }
            }
        }
    }

    private suspend fun dequeueNextCommand(): DequeueResult {
        var skippedChars = 0
        val result: DequeueResult
        val useAgent = connection.isInputAgentActive
        queueMutex.withLock {
            val first = queue.removeFirstOrNull() ?: return DequeueResult.Empty
            result = when (first) {
                is QueueItem.KeyDown -> {
                    if (useAgent) DequeueResult.AgentCommand(listOf("D ${first.code}"))
                    else DequeueResult.Skip
                }
                is QueueItem.KeyUp -> {
                    if (useAgent) DequeueResult.AgentCommand(listOf("U ${first.code}"))
                    else DequeueResult.Skip
                }
                is QueueItem.KeyTap -> {
                    if (useAgent) {
                        val cmd = if (first.isRepeat) "R ${first.code}" else "T ${first.code}"
                        DequeueResult.AgentCommand(listOf(cmd), sourceItem = first)
                    } else {
                        val line = if (capabilities.multiKeyEvent && first.coalescible) {
                            val codes = mutableListOf(first.code)
                            while (codes.size < MAX_COALESCED_KEYS) {
                                val next = queue.firstOrNull() as? QueueItem.KeyTap ?: break
                                if (!next.coalescible) break
                                queue.removeFirst()
                                codes.add(next.code)
                            }
                            AdbProtocol.buildKeyEventCommand(
                                useCmdInput = capabilities.cmdInput,
                                keyCodes = codes.toIntArray(),
                                longPress = false
                            )
                        } else {
                            AdbProtocol.buildKeyEventCommand(
                                useCmdInput = capabilities.cmdInput,
                                keyCodes = intArrayOf(first.code),
                                longPress = false
                            )
                        }
                        DequeueResult.ShellCommand(line)
                    }
                }
                is QueueItem.KeyLongPress -> {
                    if (useAgent) {
                        DequeueResult.AgentCommand(listOf("L ${first.code}"), sourceItem = first)
                    } else {
                        val line = AdbProtocol.buildKeyEventCommand(
                            useCmdInput = capabilities.cmdInput,
                            keyCodes = intArrayOf(first.code),
                            longPress = capabilities.longPressFlag
                        )
                        DequeueResult.ShellCommand(line)
                    }
                }
                is QueueItem.Text -> {
                    if (useAgent) {
                        val lines = buildList {
                            if (first.text.isNotEmpty()) {
                                val b64 = AdbCrypto.encodeBase64(first.text.toByteArray(Charsets.UTF_8))
                                add("X $b64")
                            }
                            if (first.submit) add("T ${RemoteKey.ENTER.code}")
                        }
                        if (lines.isEmpty()) DequeueResult.Skip else DequeueResult.AgentCommand(lines, sourceItem = first)
                    } else {
                        val built = AdbProtocol.buildShellTextCommands(
                            text = first.text,
                            useCmdInput = capabilities.cmdInput
                        )
                        skippedChars = built.skippedNonAscii
                        val all = buildList {
                            addAll(built.commands)
                            if (first.submit) {
                                add(
                                    AdbProtocol.buildKeyEventCommand(
                                        useCmdInput = capabilities.cmdInput,
                                        keyCodes = intArrayOf(RemoteKey.ENTER.code)
                                    )
                                )
                            }
                        }
                        if (all.isEmpty()) DequeueResult.Skip else DequeueResult.ShellCommand(all.joinToString(" && "))
                    }
                }
                is QueueItem.Launch -> {
                    val cmd = AdbAppInspector.buildLaunchCommand(first.target)
                    if (useAgent) DequeueResult.ExecCommand(cmd) else DequeueResult.ShellCommand(cmd)
                }
                is QueueItem.RawShell -> {
                    if (useAgent) DequeueResult.ExecCommand(first.commandLine)
                    else DequeueResult.ShellCommand(first.commandLine)
                }
            }
        }
        if (skippedChars > 0) {
            onTextCharsSkipped(skippedChars)
        }
        return result
    }

    private companion object {
        const val MAX_COALESCED_KEYS = 8
        const val MAX_QUEUE_SIZE = 256
    }
}

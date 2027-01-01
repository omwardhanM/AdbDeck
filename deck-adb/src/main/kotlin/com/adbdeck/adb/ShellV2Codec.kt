package com.adbdeck.adb

import java.io.ByteArrayOutputStream

/**
 * Framing codec for ADB `shell,v2,raw:` streams.
 * Wire format per frame: `[id: 1 byte][length: 4 bytes LE][payload: length bytes]`.
 */
object ShellV2Codec {
    const val ID_STDOUT: Byte = 1
    const val ID_STDERR: Byte = 2
    const val ID_EXIT: Byte = 3

    const val FRAME_HEADER_SIZE = 5
    internal const val MAX_FRAME_LENGTH = 2 * 1024 * 1024

    fun encodeFrame(id: Byte, payload: ByteArray = ByteArray(0)): ByteArray {
        val out = ByteArray(FRAME_HEADER_SIZE + payload.size)
        out[0] = id
        val len = payload.size
        out[1] = (len and 0xFF).toByte()
        out[2] = ((len ushr 8) and 0xFF).toByte()
        out[3] = ((len ushr 16) and 0xFF).toByte()
        out[4] = ((len ushr 24) and 0xFF).toByte()
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, out, FRAME_HEADER_SIZE, payload.size)
        }
        return out
    }
}

sealed interface ShellV2Event {
    data class Stdout(val bytes: ByteArray) : ShellV2Event {
        override fun equals(other: Any?): Boolean = this === other || (other is Stdout && bytes.contentEquals(other.bytes))
        override fun hashCode(): Int = bytes.contentHashCode()
    }
    data class Stderr(val bytes: ByteArray) : ShellV2Event {
        override fun equals(other: Any?): Boolean = this === other || (other is Stderr && bytes.contentEquals(other.bytes))
        override fun hashCode(): Int = bytes.contentHashCode()
    }
    data class Exit(val code: Int) : ShellV2Event
    data class Unknown(val id: Byte, val bytes: ByteArray) : ShellV2Event {
        override fun equals(other: Any?): Boolean = this === other || (other is Unknown && id == other.id && bytes.contentEquals(other.bytes))
        override fun hashCode(): Int = 31 * id + bytes.contentHashCode()
    }
}

/**
 * Incremental decoder handling frames split across multiple `A_WRTE` packets or
 * multiple frames coalesced inside a single `A_WRTE` packet.
 */
class ShellV2Decoder {
    private val header = ByteArray(ShellV2Codec.FRAME_HEADER_SIZE)
    private var headerFilled = 0
    private var currentId: Byte = 0
    private var currentLength = 0
    private var payloadFilled = 0
    private var payloadBuf = ByteArray(0)

    fun feed(chunk: ByteArray, onEvent: (ShellV2Event) -> Unit) {
        var offset = 0
        while (offset < chunk.size) {
            if (headerFilled < ShellV2Codec.FRAME_HEADER_SIZE) {
                val need = ShellV2Codec.FRAME_HEADER_SIZE - headerFilled
                val copy = minOf(need, chunk.size - offset)
                System.arraycopy(chunk, offset, header, headerFilled, copy)
                headerFilled += copy
                offset += copy
                if (headerFilled < ShellV2Codec.FRAME_HEADER_SIZE) return

                currentId = header[0]
                currentLength = (header[1].toInt() and 0xFF) or
                    ((header[2].toInt() and 0xFF) shl 8) or
                    ((header[3].toInt() and 0xFF) shl 16) or
                    ((header[4].toInt() and 0xFF) shl 24)
                if (currentLength < 0 || currentLength > ShellV2Codec.MAX_FRAME_LENGTH) {
                    throw IllegalStateException("Invalid shell_v2 frame length: $currentLength")
                }
                payloadFilled = 0
                payloadBuf = if (currentLength > 0) ByteArray(currentLength) else ByteArray(0)
                if (currentLength == 0) {
                    emit(currentId, payloadBuf, onEvent)
                    headerFilled = 0
                }
            } else {
                val need = currentLength - payloadFilled
                val copy = minOf(need, chunk.size - offset)
                System.arraycopy(chunk, offset, payloadBuf, payloadFilled, copy)
                payloadFilled += copy
                offset += copy
                if (payloadFilled == currentLength) {
                    emit(currentId, payloadBuf, onEvent)
                    headerFilled = 0
                    payloadBuf = ByteArray(0)
                }
            }
        }
    }

    private fun emit(id: Byte, payload: ByteArray, onEvent: (ShellV2Event) -> Unit) {
        when (id) {
            ShellV2Codec.ID_STDOUT -> onEvent(ShellV2Event.Stdout(payload))
            ShellV2Codec.ID_STDERR -> onEvent(ShellV2Event.Stderr(payload))
            ShellV2Codec.ID_EXIT -> {
                val code = if (payload.isNotEmpty()) payload[0].toInt() and 0xFF else 0
                onEvent(ShellV2Event.Exit(code))
            }
            else -> onEvent(ShellV2Event.Unknown(id, payload))
        }
    }
}

class BoundedByteCollector(private val maxBytes: Int) {
    private val out = ByteArrayOutputStream()
    var truncated: Boolean = false
        private set

    fun append(bytes: ByteArray) {
        val remaining = maxBytes - out.size()
        if (remaining <= 0) {
            if (bytes.isNotEmpty()) truncated = true
            return
        }
        val toWrite = minOf(remaining, bytes.size)
        out.write(bytes, 0, toWrite)
        if (toWrite < bytes.size) truncated = true
    }

    fun toUtf8String(normalizeCrlf: Boolean = false): String {
        val raw = out.toString(Charsets.UTF_8.name())
        return if (normalizeCrlf) raw.replace("\r\n", "\n") else raw
    }
}

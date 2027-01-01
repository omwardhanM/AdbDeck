package com.adbdeck.adb

import java.io.EOFException
import java.io.IOException
import java.io.InputStream

data class AdbPacket(
    val command: Int,
    val arg0: Int,
    val arg1: Int,
    val payload: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdbPacket) return false
        return command == other.command &&
            arg0 == other.arg0 &&
            arg1 == other.arg1 &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = command
        result = 31 * result + arg0
        result = 31 * result + arg1
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

data class AdbBanner(
    val type: String,
    val props: Map<String, String>,
    val features: Set<String>
) {
    val model: String?
        get() = props["ro.product.model"]?.takeIf { it.isNotBlank() }
            ?: props["ro.product.device"]?.takeIf { it.isNotBlank() }

    val device: String?
        get() = props["ro.product.device"]?.takeIf { it.isNotBlank() }

    val productName: String?
        get() = props["ro.product.name"]?.takeIf { it.isNotBlank() }

    val supportsShellV2: Boolean
        get() = features.contains("shell_v2")
}

data class ShellTextResult(
    val commands: List<String>,
    val skippedNonAscii: Int
)

object AdbProtocol {
    const val A_CNXN = 0x4e584e43
    const val A_OPEN = 0x4e45504f
    const val A_OKAY = 0x59414b4f
    const val A_CLSE = 0x45534c43
    const val A_WRTE = 0x45545257
    const val A_AUTH = 0x48545541
    const val A_STLS = 0x534c5453

    const val ADB_AUTH_TOKEN = 1
    const val ADB_AUTH_SIGNATURE = 2
    const val ADB_AUTH_RSAPUBLICKEY = 3

    const val CONNECT_VERSION = 0x01000001
    const val CONNECT_MAXDATA = 256 * 1024
    const val HEADER_SIZE = 24
    private const val MAX_PAYLOAD_BYTES = 4 * 1024 * 1024

    val CONNECT_PAYLOAD: ByteArray = "host::features=shell_v2,cmd\u0000".toByteArray(Charsets.UTF_8)

    fun checksum(payload: ByteArray): Int {
        var sum = 0
        for (b in payload) {
            sum += b.toInt() and 0xFF
        }
        return sum
    }

    fun encodePacket(
        command: Int,
        arg0: Int,
        arg1: Int,
        payload: ByteArray = ByteArray(0)
    ): ByteArray {
        val out = ByteArray(HEADER_SIZE + payload.size)
        fillHeader(out, command, arg0, arg1, payload)
        if (payload.isNotEmpty()) {
            System.arraycopy(payload, 0, out, HEADER_SIZE, payload.size)
        }
        return out
    }

    fun fillHeader(
        dest: ByteArray,
        command: Int,
        arg0: Int,
        arg1: Int,
        payload: ByteArray
    ) {
        require(dest.size >= HEADER_SIZE) { "Header buffer must be at least $HEADER_SIZE bytes" }
        writeIntLe(dest, 0, command)
        writeIntLe(dest, 4, arg0)
        writeIntLe(dest, 8, arg1)
        writeIntLe(dest, 12, payload.size)
        writeIntLe(dest, 16, checksum(payload))
        writeIntLe(dest, 20, command.inv())
    }

    @Throws(IOException::class)
    fun readPacket(input: InputStream, headerScratch: ByteArray = ByteArray(HEADER_SIZE)): AdbPacket {
        require(headerScratch.size >= HEADER_SIZE) { "Header scratch must be at least $HEADER_SIZE bytes" }
        readFully(input, headerScratch, HEADER_SIZE)
        val command = readIntLe(headerScratch, 0)
        val arg0 = readIntLe(headerScratch, 4)
        val arg1 = readIntLe(headerScratch, 8)
        val length = readIntLe(headerScratch, 12)
        val magic = readIntLe(headerScratch, 20)

        if (magic != command.inv()) {
            throw IOException("Invalid ADB packet magic (cmd=0x${command.toUInt().toString(16)})")
        }
        if (length < 0 || length > MAX_PAYLOAD_BYTES) {
            throw IOException("Invalid ADB payload length: $length")
        }

        val payload = if (length > 0) {
            ByteArray(length).also { readFully(input, it, length) }
        } else {
            ByteArray(0)
        }
        return AdbPacket(command = command, arg0 = arg0, arg1 = arg1, payload = payload)
    }

    private fun writeIntLe(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dest[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dest[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun readIntLe(src: ByteArray, offset: Int): Int =
        (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)

    @Throws(IOException::class)
    private fun readFully(input: InputStream, dest: ByteArray, size: Int) {
        var offset = 0
        while (offset < size) {
            val read = input.read(dest, offset, size - offset)
            if (read < 0) {
                throw EOFException("ADB stream closed while reading $size bytes (got $offset)")
            }
            offset += read
        }
    }

    fun parseBanner(bannerBytes: ByteArray): AdbBanner {
        val raw = bannerBytes.toString(Charsets.UTF_8).substringBefore('\u0000').trimEnd(' ')
        val type = raw.substringBefore("::", raw)
        val propsPart = raw.substringAfter("::", "")
        if (propsPart.isEmpty()) {
            return AdbBanner(type = type, props = emptyMap(), features = emptySet())
        }
        val props = linkedMapOf<String, String>()
        val features = linkedSetOf<String>()
        propsPart.split(';').forEach { entry ->
            val idx = entry.indexOf('=')
            if (idx > 0) {
                val key = entry.substring(0, idx).trim()
                val value = entry.substring(idx + 1).trim()
                if (key == "features") {
                    value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach(features::add)
                } else {
                    props[key] = value
                }
            }
        }
        return AdbBanner(type = type, props = props, features = features)
    }

    fun escapeShellArg(value: String): String {
        require('\u0000' !in value) { "Shell argument cannot contain NUL byte" }
        return "'" + value.replace("'", "'\\''") + "'"
    }

    fun buildKeyEventCommand(
        useCmdInput: Boolean,
        keyCodes: IntArray,
        longPress: Boolean = false
    ): String {
        require(keyCodes.isNotEmpty()) { "At least one keycode is required" }
        val prefix = if (useCmdInput) "cmd input keyevent" else "input keyevent"
        val sb = StringBuilder(prefix.length + 12 + keyCodes.size * 4)
        sb.append(prefix)
        if (longPress) {
            sb.append(" --longpress")
        }
        for (code in keyCodes) {
            require(code > 0) { "Keycode must be positive, got $code" }
            sb.append(' ').append(code)
        }
        return sb.toString()
    }

    /**
     * Converts text into POSIX-escaped `input text` chunks plus explicit `keyevent`
     * commands for space (62), newline (66), and tab (61). Non-ASCII characters are
     * skipped because Android's `input text` only supports ASCII safely.
     */
    fun buildShellTextCommands(text: String, useCmdInput: Boolean = false): ShellTextResult {
        if (text.isEmpty()) return ShellTextResult(emptyList(), 0)
        val inputPrefix = if (useCmdInput) "cmd input" else "input"
        val commands = mutableListOf<String>()
        val chunk = StringBuilder()
        var skipped = 0

        fun flush() {
            if (chunk.isNotEmpty()) {
                commands.add("$inputPrefix text ${escapeShellArg(chunk.toString())}")
                chunk.clear()
            }
        }

        var idx = 0
        while (idx < text.length) {
            val ch = text[idx]
            when {
                ch == ' ' -> {
                    flush()
                    commands.add("$inputPrefix keyevent 62")
                }
                ch == '\r' -> {
                    flush()
                    commands.add("$inputPrefix keyevent 66")
                    if (idx + 1 < text.length && text[idx + 1] == '\n') idx++
                }
                ch == '\n' -> {
                    flush()
                    commands.add("$inputPrefix keyevent 66")
                }
                ch == '\t' -> {
                    flush()
                    commands.add("$inputPrefix keyevent 61")
                }
                ch.code in 0x21..0x7E -> chunk.append(ch)
                else -> skipped++
            }
            idx++
        }
        flush()
        return ShellTextResult(commands = commands, skippedNonAscii = skipped)
    }
}

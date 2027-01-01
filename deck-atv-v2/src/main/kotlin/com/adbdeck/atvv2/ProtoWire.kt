package com.adbdeck.atvv2

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream

/**
 * Minimal zero-dependency protobuf wire encoder/decoder + varint stream framing
 * for the Android TV Remote v2 protocol.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream(64)

    fun writeVarintField(fieldNumber: Int, value: Int) {
        if (value == 0) return
        writeTag(fieldNumber, WIRE_VARINT)
        writeRawVarint64(value.toLong())
    }

    fun writeVarintFieldAlways(fieldNumber: Int, value: Int) {
        writeTag(fieldNumber, WIRE_VARINT)
        writeRawVarint64(value.toLong())
    }

    fun writeBoolField(fieldNumber: Int, value: Boolean) {
        if (!value) return
        writeTag(fieldNumber, WIRE_VARINT)
        out.write(1)
    }

    fun writeStringField(fieldNumber: Int, value: String) {
        if (value.isEmpty()) return
        writeBytesField(fieldNumber, value.toByteArray(Charsets.UTF_8))
    }

    fun writeBytesField(fieldNumber: Int, value: ByteArray) {
        writeTag(fieldNumber, WIRE_LEN_DELIMITED)
        writeRawVarint32(value.size)
        out.write(value)
    }

    fun writeMessageField(fieldNumber: Int, block: ProtoWriter.() -> Unit) {
        val nested = ProtoWriter().apply(block).toByteArray()
        writeBytesField(fieldNumber, nested)
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun writeTag(fieldNumber: Int, wireType: Int) {
        writeRawVarint32((fieldNumber shl 3) or wireType)
    }

    private fun writeRawVarint32(value: Int) {
        var v = value
        while (true) {
            if ((v and 0x7F.inv()) == 0) {
                out.write(v)
                return
            }
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
    }

    private fun writeRawVarint64(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
    }

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_64BIT = 1
        const val WIRE_LEN_DELIMITED = 2
        const val WIRE_32BIT = 5

        fun frame(payload: ByteArray): ByteArray {
            val writer = ProtoWriter()
            writer.writeRawVarint32(payload.size)
            writer.out.write(payload)
            return writer.toByteArray()
        }

        fun readFrame(input: InputStream, maxFrameBytes: Int = 1024 * 1024): ByteArray {
            val length = readVarint(input) ?: throw EOFException("Stream closed while reading frame length")
            if (length < 0 || length > maxFrameBytes) {
                throw IOException("Invalid ATV v2 frame length: $length")
            }
            val buf = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = input.read(buf, offset, length - offset)
                if (read < 0) throw EOFException("Stream closed while reading frame ($offset/$length)")
                offset += read
            }
            return buf
        }

        private fun readVarint(input: InputStream): Int? {
            var result = 0
            var shift = 0
            while (true) {
                val b = input.read()
                if (b < 0) return if (shift == 0) null else throw EOFException("Truncated varint")
                if (shift == 28 && (b and 0x70) != 0) {
                    throw IOException("Malformed varint (>32 bits)")
                }
                result = result or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
                if (shift >= 35) throw IOException("Malformed varint (>5 bytes)")
            }
        }
    }
}

class ProtoReader(private val data: ByteArray) {
    private var pos = 0

    fun hasNext(): Boolean = pos < data.size

    /** Returns `(fieldNumber, wireType)` or null at EOF. */
    fun readTag(): Long? {
        if (pos >= data.size) return null
        return readVarint()
    }

    fun fieldNumber(tag: Long): Int = (tag ushr 3).toInt()
    fun wireType(tag: Long): Int = (tag and 0x07L).toInt()

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (pos < data.size) {
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
            if (shift >= 70) throw IOException("Malformed protobuf varint")
        }
        throw EOFException("Truncated protobuf varint")
    }

    fun readBytes(): ByteArray {
        val lenLong = readVarint()
        if (lenLong < 0L || lenLong > (data.size - pos).toLong()) {
            throw IOException("Invalid length-delimited field length: $lenLong")
        }
        val len = lenLong.toInt()
        return data.copyOfRange(pos, pos + len).also { pos += len }
    }

    fun readString(): String = readBytes().toString(Charsets.UTF_8)

    fun skipField(wireType: Int) {
        when (wireType) {
            ProtoWriter.WIRE_VARINT -> readVarint()
            ProtoWriter.WIRE_64BIT -> {
                if (data.size - pos < 8) throw EOFException("Truncated 64-bit field")
                pos += 8
            }
            ProtoWriter.WIRE_LEN_DELIMITED -> {
                val lenLong = readVarint()
                if (lenLong < 0L || lenLong > (data.size - pos).toLong()) {
                    throw IOException("Invalid length-delimited field length: $lenLong")
                }
                pos += lenLong.toInt()
            }
            ProtoWriter.WIRE_32BIT -> {
                if (data.size - pos < 4) throw EOFException("Truncated 32-bit field")
                pos += 4
            }
            else -> throw IOException("Unsupported protobuf wire type: $wireType")
        }
    }
}

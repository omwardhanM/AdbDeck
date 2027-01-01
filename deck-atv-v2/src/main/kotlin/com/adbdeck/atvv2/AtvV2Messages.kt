package com.adbdeck.atvv2

import com.adbdeck.core.model.VolumeState

/**
 * Exact Android TV Remote v2 protobuf wire builders & parsers.
 */
object AtvV2Messages {
    const val PROTOCOL_VERSION = 2
    const val STATUS_OK = 200
    const val STATUS_BAD_SECRET = 402

    const val ROLE_TYPE_INPUT = 1
    const val ENCODING_TYPE_HEXADECIMAL = 3

    const val DIR_START_LONG = 1
    const val DIR_END_LONG = 2
    const val DIR_SHORT = 3

    const val DEFAULT_ACTIVE_CODE = 622

    // ── Pairing Messages ──────────────────────────────────────────────────────

    fun pairingRequest(clientName: String, serviceName: String = "androidtvremote"): ByteArray {
        val msg = ProtoWriter().apply {
            writeVarintField(1, PROTOCOL_VERSION)
            writeVarintField(2, STATUS_OK)
            writeMessageField(10) {
                writeStringField(1, serviceName)
                writeStringField(2, clientName)
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    fun pairingOption(symbolLength: Int = 6): ByteArray {
        val msg = ProtoWriter().apply {
            writeVarintField(1, PROTOCOL_VERSION)
            writeVarintField(2, STATUS_OK)
            writeMessageField(20) {
                writeMessageField(1) {
                    writeVarintField(1, ENCODING_TYPE_HEXADECIMAL)
                    writeVarintField(2, symbolLength)
                }
                writeVarintField(3, ROLE_TYPE_INPUT)
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    fun pairingConfiguration(symbolLength: Int = 6): ByteArray {
        val msg = ProtoWriter().apply {
            writeVarintField(1, PROTOCOL_VERSION)
            writeVarintField(2, STATUS_OK)
            writeMessageField(30) {
                writeMessageField(1) {
                    writeVarintField(1, ENCODING_TYPE_HEXADECIMAL)
                    writeVarintField(2, symbolLength)
                }
                writeVarintField(2, ROLE_TYPE_INPUT)
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    fun pairingSecret(secret: ByteArray): ByteArray {
        val msg = ProtoWriter().apply {
            writeVarintField(1, PROTOCOL_VERSION)
            writeVarintField(2, STATUS_OK)
            writeMessageField(40) {
                writeBytesField(1, secret)
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    data class ParsedPairingMessage(
        val protocolVersion: Int = 0,
        val status: Int = 0,
        val serverName: String? = null,
        val hasRequestAck: Boolean = false,
        val hasOptionAck: Boolean = false,
        val hasConfigAck: Boolean = false,
        val hasSecretAck: Boolean = false
    )

    fun parsePairingMessage(bytes: ByteArray): ParsedPairingMessage {
        val reader = ProtoReader(bytes)
        var version = 0
        var status = 0
        var serverName: String? = null
        var hasRequestAck = false
        var hasOptionAck = false
        var hasConfigAck = false
        var hasSecretAck = false

        while (reader.hasNext()) {
            val tag = reader.readTag() ?: break
            val field = reader.fieldNumber(tag)
            val wire = reader.wireType(tag)
            when (field) {
                1 -> if (wire == ProtoWriter.WIRE_VARINT) version = reader.readVarint().toInt() else reader.skipField(wire)
                2 -> if (wire == ProtoWriter.WIRE_VARINT) status = reader.readVarint().toInt() else reader.skipField(wire)
                11 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) {
                    hasRequestAck = true
                    val sub = ProtoReader(reader.readBytes())
                    while (sub.hasNext()) {
                        val st = sub.readTag() ?: break
                        val sw = sub.wireType(st)
                        if (sub.fieldNumber(st) == 1 && sw == ProtoWriter.WIRE_LEN_DELIMITED) serverName = sub.readString()
                        else sub.skipField(sw)
                    }
                } else reader.skipField(wire)
                20 -> {
                    hasOptionAck = true
                    reader.skipField(wire)
                }
                31 -> {
                    hasConfigAck = true
                    reader.skipField(wire)
                }
                41 -> {
                    hasSecretAck = true
                    reader.skipField(wire)
                }
                else -> reader.skipField(wire)
            }
        }
        return ParsedPairingMessage(version, status, serverName, hasRequestAck, hasOptionAck, hasConfigAck, hasSecretAck)
    }

    // ── Remote Messages ───────────────────────────────────────────────────────

    fun remoteConfigure(
        code1: Int = DEFAULT_ACTIVE_CODE,
        model: String = "AdbDeck",
        vendor: String = "AdbDeck"
    ): ByteArray {
        val msg = ProtoWriter().apply {
            writeMessageField(1) {
                writeVarintField(1, code1)
                writeMessageField(2) {
                    writeStringField(1, model)
                    writeStringField(2, vendor)
                    writeVarintField(3, 1)
                    writeStringField(4, "1")
                    writeStringField(5, "androidtv-remote")
                    writeStringField(6, "1.0.0")
                }
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    fun remoteSetActive(code: Int = DEFAULT_ACTIVE_CODE): ByteArray {
        val msg = ProtoWriter().apply {
            writeMessageField(2) {
                writeVarintField(1, code)
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    fun remotePingResponse(val1: Int): ByteArray {
        val msg = ProtoWriter().apply {
            writeMessageField(9) {
                writeVarintFieldAlways(1, val1)
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    fun remoteKeyInject(keyCode: Int, direction: Int): ByteArray {
        val msg = ProtoWriter().apply {
            writeMessageField(10) {
                writeVarintField(1, keyCode)
                writeVarintField(2, direction)
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    fun remoteAppLink(appLink: String): ByteArray {
        val msg = ProtoWriter().apply {
            writeMessageField(90) {
                writeStringField(1, appLink)
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    fun remoteImeText(
        text: String,
        imeCounter: Int,
        fieldCounter: Int
    ): ByteArray {
        val cursor = text.length
        val msg = ProtoWriter().apply {
            writeMessageField(20) {
                writeMessageField(2) {
                    writeVarintFieldAlways(1, fieldCounter)
                    writeStringField(2, text)
                    writeVarintFieldAlways(3, cursor)
                    writeVarintFieldAlways(4, cursor)
                }
            }
            writeMessageField(21) {
                writeVarintFieldAlways(1, imeCounter)
                writeVarintFieldAlways(2, fieldCounter)
                writeMessageField(3) {
                    writeVarintField(2, 1)
                }
            }
        }.toByteArray()
        return ProtoWriter.frame(msg)
    }

    sealed interface IncomingRemoteEvent {
        data class Configure(val model: String? = null) : IncomingRemoteEvent
        data class SetActive(val active: Int) : IncomingRemoteEvent
        data class PingRequest(val val1: Int) : IncomingRemoteEvent
        data class VolumeUpdate(val volume: VolumeState) : IncomingRemoteEvent
        data class ImeFieldSync(val imeCounter: Int?, val fieldCounter: Int?, val text: String?) : IncomingRemoteEvent
        data class Started(val started: Boolean) : IncomingRemoteEvent
        data class Error(val code: Int, val message: String) : IncomingRemoteEvent
    }

    /**
     * Parses every recognized field in a `RemoteMessage` frame so combined frames
     * (e.g. `remote_ime_key_inject` + `remote_ime_batch_edit`) never drop events.
     */
    fun parseRemoteMessages(bytes: ByteArray): List<IncomingRemoteEvent> {
        val reader = ProtoReader(bytes)
        val events = mutableListOf<IncomingRemoteEvent>()
        while (reader.hasNext()) {
            val tag = reader.readTag() ?: break
            val field = reader.fieldNumber(tag)
            val wire = reader.wireType(tag)
            when (field) {
                1 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) events.add(parseConfigure(reader.readBytes())) else reader.skipField(wire)
                2 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) events.add(parseSetActive(reader.readBytes())) else reader.skipField(wire)
                3 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) events.add(parseError(reader.readBytes())) else reader.skipField(wire)
                8 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) events.add(parsePingRequest(reader.readBytes())) else reader.skipField(wire)
                20, 22 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) events.add(parseImeContainer(reader.readBytes(), fieldNumberOfStatus = 2)) else reader.skipField(wire)
                21 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) events.add(parseImeBatchEdit(reader.readBytes())) else reader.skipField(wire)
                40 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) events.add(parseStart(reader.readBytes())) else reader.skipField(wire)
                50 -> if (wire == ProtoWriter.WIRE_LEN_DELIMITED) events.add(parseVolume(reader.readBytes())) else reader.skipField(wire)
                else -> reader.skipField(wire)
            }
        }
        return events
    }

    private fun parseSetActive(bytes: ByteArray): IncomingRemoteEvent.SetActive {
        val r = ProtoReader(bytes)
        var active = 0
        while (r.hasNext()) {
            val t = r.readTag() ?: break
            if (r.fieldNumber(t) == 1) active = r.readVarint().toInt()
            else r.skipField(r.wireType(t))
        }
        return IncomingRemoteEvent.SetActive(active)
    }

    private fun parseConfigure(bytes: ByteArray): IncomingRemoteEvent.Configure {
        val r = ProtoReader(bytes)
        var model: String? = null
        while (r.hasNext()) {
            val t = r.readTag() ?: break
            if (r.fieldNumber(t) == 2) {
                val info = ProtoReader(r.readBytes())
                while (info.hasNext()) {
                    val it = info.readTag() ?: break
                    if (info.fieldNumber(it) == 1) model = info.readString()
                    else info.skipField(info.wireType(it))
                }
            } else {
                r.skipField(r.wireType(t))
            }
        }
        return IncomingRemoteEvent.Configure(model)
    }

    private fun parsePingRequest(bytes: ByteArray): IncomingRemoteEvent.PingRequest {
        val r = ProtoReader(bytes)
        var val1 = 0
        while (r.hasNext()) {
            val t = r.readTag() ?: break
            if (r.fieldNumber(t) == 1) val1 = r.readVarint().toInt()
            else r.skipField(r.wireType(t))
        }
        return IncomingRemoteEvent.PingRequest(val1)
    }

    private fun parseVolume(bytes: ByteArray): IncomingRemoteEvent.VolumeUpdate {
        val r = ProtoReader(bytes)
        var max = 100
        var level = 0
        var muted = false
        while (r.hasNext()) {
            val t = r.readTag() ?: break
            when (r.fieldNumber(t)) {
                6 -> max = r.readVarint().toInt()
                7 -> level = r.readVarint().toInt()
                8 -> muted = r.readVarint() != 0L
                else -> r.skipField(r.wireType(t))
            }
        }
        return IncomingRemoteEvent.VolumeUpdate(VolumeState(level = level, maxLevel = max, muted = muted))
    }

    private fun parseImeContainer(bytes: ByteArray, fieldNumberOfStatus: Int): IncomingRemoteEvent.ImeFieldSync {
        val r = ProtoReader(bytes)
        var fieldCounter: Int? = null
        var text: String? = null
        while (r.hasNext()) {
            val t = r.readTag() ?: break
            if (r.fieldNumber(t) == fieldNumberOfStatus) {
                val st = ProtoReader(r.readBytes())
                while (st.hasNext()) {
                    val sTag = st.readTag() ?: break
                    when (st.fieldNumber(sTag)) {
                        1 -> fieldCounter = st.readVarint().toInt()
                        2 -> text = st.readString()
                        else -> st.skipField(st.wireType(sTag))
                    }
                }
            } else {
                r.skipField(r.wireType(t))
            }
        }
        return IncomingRemoteEvent.ImeFieldSync(imeCounter = null, fieldCounter = fieldCounter, text = text)
    }

    private fun parseImeBatchEdit(bytes: ByteArray): IncomingRemoteEvent.ImeFieldSync {
        val r = ProtoReader(bytes)
        var imeCounter: Int? = null
        var fieldCounter: Int? = null
        while (r.hasNext()) {
            val t = r.readTag() ?: break
            when (r.fieldNumber(t)) {
                1 -> imeCounter = r.readVarint().toInt()
                2 -> fieldCounter = r.readVarint().toInt()
                else -> r.skipField(r.wireType(t))
            }
        }
        return IncomingRemoteEvent.ImeFieldSync(imeCounter = imeCounter, fieldCounter = fieldCounter, text = null)
    }

    private fun parseStart(bytes: ByteArray): IncomingRemoteEvent.Started {
        val r = ProtoReader(bytes)
        var started = false
        while (r.hasNext()) {
            val t = r.readTag() ?: break
            if (r.fieldNumber(t) == 1) started = r.readVarint() != 0L
            else r.skipField(r.wireType(t))
        }
        return IncomingRemoteEvent.Started(started)
    }

    private fun parseError(bytes: ByteArray): IncomingRemoteEvent.Error {
        val r = ProtoReader(bytes)
        var code = 0
        var message = ""
        while (r.hasNext()) {
            val t = r.readTag() ?: break
            when (r.fieldNumber(t)) {
                1 -> code = r.readVarint().toInt()
                2 -> message = r.readString()
                else -> r.skipField(r.wireType(t))
            }
        }
        return IncomingRemoteEvent.Error(code, message)
    }
}

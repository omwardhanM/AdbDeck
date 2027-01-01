package com.adbdeck.registry

/**
 * Compact, strict, reflection-free JSON DOM parser & serializer (zero third-party deps).
 * R8-safe and pure-JVM testable.
 */
sealed interface JsonValue {
    data object Null : JsonValue
    data class Bool(val value: Boolean) : JsonValue
    data class Num(val raw: String) : JsonValue {
        fun toIntOrNull(): Int? = raw.toIntOrNull()
        fun toLongOrNull(): Long? = raw.toLongOrNull()
    }
    data class Str(val value: String) : JsonValue
    data class Arr(val items: List<JsonValue>) : JsonValue
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue {
        fun string(key: String): String? = (fields[key] as? Str)?.value
        fun int(key: String): Int? = (fields[key] as? Num)?.toIntOrNull()
        fun long(key: String): Long? = (fields[key] as? Num)?.toLongOrNull()
        fun bool(key: String): Boolean? = (fields[key] as? Bool)?.value
        fun obj(key: String): Obj? = fields[key] as? Obj
        fun arr(key: String): Arr? = fields[key] as? Arr
    }
}

object MinimalJson {
    fun parse(input: String): JsonValue? = try {
        val parser = Parser(input)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.isEof) null else value
    } catch (_: IllegalArgumentException) {
        null
    }

    fun stringify(value: JsonValue): String = StringBuilder(256).also { writeValue(it, value) }.toString()

    fun objOf(vararg pairs: Pair<String, JsonValue>): JsonValue.Obj =
        JsonValue.Obj(linkedMapOf(*pairs))

    fun str(value: String?): JsonValue = if (value == null) JsonValue.Null else JsonValue.Str(value)
    fun num(value: Int): JsonValue = JsonValue.Num(value.toString())
    fun num(value: Long): JsonValue = JsonValue.Num(value.toString())
    fun bool(value: Boolean): JsonValue = JsonValue.Bool(value)

    private fun writeValue(sb: StringBuilder, value: JsonValue) {
        when (value) {
            JsonValue.Null -> sb.append("null")
            is JsonValue.Bool -> sb.append(if (value.value) "true" else "false")
            is JsonValue.Num -> sb.append(value.raw)
            is JsonValue.Str -> writeString(sb, value.value)
            is JsonValue.Arr -> {
                sb.append('[')
                value.items.forEachIndexed { i, item ->
                    if (i > 0) sb.append(',')
                    writeValue(sb, item)
                }
                sb.append(']')
            }
            is JsonValue.Obj -> {
                sb.append('{')
                var first = true
                for ((k, v) in value.fields) {
                    if (!first) sb.append(',')
                    first = false
                    writeString(sb, k)
                    sb.append(':')
                    writeValue(sb, v)
                }
                sb.append('}')
            }
        }
    }

    private fun writeString(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        private var pos = 0
        private var depth = 0
        val isEof: Boolean get() = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && (src[pos] == ' ' || src[pos] == '\t' || src[pos] == '\n' || src[pos] == '\r')) {
                pos++
            }
        }

        fun parseValue(): JsonValue {
            skipWhitespace()
            if (isEof) fail("Unexpected EOF")
            return when (src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> JsonValue.Str(parseString())
                't' -> { consumeLiteral("true"); JsonValue.Bool(true) }
                'f' -> { consumeLiteral("false"); JsonValue.Bool(false) }
                'n' -> { consumeLiteral("null"); JsonValue.Null }
                '-', in '0'..'9' -> parseNumber()
                else -> fail("Unexpected char '${src[pos]}' at $pos")
            }
        }

        private fun parseObject(): JsonValue.Obj {
            if (++depth > MAX_NESTING_DEPTH) fail("JSON nesting depth exceeded")
            pos++ // '{'
            val map = linkedMapOf<String, JsonValue>()
            skipWhitespace()
            if (!isEof && src[pos] == '}') {
                pos++
                depth--
                return JsonValue.Obj(map)
            }
            while (true) {
                skipWhitespace()
                if (isEof || src[pos] != '"') fail("Expected object key at $pos")
                val key = parseString()
                skipWhitespace()
                if (isEof || src[pos] != ':') fail("Expected ':' at $pos")
                pos++
                map[key] = parseValue()
                skipWhitespace()
                if (isEof) fail("Unterminated object")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        depth--
                        return JsonValue.Obj(map)
                    }
                    else -> fail("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(): JsonValue.Arr {
            if (++depth > MAX_NESTING_DEPTH) fail("JSON nesting depth exceeded")
            pos++ // '['
            val list = mutableListOf<JsonValue>()
            skipWhitespace()
            if (!isEof && src[pos] == ']') {
                pos++
                depth--
                return JsonValue.Arr(list)
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                if (isEof) fail("Unterminated array")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        depth--
                        return JsonValue.Arr(list)
                    }
                    else -> fail("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) fail("Unterminated escape")
                        when (val esc = src[pos++]) {
                            '"', '\\', '/' -> sb.append(esc)
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) fail("Incomplete unicode escape")
                                val hex = src.substring(pos, pos + 4)
                                if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                                    fail("Invalid unicode escape: $hex")
                                }
                                pos += 4
                                val code = hex.toInt(16)
                                sb.append(code.toChar())
                            }
                            else -> fail("Invalid escape '\\$esc'")
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) fail("Unescaped control char")
                        sb.append(ch)
                    }
                }
            }
            fail("Unterminated string")
        }

        private fun parseNumber(): JsonValue.Num {
            val start = pos
            if (src[pos] == '-') pos++
            if (isEof) fail("Invalid number")
            if (src[pos] == '0') {
                pos++
            } else if (src[pos] in '1'..'9') {
                while (pos < src.length && src[pos] in '0'..'9') pos++
            } else {
                fail("Invalid number at $pos")
            }
            if (pos < src.length && src[pos] == '.') {
                pos++
                if (isEof || src[pos] !in '0'..'9') fail("Invalid fraction")
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (isEof || src[pos] !in '0'..'9') fail("Invalid exponent")
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            return JsonValue.Num(src.substring(start, pos))
        }

        private fun consumeLiteral(literal: String) {
            if (!src.startsWith(literal, pos)) fail("Expected $literal at $pos")
            pos += literal.length
        }

        private fun fail(message: String): Nothing = throw IllegalArgumentException(message)
    }

    private const val MAX_NESTING_DEPTH = 64
}

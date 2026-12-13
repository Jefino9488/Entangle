package dev.entangle.app.telemetry

/**
 * Dependency-free JSON serializer and parser used across [TelemetryQueue] and
 * [FeedbackEvaluationStore] so queue persistence and exports work identically in both
 * Android runtime and unmocked JVM unit tests.
 */
internal object TelemetryJson {
    fun encode(value: Any?): String = buildString { appendValue(this, value, pretty = false, indent = 0) }

    fun encodePretty(value: Any?): String = buildString { appendValue(this, value, pretty = true, indent = 0) }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(raw: String): Map<String, Any?>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parser = Parser(trimmed)
        return runCatching { parser.parseValue() as? Map<String, Any?> }.getOrNull()
    }

    private fun appendValue(
        out: StringBuilder,
        value: Any?,
        pretty: Boolean,
        indent: Int,
    ) {
        when (value) {
            null -> out.append("null")
            is Boolean -> out.append(if (value) "true" else "false")
            is Number -> {
                val asDouble = value.toDouble()
                out.append(if (asDouble.isFinite()) value.toString() else "0")
            }
            is String -> appendEscaped(out, value)
            is Map<*, *> -> {
                out.append('{')
                val entries = value.entries.toList()
                entries.forEachIndexed { idx, (k, v) ->
                    if (idx > 0) out.append(',')
                    if (pretty) {
                        out.append('\n')
                        out.append("  ".repeat(indent + 1))
                    }
                    appendEscaped(out, k?.toString().orEmpty())
                    out.append(if (pretty) ": " else ":")
                    appendValue(out, v, pretty, indent + 1)
                }
                if (pretty && entries.isNotEmpty()) {
                    out.append('\n')
                    out.append("  ".repeat(indent))
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                val list = value.toList()
                list.forEachIndexed { idx, item ->
                    if (idx > 0) out.append(',')
                    if (pretty) {
                        out.append('\n')
                        out.append("  ".repeat(indent + 1))
                    }
                    appendValue(out, item, pretty, indent + 1)
                }
                if (pretty && list.isNotEmpty()) {
                    out.append('\n')
                    out.append("  ".repeat(indent))
                }
                out.append(']')
            }
            else -> appendEscaped(out, value.toString())
        }
    }

    private fun appendEscaped(
        out: StringBuilder,
        text: String,
    ) {
        out.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\b' -> out.append("\\b")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else ->
                    if (ch.code < 0x20) {
                        out.append("\\u%04x".format(ch.code))
                    } else {
                        out.append(ch)
                    }
            }
        }
        out.append('"')
    }

    private class Parser(
        private val s: String,
    ) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= s.length) error("Unexpected EOF")
            return when (val ch = s[pos]) {
                '{' -> parseObj()
                '[' -> parseArr()
                '"' -> parseStr()
                't' -> expectLiteral("true", true)
                'f' -> expectLiteral("false", false)
                'n' -> expectLiteral("null", null)
                '-', in '0'..'9' -> parseNum()
                else -> error("Unexpected char $ch at $pos")
            }
        }

        private fun parseObj(): Map<String, Any?> {
            pos++ // '{'
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return map
            }
            while (pos < s.length) {
                skipWhitespace()
                val key = parseStr()
                skipWhitespace()
                require(pos < s.length && s[pos] == ':') { "Expected ':' at $pos" }
                pos++
                map[key] = parseValue()
                skipWhitespace()
                if (pos < s.length && s[pos] == '}') {
                    pos++
                    return map
                }
                require(pos < s.length && s[pos] == ',') { "Expected ',' at $pos" }
                pos++
            }
            error("Unterminated object")
        }

        private fun parseArr(): List<Any?> {
            pos++ // '['
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return list
            }
            while (pos < s.length) {
                list.add(parseValue())
                skipWhitespace()
                if (pos < s.length && s[pos] == ']') {
                    pos++
                    return list
                }
                require(pos < s.length && s[pos] == ',') { "Expected ',' at $pos" }
                pos++
            }
            error("Unterminated array")
        }

        private fun parseStr(): String {
            require(s[pos] == '"') { "Expected '\"' at $pos" }
            pos++
            val sb = StringBuilder()
            while (pos < s.length) {
                val ch = s[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') {
                    val esc = s[pos++]
                    when (esc) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            val hex = s.substring(pos, pos + 4)
                            pos += 4
                            sb.append(hex.toInt(16).toChar())
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            error("Unterminated string")
        }

        private fun parseNum(): Number {
            val start = pos
            while (pos < s.length && s[pos] in "-+0123456789.eE") pos++
            val token = s.substring(start, pos)
            return if ('.' in token || 'e' in token || 'E' in token) token.toDouble() else token.toLong()
        }

        private fun expectLiteral(
            literal: String,
            value: Any?,
        ): Any? {
            require(s.startsWith(literal, pos)) { "Expected $literal at $pos" }
            pos += literal.length
            return value
        }

        private fun skipWhitespace() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }
    }
}

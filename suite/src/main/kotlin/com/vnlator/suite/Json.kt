package com.vnlator.suite

/**
 * A small strict JSON reader and writer in plain Kotlin (org.json is not there on a plain JVM). Objects become
 * Map<String, Any?>, arrays List<Any?>, numbers Long or Double. [parse] limits depth and element count, because
 * the text may come from the public data branch.
 */
object Json {
    private const val MAX_DEPTH = 32
    private const val MAX_VALUES = 200_000

    class Error(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val reader = Reader(text)
        val value = reader.value(0)
        reader.space()
        if (reader.at < text.length) throw Error("text after the value")
        return value
    }

    fun write(value: Any?, indent: Boolean = false): String = StringBuilder().also { write(it, value, if (indent) 0 else -1) }.toString()

    private fun write(out: StringBuilder, value: Any?, level: Int) {
        fun line(n: Int) { if (n >= 0) { out.append('\n'); repeat(n) { out.append(' ') } } }
        val next = if (level < 0) -1 else level + 1
        when (value) {
            null -> out.append("null")
            is Boolean, is Int, is Long -> out.append(value.toString())
            is Float -> write(out, value.toDouble(), level)
            is Double -> out.append(if (value.isNaN() || value.isInfinite()) "0" else
                if (value == Math.floor(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString())
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) out.append(',')
                    first = false
                    line(next); string(out, k.toString()); out.append(':'); write(out, v, next)
                }
                if (!first) line(level)
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (v in value) {
                    if (!first) out.append(',')
                    first = false
                    line(next); write(out, v, next)
                }
                if (!first) line(level)
                out.append(']')
            }
            else -> string(out, value.toString())
        }
    }

    private fun string(out: StringBuilder, s: String) {
        out.append('"')
        for (c in s) when (c) {
            '"' -> out.append("\\\"")
            '\\' -> out.append("\\\\")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
        }
        out.append('"')
    }

    private class Reader(val s: String) {
        var at = 0
        var count = 0

        fun space() { while (at < s.length && (s[at] == ' ' || s[at] == '\n' || s[at] == '\r' || s[at] == '\t' || s[at] == '\uFEFF')) at++ }

        private fun expect(c: Char) {
            space()
            if (at >= s.length || s[at] != c) throw Error("expected $c at $at")
            at++
        }

        private fun next(c: Char): Boolean {
            space()
            if (at < s.length && s[at] == c) { at++; return true }
            return false
        }

        fun value(depth: Int): Any? {
            if (depth > MAX_DEPTH || ++count > MAX_VALUES) throw Error("too large")
            space()
            if (at >= s.length) throw Error("unexpected end")
            return when (s[at]) {
                '{' -> {
                    at++
                    val map = LinkedHashMap<String, Any?>()
                    if (!next('}')) {
                        do {
                            space()
                            val key = string()
                            expect(':')
                            map[key] = value(depth + 1)
                        } while (next(','))
                        expect('}')
                    }
                    map
                }
                '[' -> {
                    at++
                    val list = ArrayList<Any?>()
                    if (!next(']')) {
                        do list.add(value(depth + 1)) while (next(','))
                        expect(']')
                    }
                    list
                }
                '"' -> string()
                else -> literal()
            }
        }

        private fun string(): String {
            if (at >= s.length || s[at] != '"') throw Error("expected a string at $at")
            at++
            val out = StringBuilder()
            while (true) {
                if (at >= s.length) throw Error("open string")
                val c = s[at++]
                if (c == '"') return out.toString()
                if (c != '\\') { out.append(c); continue }
                if (at >= s.length) throw Error("open escape")
                when (val e = s[at++]) {
                    '"', '\\', '/' -> out.append(e)
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    'u' -> {
                        val code = if (at + 4 <= s.length) s.substring(at, at + 4).toIntOrNull(16) else null
                        out.append((code ?: throw Error("bad escape")).toChar())
                        at += 4
                    }
                    else -> throw Error("bad escape")
                }
            }
        }

        private fun literal(): Any? {
            val start = at
            while (at < s.length && (s[at].isLetterOrDigit() || s[at] == '-' || s[at] == '+' || s[at] == '.')) at++
            return when (val word = s.substring(start, at)) {
                "true" -> true
                "false" -> false
                "null" -> null
                else -> word.toLongOrNull() ?: word.toDoubleOrNull()?.takeIf { !it.isNaN() && !it.isInfinite() }
                    ?: throw Error("unexpected '${word.take(20)}' at $start")
            }
        }
    }
}

/* Readers for parsed values: a wrong type gives the default, strings are cut and stripped of control characters. */
internal fun Map<*, *>.str(key: String, max: Int = 200): String = cleanText(this[key] as? String ?: "", max)
internal fun Map<*, *>.num(key: String): Double = (this[key] as? Number)?.toDouble() ?: 0.0
internal fun Map<*, *>.int(key: String): Int = num(key).coerceIn(-1e9, 1e9).toInt()
internal fun Map<*, *>.long(key: String): Long = (this[key] as? Number)?.toLong() ?: 0L
internal fun Map<*, *>.maps(key: String, max: Int = 500): List<Map<*, *>> =
    (this[key] as? List<*>).orEmpty().asSequence().filterIsInstance<Map<*, *>>().take(max).toList()
internal fun Map<*, *>.strings(key: String, max: Int = 50, length: Int = 200): List<String> =
    (this[key] as? List<*>).orEmpty().asSequence().filterIsInstance<String>().take(max).map { cleanText(it, length) }.toList()

/** One line of plain text: no control or direction-override characters. */
internal fun cleanText(s: String, max: Int): String {
    val out = StringBuilder()
    for (c in s) {
        if (out.length >= max) break
        out.append(if (c.isISOControl()) ' ' else if (c in '\u202A'..'\u202E' || c in '\u2066'..'\u2069') continue else c)
    }
    return out.toString().trim()
}

internal inline fun <reified T : Enum<T>> enumOr(name: Any?, fallback: T): T =
    enumValues<T>().firstOrNull { it.name.equals(name as? String, true) } ?: fallback

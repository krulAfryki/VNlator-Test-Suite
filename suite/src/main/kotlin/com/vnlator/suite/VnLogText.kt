package com.vnlator.suite

/** Parsing of Wine log lines and small text helpers (a copy of the app's core/VnLogText). No Android code. */
object VnLogText {
    /** "[ts:][pid:tid:]class:channel:function message"; class/channel are null for other output. */
    data class Line(val time: Double?, val pid: String?, val level: String?, val channel: String?, val function: String?, val message: String)

    private val WINE = Regex("""^(?:(\d+\.\d+):)?(?:([0-9a-f]{4}):[0-9a-f]{4}:)?(err|warn|fixme|trace):([a-z0-9_]+):([A-Za-z0-9_]+) ?""")

    fun parse(line: String): Line {
        // Cheap test first: most non-Wine lines have no "xxx:" class near the start.
        val m = WINE.find(line) ?: return Line(null, null, null, null, null, line)
        val g = m.groupValues
        return Line(g[1].toDoubleOrNull(), g[2].ifEmpty { null }, g[3], g[4], g[5], line.substring(m.range.last + 1))
    }

    /** Same text with numbers and addresses replaced by '#'; quoted strings are kept. */
    fun template(text: String): String {
        val out = StringBuilder(minOf(text.length, 200))
        var i = 0
        var quoted = false
        val n = minOf(text.length, 400)
        while (i < n) {
            val c = text[i]
            if (c == '"' && (i == 0 || text[i - 1] != '\\')) { quoted = !quoted; out.append(c); i++; continue }
            if (!quoted && isHex(c)) {
                var j = i
                var digits = false
                while (j < n && (isHex(text[j]) || text[j] == 'x')) { if (text[j] in '0'..'9') digits = true; j++ }
                val wordBefore = i > 0 && (text[i - 1].isLetter() || text[i - 1] == '_')
                val wordAfter = j < n && (text[j].isLetter() || text[j] == '_')
                // "d3d9", "wmv3" are names; numbers start with a digit, addresses are long.
                val number = digits && !wordBefore && !wordAfter && (c in '0'..'9' || j - i >= 8)
                if (number) out.append('#') else out.append(text, i, j)
                i = j
                continue
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** Turns the escapes of Wine's debugstr_w back into characters (Japanese text is \xxxx there). */
    fun decodeWide(text: String): String {
        if (text.indexOf('\\') < 0) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c != '\\' || i + 1 >= text.length) { out.append(c); i++; continue }
            val d = text[i + 1]
            val code = if (i + 4 < text.length) text.substring(i + 1, i + 5).let { s -> if (s.all(::isHex)) s.toInt(16) else -1 } else -1
            when {
                code >= 0 -> { out.append(code.toChar()); i += 5 }
                d == 'n' -> { out.append(' '); i += 2 }
                d == 'r' -> { i += 2 }
                d == 't' -> { out.append(' '); i += 2 }
                else -> { out.append(d); i += 2 }
            }
        }
        return out.toString()
    }

    /** The first L"..." of [text], decoded; null when there is none. */
    fun wideString(text: String, from: Int = 0): String? {
        val start = text.indexOf("L\"", from)
        if (start < 0) return null
        var i = start + 2
        while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
        return decodeWide(text.substring(start + 2, minOf(i, text.length)))
    }

    private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val SECRET = Regex("""(?i)([A-Z0-9_]*(?:TOKEN|SECRET|PASSWORD|PASSWD|APIKEY|API_KEY|AUTH)[A-Z0-9_]*"?\s*[=:]\s*)("[^"]*"|[^\s,;]+)""")

    /** Removes e-mail addresses and the values of secret-looking settings. */
    fun redact(text: String): String = SECRET.replace(EMAIL.replace(text, "<email>")) { it.groupValues[1] + "<hidden>" }
}

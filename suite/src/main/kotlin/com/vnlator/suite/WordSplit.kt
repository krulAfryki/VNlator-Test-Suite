package com.vnlator.suite

import kotlin.math.max
import kotlin.math.min

/**
 * A menu or toolbar set in one line is read as one box ("Start ✽ Load ✽ Exit", "BackwardForwardClose"): makes one box
 * per word of it. Only when at least two parts are known words and nothing but ornaments is left, so that a sentence
 * of the story stays whole.
 */
internal object WordSplit {
    private val WORDS: Set<String> = (PlayerWords.NEW_GAME + PlayerWords.LOAD + PlayerWords.CONFIG + PlayerWords.EXIT +
        PlayerWords.EXTRA + PlayerWords.SKIP + PlayerWords.AUTO + PlayerWords.IN_GAME + PlayerWords.BACK + PlayerWords.YES +
        PlayerWords.NO + listOf("SAVE", "LOG", "QSAVE", "QLOAD", "MENU", "HIDE", "VOICE", "BACKWARD", "FORWARD", "HISTORY")
        .map(PlayerWords::normalize)).toSet()

    private const val SENTENCE = "。「」『』\"“”?!？！"

    /** [from] and [to] (inclusive) in the text of the box. */
    private class Part(val from: Int, val to: Int)

    fun split(box: TextBox): List<TextBox> {
        val text = box.text
        val whole = listOf(box)
        // Words written downwards stay as they are.
        if (box.right - box.left <= 1.2f * (box.bottom - box.top) || text.any { it in SENTENCE }) return whole

        val tokens = ArrayList<Part>()
        var start = -1
        for (i in 0..text.length) {
            val inside = i < text.length && (text[i].isLetterOrDigit() || text[i] in ".-'")
            if (inside && start < 0) start = i
            if (!inside && start >= 0) {
                if (PlayerWords.normalize(text.substring(start, i)).isNotEmpty()) tokens.add(Part(start, i - 1))
                start = -1
            }
        }
        fun norm(p: Part) = PlayerWords.normalize(text.substring(p.from, p.to + 1))
        val parts = ArrayList<Part>()
        var ornaments = 0
        var i = 0
        while (i < tokens.size) {
            // "New Game" is one entry: the longest run of tokens that is a word.
            val end = (min(i + 3, tokens.size) downTo i + 1).firstOrNull { e -> tokens.subList(i, e).joinToString("", transform = ::norm) in WORDS }
            if (end != null) {
                parts.add(Part(tokens[i].from, tokens[end - 1].to))
                i = end
                continue
            }
            val word = norm(tokens[i])
            // One wrong letter in a long word ("Forvard").
            if (word.length >= 6 && WORDS.any { it.length == word.length && it.indices.count { c -> it[c] != word[c] } == 1 }) parts.add(tokens[i])
            else {
                val run = glued(text, tokens[i])
                if (run != null) parts.addAll(run) else if (word.length == 1) ornaments++ else return whole
            }
            i++
        }
        if (parts.size < 2 || ornaments > parts.size + 1) return whole

        val at = box.at?.takeIf { it.size == text.length }
        val width = box.right - box.left
        return parts.map { p ->
            // Where the reader says the characters are, else in proportion to their count.
            val left = if (at != null) at[p.from] - width / text.length / 2 else box.left + width * p.from / text.length
            val right = if (at != null) at[p.to] + width / text.length / 2 else box.left + width * (p.to + 1) / text.length
            box.copy(text = text.substring(p.from, p.to + 1), left = max(box.left, left), right = min(box.right, max(right, left)))
        }
    }

    /** Words written without anything between them, or with an ornament that was read as a character; null if not. */
    private fun glued(text: String, token: Part): List<Part>? {
        val letters = StringBuilder()
        val origin = ArrayList<Int>()
        for (i in token.from..token.to) for (c in PlayerWords.normalize(text[i].toString())) {
            letters.append(c)
            origin.add(i)
        }
        val best = HashMap<Int, List<Part>?>()
        fun from(start: Int): List<Part>? {
            if (start == letters.length) return emptyList()
            if (start in best) return best[start]
            var found: List<Part>? = null
            for (end in letters.length downTo start + 2) {
                val word = letters.substring(start, end)
                if (word !in WORDS || word.length < 3 && word.all { it.code < 128 }) continue
                val rest = from(end) ?: continue
                found = listOf(Part(origin[start], origin[end - 1])) + rest
                break
            }
            // A single strange character between words.
            if (found == null && letters[start].code >= 128) found = from(start + 1)
            best[start] = found
            return found
        }
        return from(0)?.takeIf { it.size >= 2 }
    }
}

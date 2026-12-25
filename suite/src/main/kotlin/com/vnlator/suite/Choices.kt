package com.vnlator.suite

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Options that look like one choice of the story; [score] at least [ChoiceFinder.STRONG] is clicked without a check. */
class ChoiceGroup(val boxes: List<TextBox>, val score: Int) {
    val key = boxes.joinToString("|") { PlayerWords.normalize(it.text) }
}

/**
 * Tells the choices of a story from the text window, the game's buttons and from signs painted into the picture:
 * options are aligned lines of one height on panels of one colour, in the language of the story, and were not there
 * all the time.
 */
class ChoiceFinder {
    /** Height and centre of the options that answered a click, for this game. */
    var learned: Pair<Float, Float>? = null
    /** The part of the picture the story text is written in, once it is known. */
    var textArea: Area? = null
        private set
    private var storyKey = ""
    private var latin: Boolean? = null
    private var storyHeight = 0f
    /** Words that stayed where they were through several lines of the story: art, a date, the name of the game. */
    private var streaks = HashMap<String, Int>()
    private var before = emptySet<String>()
    private var previous = emptySet<String>()

    private fun place(b: TextBox) = "${PlayerWords.normalize(b.text)}@${(b.centerX * 20).toInt()},${(b.centerY * 20).toInt()}"

    fun isArt(b: TextBox) = (streaks[place(b)] ?: 0) >= 3

    /** One reading of a screen of the story. */
    fun observe(boxes: List<TextBox>) {
        val lines = boxes.filter { it.centerY > 0.62f && it.right - it.left > 0.2f && PlayerWords.normalize(it.text).length >= 8 && !button(it.text) }
        previous = before
        before = boxes.mapTo(HashSet(), ::place)
        if (lines.isEmpty()) return
        storyHeight = lines.map { it.bottom - it.top }.sorted()[lines.size / 2]
        latin = lines.count { latin(it.text) } * 2 > lines.size
        val found = Area(min(0.15f, lines.minOf { it.left }), max(0.55f, lines.minOf { it.top } - 0.03f),
            max(0.85f, lines.maxOf { it.right }), max(0.95f, lines.maxOf { it.bottom }))
        textArea = textArea?.let { Area(min(it.left, found.left), min(it.top, found.top), max(it.right, found.right), max(it.bottom, found.bottom)) } ?: found
        val key = lines.joinToString("") { PlayerWords.normalize(it.text) }
        if (key == storyKey) return
        storyKey = key
        streaks = HashMap<String, Int>().also { next -> for (b in boxes) next[place(b)] = (streaks[place(b)] ?: 0) + 1 }
    }

    private fun latin(text: String) = text.none { it.code in 0x3040..0x30FF || it.code in 0x3400..0x9FFF || it.code in 0xAC00..0xD7AF }

    private fun button(text: String): Boolean {
        val t = PlayerWords.normalize(text)
        if (PlayerWords.matchAny(text, BUTTONS) == 2) return true
        // A row of small buttons that was read as one line.
        return BUTTONS.count { it.length >= 3 && t.contains(it) } >= 2
    }

    /** The groups of this reading, best first. [single] also takes a lone button, for a story that stands still. */
    fun find(boxes: List<TextBox>, thumb: Thumb?, single: Boolean = false): List<ChoiceGroup> {
        // The same word twice or more is lettering or a grid of slots, not an option.
        val repeated = boxes.groupingBy { PlayerWords.normalize(it.text) }.eachCount().filterValues { it > 1 }.keys
        val options = boxes.filter {
            val word = PlayerWords.normalize(it.text)
            it.centerY in 0.07f..0.93f && it.right - it.left < 0.85f && word.length <= 48 && word.any(Char::isLetter) &&
                (word.length >= 2 || !latin(it.text)) && !button(it.text) && !isArt(it) &&
                word !in repeated && !PlayerWords.slotLabel(it.text)
        }.sortedBy { it.centerY }
        val groups = LinkedHashMap<String, ChoiceGroup>()
        fun add(found: List<TextBox>, row: Boolean) {
            var members = found.filterNot { paragraph(it, boxes) }
            // Options above the text window do not have one in it.
            val top = textArea?.top ?: 1f
            if (members.any { it.centerY < top }) members = members.filter { it.centerY < top }
            if (members.size > 6 || members.size < if (single) 1 else 2) return
            val score = score(members, thumb, row) ?: return
            val group = ChoiceGroup(members, score)
            if (groups[group.key].let { it == null || it.score < score }) groups[group.key] = group
        }
        fun sameHeight(a: TextBox, b: TextBox) = max(a.bottom - a.top, b.bottom - b.top) <= 1.4f * min(a.bottom - a.top, b.bottom - b.top)
        for (seed in options) {
            add(options.filter { sameHeight(seed, it) && (abs(it.centerX - seed.centerX) < 0.035f || abs(it.left - seed.left) < 0.012f) }, false)
            add(options.filter { sameHeight(seed, it) && abs(it.centerY - seed.centerY) < 0.025f }.sortedBy { it.centerX }, true)
            if (single) add(listOf(seed), false)
        }
        return groups.values.sortedWith(compareByDescending<ChoiceGroup> { it.score }.thenByDescending { it.boxes.size })
    }

    /** Text right above or below: this is a line of a paragraph. */
    private fun paragraph(b: TextBox, all: List<TextBox>): Boolean {
        val h = b.bottom - b.top
        return all.any { o ->
            o !== b && o.left < b.right && o.right > b.left && abs(o.centerY - b.centerY) > h * 0.5f &&
                max(o.top - b.bottom, b.top - o.bottom) < h * 0.3f
        }
    }

    private fun score(members: List<TextBox>, thumb: Thumb?, row: Boolean): Int? {
        val n = members.size
        val x = members.map { it.centerX }.average().toFloat()
        val centred = abs(x - 0.5f) < 0.1f
        // Side by side only around the middle, with room between them.
        if (row && (n < 2 || abs(x - 0.5f) > 0.08f || (1 until n).any { members[it].left - members[it - 1].right < members[0].bottom - members[0].top })) return null
        if (n == 1 && (abs(x - 0.5f) > 0.06f || members[0].centerY > 0.65f)) return null
        var score = if (centred) 3 else if (n >= 2 && !row && members.all { abs(it.left - members[0].left) < 0.012f }) 1 else 0
        score += if (n >= 2) 2 else 0
        if (!row && n >= 3) {
            val steps = (1 until n).map { members[it].centerY - members[it - 1].centerY }
            if (steps.maxOrNull()!! > steps.minOrNull()!! * 1.7f) score -= 2
        }
        if (thumb != null) {
            val panels = members.map { panel(it, thumb) }
            if (panels.all { it != null } && (n == 1 || panels.all { distance(it!!, panels[0]!!) < 45 })) score += 2
            else if (n >= 2) score -= 1
        }
        latin?.let { story ->
            score += if (members.all { latin(it.text) == story }) 1 else -5
        }
        if (storyHeight > 0 && members.all { it.bottom - it.top in storyHeight * 0.6f..storyHeight * 1.7f }) score += 1
        if (previous.isNotEmpty() && members.none { place(it) in previous }) score += 1
        learned?.let { (h, cx) -> if (abs(x - cx) < 0.05f && abs(members[0].bottom - members[0].top - h) < h * 0.25f) score += 3 }
        return if (score >= WEAK) score else null
    }

    /** The colour beside the words, when it is the same left and right: they stand on a panel (or a plain picture). */
    private fun panel(b: TextBox, t: Thumb): Int? {
        val row = (b.centerY * t.rows).toInt().coerceIn(0, t.rows - 1)
        val left = (b.left * t.cols).toInt() - 1
        val right = (b.right * t.cols).toInt() + 1
        if (left < 0 || right >= t.cols) return null
        val a = t.rgb[row * t.cols + left]
        val c = t.rgb[row * t.cols + right]
        return if (distance(a, c) < 45) a else null
    }

    private fun distance(a: Int, b: Int) = max(abs((a shr 16 and 255) - (b shr 16 and 255)),
        max(abs((a shr 8 and 255) - (b shr 8 and 255)), abs((a and 255) - (b and 255))))

    companion object {
        const val STRONG = 5
        const val WEAK = 3
        private val BUTTONS = (PlayerWords.SKIP + PlayerWords.IN_GAME + PlayerWords.CONFIG + PlayerWords.LOAD +
            listOf("AUTO", "オート", "LOG", "QSAVE", "QLOAD", "MENU", "HIDE", "VOICE", "BACKWARD", "FORWARD").map(PlayerWords::normalize)).distinct()
    }
}

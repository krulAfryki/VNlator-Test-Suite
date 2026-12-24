package com.vnlator.suite

/**
 * Finds buttons without reading: moves the pointer over a grid and sees where the picture answers. Call [next] with
 * the picture after each move until it returns null, then ask for [entries]. [known]: buttons an earlier probe of the
 * same screen found. [first]: places that look like lettering, tried before the grid.
 */
class HoverProbe(
    val choicesOnly: Boolean, private val known: List<Area> = emptyList(), private val first: List<Pair<Float, Float>> = emptyList()
) {
    /** Coarse first: most menus are found in the first pass, small or thin entries in the later ones. */
    private val points: List<Pair<Float, Float>> = if (choicesOnly) {
        listOf(0.5f, 0.36f).flatMap { x -> (0..9).map { x to 0.15f + it * 0.058f } }
    } else {
        fun pass(xs: List<Float>, top: Float) = xs.flatMap { x -> (0..7).map { x to top + it * 0.11f } }
        val main = listOf(0.82f, 0.18f, 0.66f, 0.34f, 0.92f, 0.08f)
        val between = listOf(0.74f, 0.26f, 0.58f, 0.42f)
        // Menus laid out sideways sit low; the rows of the grid above step over thin ones.
        val rows = listOf(0.92f, 0.82f, 0.62f, 0.72f).flatMap { y -> (0..8).map { 0.1f + it * 0.1f to y } }
        first + pass(listOf(0.5f), 0.13f) + rows + pass(main, 0.13f) + pass(listOf(0.5f) + main, 0.185f) + pass(between, 0.16f)
    }
    private var index = -1
    private var sinceFound = 0
    private var state = 0
    private val found = ArrayList<Area>(known)
    private var moving: BooleanArray? = null
    private var previousX = PARK_X
    private var previousY = PARK_Y
    /** A button that lit up and waits to be confirmed. */
    private var candidate: Area? = null
    private var lit: Thumb? = null
    var base: Thumb? = null
        private set
    var aborted = false
        private set

    fun next(t: Thumb): List<Act>? {
        when (state) {
            0 -> {
                base = t
                state = 1
                return emptyList()
            }
            1 -> {
                // What moves without us is no answer to the pointer.
                if (ScreenAnalysis.changed(base!!, t, 30) > 0.5) {
                    aborted = true
                    return null
                }
                moving = ScreenAnalysis.changedCells(base!!, t, 10)
                // Still fading in or out: a mask taken now would hide the menu. Look again later.
                if (moving!!.count { it } > t.rgb.size / 4) {
                    aborted = true
                    return null
                }
                base = t
                state = 2
                return move()
            }
        }
        val (x, y) = points[index]
        val pending = candidate
        if (pending != null) {
            // The pointer is away again: a button goes dark again, a falling petal does not.
            candidate = null
            val on = ScreenAnalysis.changed(base!!, lit!!, 12, pending)
            val off = ScreenAnalysis.changed(base!!, t, 12, pending)
            if (off < on * 0.55) add(pending)
            previousX = PARK_X
            previousY = PARK_Y
            return move()
        }
        val still = moving!!.count { it }
        if (ScreenAnalysis.changed(base!!, t, 30) > 0.5 && still < t.rgb.size / 5) {
            aborted = true
            return null
        }
        // Compared with the last picture in which the pointer lit nothing: slow changes of the screen do not add up.
        val area = ScreenAnalysis.hoverArea(base!!, t, x, y, moving, previousX, previousY)
        sinceFound++
        previousX = x
        previousY = y
        if (area != null && found.none { overlap(it, area) }) {
            candidate = area
            lit = t
            return listOf(Act.Move(PARK_X, PARK_Y))
        }
        if (area == null && found.none { it.contains(x, y) }) base = t
        return move()
    }

    private fun overlap(a: Area, b: Area) =
        a.left < b.right + 0.01f && a.right > b.left - 0.01f && a.top < b.bottom + 0.01f && a.bottom > b.top - 0.01f

    private fun add(area: Area) {
        if (found.none { overlap(it, area) }) {
            found.add(area)
            sinceFound = 0
        }
    }

    private fun move(): List<Act>? {
        while (++index < points.size) {
            // A menu is known and nothing new has turned up for a while: enough.
            if (known.isEmpty() && found.size >= 2 && sinceFound >= 40) return null
            val (x, y) = points[index]
            // Inside a button that is known already.
            if (found.any { it.contains(x, y) }) continue
            return listOf(Act.Move(x, y))
        }
        return null
    }

    /**
     * The buttons in reading order: top to bottom and left to right; vertical Japanese entries (taller than wide on a
     * 16:9 screen) from the right.
     */
    fun entries(): List<Area> {
        val vertical = found.count { it.height * 9 > it.width * 16 * 1.3f } * 2 > found.size
        if (vertical) return found.sortedByDescending { it.centerX }
        val top = found.sortedBy { it.centerY }
        val rows = ArrayList<ArrayList<Area>>()
        for (a in top) {
            val row = rows.lastOrNull()
            if (row != null && a.centerY - row[0].centerY < 0.04f) row.add(a) else rows.add(arrayListOf(a))
        }
        return rows.flatMap { r -> r.sortedBy { it.centerX } }
    }

    companion object {
        const val PARK_X = 0.995f
        const val PARK_Y = 0.02f
        const val WAIT_MS = 220L
    }
}

package com.vnlator.suite

import kotlin.math.abs

/**
 * What the picture alone tells about a movie. Measured inside the game's picture (a window on the empty desktop, or
 * the whole screen), so that a movie in a small window counts like a full screen one. [movie] while hands are off:
 * it keeps moving, it is not the picture it was, and no text window stands still in it. No Android code.
 */
internal class MoviePicture {
    private class Sample(val t: Long, val thumb: Thumb)

    private val recent = ArrayDeque<Sample>()
    /** When each cell last showed something else than the desktop. */
    private var live = LongArray(0)
    private var cells = Cells(0, 0, 0, 0)
    private var restlessSince = -1L
    private var lastRestless = -100_000L
    /** From one picture to the next: how often it moved since [restlessSince], first and last time. A cut moves once. */
    private var steps = 0
    private var firstStep = 0L
    private var lastStep = 0L
    private var lastInput = -100_000L
    private var lookedAt = -1L

    /** The picture when the hands came off, and what has moved since. */
    private var ref: Thumb? = null
    private var moved = BooleanArray(0)
    private var drifted = false
    private var rolled = false

    /** A screen that moved and was no movie is left alone for a while, or until [rejectedPart] of it is another one. */
    private var rejected: Thumb? = null
    private var rejectedPart = Cells(0, 0, 0, 0)
    private var quietUntil = 0L
    private var rejectedAt = 0L
    private var rejections = 0
    private var ours = 0

    private data class Cells(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val height get() = bottom - top
        inline fun count(cols: Int, test: (Int) -> Boolean): Double {
            var n = 0
            for (y in top until bottom) for (x in left until right) if (test(y * cols + x)) n++
            val size = (right - left) * height
            return if (size <= 0) 0.0 else n.toDouble() / size
        }
    }

    fun inputSent(now: Long) {
        lastInput = now
        ref = null
    }

    /** It has been moving for this long. */
    fun movingFor(now: Long) = if (restlessSince >= 0 && now - lastRestless < 800) now - restlessSince else 0L

    fun moving(now: Long) = now - lastRestless < 800

    /** When it last moved. */
    val movedAt get() = lastRestless

    /**
     * Something moves that may be a movie: keep the hands off and watch, until it has stood still for a moment or
     * is known to be none.
     */
    fun looking(now: Long): Boolean {
        if (restlessSince < 0 || steps < 3 || lastStep - firstStep < STEPS_MS || lastRestless - restlessSince < LOOK_MS || now - lastRestless > GAP_MS || now < quietUntil) return false
        if (lookedAt < restlessSince) lookedAt = now
        return true
    }

    fun observe(thumb: Thumb, now: Long, story: Boolean) {
        val previous = recent.lastOrNull()?.thumb
        recent.addLast(Sample(now, thumb))
        while (recent.size > 2 && now - recent[1].t >= BASE_MS) recent.removeFirst()
        find(thumb, now)
        val cols = thumb.cols
        val base = recent.first()
        // The upper part: a text window at the bottom that types and changes is not the picture moving.
        val upper = cells.copy(bottom = cells.top + cells.height * 2 / 3)
        // Against the picture a moment ago too: what moves in a circle may be back where it was.
        val changed = if (now - base.t < BASE_MS / 2) 0.0 else maxOf(upper.count(cols) { differs(base.thumb, thumb, it, 10) },
            if (previous == null) 0.0 else upper.count(cols) { differs(previous, thumb, it, 10) })
        if (restlessSince >= 0 && now - lastRestless > GAP_MS) ended()
        // A title menu over moving clouds is nothing to wait for: before the story far more of it has to move.
        if (changed >= if (story) 0.08 else 0.3) {
            if (restlessSince < 0) {
                restlessSince = base.t
                steps = 0
            }
            lastRestless = now
        }
        if (restlessSince >= 0 && previous != null && upper.count(cols) { differs(previous, thumb, it, 6) } > 0.02) {
            if (steps++ == 0) firstStep = now
            lastStep = now
        }
        judgeRejected(thumb, now)
        if (restlessSince < 0 || now - lastInput < SETTLE_MS) return
        val from = ref
        if (from == null) {
            ref = thumb
            moved = BooleanArray(thumb.rgb.size)
            drifted = false
            rolled = false
            return
        }
        if (previous != null) for (i in moved.indices) if (differs(previous, thumb, i, 10)) moved[i] = true
        if (cells.count(cols) { differs(from, thumb, it, 20) } > 0.4) drifted = true
        if (now - base.t >= BASE_MS / 2 && creditsRoll(base.thumb, thumb)) rolled = true
    }

    /** True once, when what was watched is a movie; it started at the returned time. -1: not (yet). */
    fun movie(now: Long): Long {
        val from = ref ?: return -1
        if (restlessSince < 0 || now - lastRestless > 800 || now < quietUntil) return -1
        val since = maxOf(restlessSince, lastInput)
        if (now - since < WATCH_MS) return -1
        val band = textWindow(from)
        if (band == null && (drifted || rolled)) return since
        if (band != null || now - since >= GIVE_UP_MS) {
            rejected = recent.last().thumb
            rejectedPart = band ?: cells
            rejectedAt = now
            quietUntil = now + (20_000L shl minOf(rejections++, 3))
        }
        return -1
    }

    /** It stopped moving. If it did as soon as we let go of a key, the movement was ours (skipping): no more waiting. */
    private fun ended() {
        if (lookedAt >= restlessSince && lastInput >= lookedAt && lastRestless - lastInput < 1500) {
            rejected = null
            quietUntil = lastRestless + GAP_MS + (8_000L shl minOf(ours++, 2))
        } else if (lookedAt >= restlessSince && lastInput > restlessSince && lastRestless - lastInput < 1500) {
            // Click after click brought another picture, and it stood still without them.
            quietUntil = maxOf(quietUntil, lastRestless + GAP_MS + 8_000L)
        }
        restlessSince = -1
        ref = null
    }

    private fun judgeRejected(thumb: Thumb, now: Long) {
        val old = rejected ?: return
        if (now >= quietUntil) rejected = null
        else if (now - rejectedAt > 3000 && rejectedPart.count(thumb.cols) { differs(old, thumb, it, 24) } > 0.6) {
            rejected = null
            quietUntil = now
        }
    }

    /** Still rows with something on them in the lower part, while the rest moves: a story screen over a moving ground. */
    private fun textWindow(from: Thumb): Cells? {
        val cols = from.cols
        val need = maxOf(4, cells.height / 7)
        var run = 0
        var detail = 0.0
        for (y in cells.top + cells.height * 3 / 5 until cells.bottom) {
            val row = Cells(cells.left, y, cells.right, y + 1)
            if (row.count(cols) { moved[it] } < 0.03) {
                run++
                detail += row.count(cols) { it % cols > 0 && abs(from.luma[it] - from.luma[it - 1]) > 25 }
                if (run >= need && detail / run > 0.03) return Cells(cells.left, y + 1 - run, cells.right, y + 1)
            } else {
                run = 0
                detail = 0.0
            }
        }
        return null
    }

    /** Bright lines on a dark ground that move up: credits, which never change much of the picture. */
    private fun creditsRoll(old: Thumb, t: Thumb): Boolean {
        val cols = t.cols
        if (cells.count(cols) { t.luma[it] < 48 } < 0.6) return false
        val bright = ArrayList<Int>()
        for (y in cells.top until cells.bottom) for (x in cells.left until cells.right) if (t.luma[y * cols + x] > 100) bright.add(y * cols + x)
        if (bright.size < 40 || bright.count { abs(t.luma[it] - old.luma[it]) < 40 } > bright.size / 2) return false
        return (1..8).any { up -> bright.count { val j = it + up * cols; j < old.luma.size && abs(t.luma[it] - old.luma[j]) < 40 } > bright.size * 3 / 4 }
    }

    /** The window on a desktop of one colour, from everything it showed lately; else the whole screen. */
    private fun find(t: Thumb, now: Long) {
        val cols = t.cols
        val rows = t.rows
        val all = Cells(0, 0, cols, rows)
        if (live.size != t.rgb.size) live = LongArray(t.rgb.size) { -100_000L }
        cells = all
        val desktop = t.rgb[0]
        fun plain(i: Int) = !differs(desktop, t.rgb[i], 16)
        if (!plain(cols - 1)) return
        // Without the lowest rows where they are not the desktop: Wine's task bar.
        val bottom = if (plain((rows - 1) * cols) && plain(rows * cols - 1)) rows else rows - 3
        for (i in 0 until bottom * cols) if (!plain(i)) live[i] = now
        val inRow = IntArray(rows)
        val inCol = IntArray(cols)
        for (i in 0 until bottom * cols) if (now - live[i] < 10_000) {
            inRow[i / cols]++
            inCol[i % cols]++
        }
        // Three cells at least: the mouse pointer on the desktop does not widen the picture.
        val top = inRow.indexOfFirst { it >= 3 }
        val left = inCol.indexOfFirst { it >= 3 }
        if (top < 0 || left < 0) return
        val found = Cells(left, top, inCol.indexOfLast { it >= 3 } + 1, inRow.indexOfLast { it >= 3 } + 1)
        if ((found.right - found.left) * found.height >= t.rgb.size / 7) cells = found
    }

    private fun differs(a: Thumb, b: Thumb, i: Int, by: Int) = differs(a.rgb[i], b.rgb[i], by)

    private fun differs(a: Int, b: Int, by: Int) = abs((a shr 16 and 255) - (b shr 16 and 255)) > by ||
        abs((a shr 8 and 255) - (b shr 8 and 255)) > by || abs((a and 255) - (b and 255)) > by

    private companion object {
        const val BASE_MS = 700L
        const val GAP_MS = 1500L
        const val SETTLE_MS = 300L
        const val LOOK_MS = 800L
        const val STEPS_MS = 400L
        const val WATCH_MS = 4000L
        const val GIVE_UP_MS = 9000L
    }
}

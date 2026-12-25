package com.vnlator.suite

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * Picture analysis of the test mode. Everything works on a small grid of averaged colours (Thumb), so that a
 * comparison costs next to nothing and does not depend on the size of the frames.
 */

/** A part of the picture, as fractions. */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    val width get() = right - left
    val height get() = bottom - top
    fun contains(x: Float, y: Float) = x >= left && x <= right && y >= top && y <= bottom
}

class Thumb(val cols: Int, val rows: Int, val rgb: IntArray) {
    val luma = IntArray(rgb.size) { i ->
        val p = rgb[i]
        ((p shr 16 and 255) * 77 + (p shr 8 and 255) * 150 + (p and 255) * 29) shr 8
    }
    val mean: Double
    val deviation: Double

    init {
        var sum = 0L
        var squares = 0L
        for (v in luma) {
            sum += v
            squares += (v * v).toLong()
        }
        mean = sum.toDouble() / luma.size
        deviation = sqrt(max(0.0, squares.toDouble() / luma.size - mean * mean))
    }

    val isBlack get() = fraction { it < 24 } > 0.995
    /** Nearly all of it: a game in a window keeps its frame and a bit of desktop around a black movie. */
    val mostlyBlack get() = fraction { it < 24 } > 0.85
    val mostlyWhite get() = fraction { it > 236 } > 0.85
    val isWhite get() = fraction { it > 236 } > 0.995
    /** Nothing to see: one colour all over. */
    val isBlank get() = isBlack || isWhite || deviation < 3.0

    private inline fun fraction(test: (Int) -> Boolean): Double {
        var n = 0
        for (v in luma) if (test(v)) n++
        return n.toDouble() / luma.size
    }

    fun x(col: Int) = (col + 0.5f) / cols
    fun y(row: Int) = (row + 0.5f) / rows

    companion object {
        const val COLS = 96
        const val ROWS = 54

        fun of(frame: Frame, cols: Int = COLS, rows: Int = ROWS): Thumb {
            val out = IntArray(cols * rows)
            val w = frame.width
            val h = frame.height
            for (row in 0 until rows) {
                val y0 = row * h / rows
                val y1 = max(y0 + 1, (row + 1) * h / rows)
                for (col in 0 until cols) {
                    val x0 = col * w / cols
                    val x1 = max(x0 + 1, (col + 1) * w / cols)
                    var r = 0
                    var g = 0
                    var b = 0
                    var n = 0
                    val stepX = max(1, (x1 - x0) / 4)
                    val stepY = max(1, (y1 - y0) / 4)
                    var y = y0
                    while (y < y1 && y < h) {
                        var x = x0
                        while (x < x1 && x < w) {
                            val p = frame.pixels[y * w + x]
                            r += p shr 16 and 255
                            g += p shr 8 and 255
                            b += p and 255
                            n++
                            x += stepX
                        }
                        y += stepY
                    }
                    if (n > 0) out[row * cols + col] = (r / n shl 16) or (g / n shl 8) or (b / n)
                }
            }
            return Thumb(cols, rows, out)
        }
    }
}

/**
 * Whether the picture is another one than the last that counted. The mouse pointer is part of the picture: what
 * changes where it is or was does not count, nor does anything as small as a blinking mark. No Android code.
 */
class StillPicture {
    private var last: Thumb? = null
    private var pointerThen: Pair<Float, Float>? = null

    fun changed(t: Thumb, pointer: Pair<Float, Float>?): Boolean {
        val old = last
        val oldPointer = pointerThen
        if (old != null && old.cols == t.cols && old.rows == t.rows) {
            val diff = ScreenAnalysis.changedCells(old, t, 20)
            var n = 0
            for (i in diff.indices) {
                val x = t.x(i % t.cols)
                val y = t.y(i / t.cols)
                if (diff[i] && !ScreenAnalysis.underPointer(x, y, pointer) && !ScreenAnalysis.underPointer(x, y, oldPointer)) n++
            }
            if (n <= 6) return false
        }
        last = t
        pointerThen = pointer
        return true
    }
}

object ScreenAnalysis {
    /** Whether a mouse pointer at [at] may cover the point ([x], [y]). */
    fun underPointer(x: Float, y: Float, at: Pair<Float, Float>?): Boolean = at != null && at.first >= 0 &&
        x >= at.first - 0.015f && x <= at.first + 0.04f && y >= at.second - 0.025f && y <= at.second + 0.075f

    /** Largest difference of one colour channel of a cell. */
    private fun delta(a: Int, b: Int) = max(
        abs((a shr 16 and 255) - (b shr 16 and 255)),
        max(abs((a shr 8 and 255) - (b shr 8 and 255)), abs((a and 255) - (b and 255)))
    )

    /** Which cells differ by more than [threshold]. */
    fun changedCells(a: Thumb, b: Thumb, threshold: Int = 14): BooleanArray =
        BooleanArray(a.rgb.size) { delta(a.rgb[it], b.rgb[it]) > threshold }

    /** Fraction of cells (of [area], or of all) that differ by more than [threshold]. */
    fun changed(a: Thumb, b: Thumb, threshold: Int = 14, area: Area? = null): Double {
        if (a.cols != b.cols || a.rows != b.rows) return 1.0
        var n = 0
        var total = 0
        for (row in 0 until a.rows) for (col in 0 until a.cols) {
            if (area != null && !area.contains(a.x(col), a.y(row))) continue
            total++
            val i = row * a.cols + col
            if (delta(a.rgb[i], b.rgb[i]) > threshold) n++
        }
        return if (total == 0) 0.0 else n.toDouble() / total
    }

    /** Mean difference of the brightness, 0..255: also sees slow fades. */
    fun meanDifference(a: Thumb, b: Thumb): Double {
        var sum = 0L
        for (i in a.luma.indices) sum += abs(a.luma[i] - b.luma[i])
        return sum.toDouble() / a.luma.size
    }

    /** The same screen, apart from small movement (petals, a blinking mark, a line of text). */
    fun similar(a: Thumb, b: Thumb, limit: Double = 0.12) = changed(a, b, 24) <= limit

    /** [frame] with its darkest part made black and its brightest white. */
    fun stretch(frame: Frame): Frame {
        val histogram = IntArray(256)
        fun luma(p: Int) = ((p shr 16 and 255) * 77 + (p shr 8 and 255) * 150 + (p and 255) * 29) shr 8
        for (p in frame.pixels) histogram[luma(p)]++
        fun at(share: Double): Int {
            var n = 0
            for (v in 0..255) {
                n += histogram[v]
                if (n >= frame.pixels.size * share) return v
            }
            return 255
        }
        val low = at(0.03)
        val range = max(40, at(0.97) - low)
        val table = IntArray(256) { ((it - low) * 255 / range).coerceIn(0, 255) }
        return Frame(frame.width, frame.height, IntArray(frame.pixels.size) {
            val p = frame.pixels[it]
            -0x1000000 or (table[p shr 16 and 255] shl 16) or (table[p shr 8 and 255] shl 8) or table[p and 255]
        })
    }

    /**
     * Small busy patches that may be lettering, for the pointer to try first: patches that share a row or a column
     * with others (a menu) come first. Fractions of the picture.
     */
    fun textBlobs(t: Thumb, max: Int = 16): List<Pair<Float, Float>> {
        val cols = t.cols
        val rows = t.rows
        val busy = BooleanArray(t.rgb.size)
        for (row in 0 until rows - 1) for (col in 0 until cols - 1) {
            val i = row * cols + col
            busy[i] = abs(t.luma[i] - t.luma[i + 1]) > 30 || abs(t.luma[i] - t.luma[i + cols]) > 30
        }
        val blobs = ArrayList<Area>()
        val queue = ArrayDeque<Int>()
        for (first in busy.indices) {
            if (!busy[first]) continue
            busy[first] = false
            queue.add(first)
            var left = cols
            var right = 0
            var top = rows
            var bottom = 0
            var n = 0
            while (queue.isNotEmpty()) {
                val i = queue.removeFirst()
                val col = i % cols
                val row = i / cols
                n++
                left = min(left, col)
                right = max(right, col + 1)
                top = min(top, row)
                bottom = max(bottom, row + 1)
                // One cell of gap between letters.
                for (dr in -1..1) for (dc in -2..2) {
                    val c = col + dc
                    val r = row + dr
                    if (c < 0 || r < 0 || c >= cols || r >= rows) continue
                    val j = r * cols + c
                    if (busy[j]) {
                        busy[j] = false
                        queue.add(j)
                    }
                }
            }
            val w = right - left
            val h = bottom - top
            if (n >= 5 && w in 2..cols * 2 / 5 && h in 2..rows * 2 / 5 && n * 3 >= w * h) {
                blobs.add(Area(left.toFloat() / cols, top.toFloat() / rows, right.toFloat() / cols, bottom.toFloat() / rows))
            }
        }
        fun partners(a: Area) = blobs.count {
            it !== a && (abs(it.centerY - a.centerY) < 0.03f && abs(it.height - a.height) < 0.05f ||
                abs(it.centerX - a.centerX) < 0.03f && abs(it.width - a.width) < 0.08f)
        }
        return blobs.sortedByDescending { min(partners(it), 4) }.take(max).map { it.centerX to it.centerY }
    }

    /**
     * What moving the pointer to ([x], [y]) did: the area that changed around it between [before] and [after], or
     * null when nothing that looks like a button lit up. Cells in [moving] (the picture moves there by itself) and
     * the cells a mouse pointer drawn by the game covers are not counted.
     */
    fun hoverArea(before: Thumb, after: Thumb, x: Float, y: Float, moving: BooleanArray? = null,
                  oldX: Float = -1f, oldY: Float = -1f): Area? {
        val cols = before.cols
        val rows = before.rows
        val diff = changedCells(before, after, 12)
        var total = 0
        for (i in diff.indices) {
            val cx = before.x(i % cols)
            val cy = before.y(i / cols)
            if (moving != null && moving[i] || underPointer(cx, cy, x to y) || underPointer(cx, cy, oldX to oldY)) diff[i] = false
            if (diff[i]) total++
        }
        if (total < 4 || total > diff.size / 3) return null
        // Connected changed cells (gaps of one cell allowed: letters) that start close to the pointer.
        val seen = BooleanArray(diff.size)
        val queue = ArrayDeque<Int>()
        for (row in 0 until rows) for (col in 0 until cols) {
            val i = row * cols + col
            if (diff[i] && abs(before.x(col) - x) < 0.09f && abs(before.y(row) - y) < 0.07f) {
                seen[i] = true
                queue.add(i)
            }
        }
        var n = 0
        var left = cols
        var right = -1
        var top = rows
        var bottom = -1
        while (queue.isNotEmpty()) {
            val i = queue.removeFirst()
            val col = i % cols
            val row = i / cols
            n++
            left = min(left, col)
            right = max(right, col)
            top = min(top, row)
            bottom = max(bottom, row)
            for (dr in -2..2) for (dc in -3..3) {
                val c = col + dc
                val r = row + dr
                if (c < 0 || r < 0 || c >= cols || r >= rows) continue
                val j = r * cols + c
                if (diff[j] && !seen[j]) {
                    seen[j] = true
                    queue.add(j)
                }
            }
        }
        if (n < 4) return null
        val area = Area(left.toFloat() / cols, top.toFloat() / rows, (right + 1f) / cols, (bottom + 1f) / rows)
        // Much changed elsewhere too: the screen moved on, not a button.
        if (n < total / 2 && total > 60) return null
        if (area.width > 0.75f && area.height > 0.4f) return null
        return area
    }
}

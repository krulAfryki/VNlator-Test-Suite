package com.vnlator.suite

import kotlin.math.max
import kotlin.math.min

/** A text line in detector pixels, [right] and [bottom] exclusive. */
internal class OcrBox(var left: Float, var top: Float, var right: Float, var bottom: Float, val score: Float)

/**
 * Post-processing of the DB text detector: threshold the probability map, take connected areas, and grow each one back
 * to the size of its text ("unclip"). Game text is horizontal, so boxes are upright rectangles.
 */
internal object OcrBoxes {
    fun find(map: FloatArray, width: Int, height: Int, threshold: Float, boxThreshold: Float, unclip: Float): List<OcrBox> {
        // Grow the mask by one pixel down and right, as PaddleOCR does, so that broken strokes stay one area.
        val mask = BooleanArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            if (map[y * width + x] <= threshold) continue
            val i = y * width + x
            mask[i] = true
            if (x + 1 < width) mask[i + 1] = true
            if (y + 1 < height) {
                mask[i + width] = true
                if (x + 1 < width) mask[i + width + 1] = true
            }
        }
        val boxes = ArrayList<OcrBox>()
        var stack = IntArray(1024)
        for (first in mask.indices) {
            if (!mask[first]) continue
            mask[first] = false
            var top = 0
            stack[top++] = first
            var x0 = width
            var y0 = height
            var x1 = 0
            var y1 = 0
            var sum = 0.0
            var count = 0
            while (top > 0) {
                val i = stack[--top]
                val x = i % width
                val y = i / width
                x0 = min(x0, x)
                y0 = min(y0, y)
                x1 = max(x1, x + 1)
                y1 = max(y1, y + 1)
                sum += map[i]
                count++
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= width || ny >= height) continue
                    val n = ny * width + nx
                    if (!mask[n]) continue
                    mask[n] = false
                    if (top == stack.size) stack = stack.copyOf(top * 2)
                    stack[top++] = n
                }
            }
            val w = (x1 - x0).toFloat()
            val h = (y1 - y0).toFloat()
            if (min(w, h) < 3) continue
            val score = (sum / count).toFloat()
            if (score < boxThreshold) continue
            // The distance PaddleOCR offsets the contour by: area * ratio / perimeter.
            val grow = count * unclip / (2 * (w + h))
            boxes.add(OcrBox(max(0f, x0 - grow), max(0f, y0 - grow), min(width.toFloat(), x1 + grow),
                min(height.toFloat(), y1 + grow), score))
        }
        return boxes
    }
}

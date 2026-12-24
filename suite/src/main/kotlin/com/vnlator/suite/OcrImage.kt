package com.vnlator.suite

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Picture handling for [OcrReader]: scaling and conversion to the planar floats the models take. */
internal object OcrImage {
    /**
     * The part [x0, x1) x [y0, y1) of [src] scaled to [width] x [height]. Each output pixel is the mean of the source
     * area it covers (bilinear when enlarging), so thin strokes of small text survive shrinking.
     */
    fun scale(src: Frame, x0: Int, y0: Int, x1: Int, y1: Int, width: Int, height: Int): Frame {
        val xs = Weights(x0, x1, width)
        val ys = Weights(y0, y1, height)
        val out = IntArray(width * height)
        val sw = src.width
        val px = src.pixels
        for (y in 0 until height) {
            for (x in 0 until width) {
                var r = 0f
                var g = 0f
                var b = 0f
                for (j in ys.start[y] until ys.start[y + 1]) {
                    val row = ys.index[j] * sw
                    val wy = ys.weight[j]
                    for (i in xs.start[x] until xs.start[x + 1]) {
                        val p = px[row + xs.index[i]]
                        val w = wy * xs.weight[i]
                        r += ((p shr 16) and 255) * w
                        g += ((p shr 8) and 255) * w
                        b += (p and 255) * w
                    }
                }
                out[y * width + x] = (255 shl 24) or ((r + 0.5f).toInt().coerceAtMost(255) shl 16) or
                    ((g + 0.5f).toInt().coerceAtMost(255) shl 8) or (b + 0.5f).toInt().coerceAtMost(255)
            }
        }
        return Frame(width, height, out)
    }

    /** The part [x0, x1) x [y0, y1) of [src] turned by a quarter. */
    fun turn(src: Frame, x0: Int, y0: Int, x1: Int, y1: Int, clockwise: Boolean): Frame {
        val w = x1 - x0
        val h = y1 - y0
        val out = IntArray(w * h)
        for (y in 0 until w) for (x in 0 until h) {
            val sx = if (clockwise) y else w - 1 - y
            val sy = if (clockwise) h - 1 - x else x
            out[y * h + x] = src.pixels[(y0 + sy) * src.width + x0 + sx]
        }
        return Frame(h, w, out)
    }

    /**
     * A column of upright characters laid out as a line: cut into [n] pieces, each cut moved to the calmest row near
     * it (the space between two characters), and put side by side.
     */
    fun unstack(src: Frame, x0: Int, y0: Int, x1: Int, y1: Int, n: Int): Frame {
        val w = x1 - x0
        val h = y1 - y0
        fun spread(y: Int): Int {
            var low = 255 * 3
            var high = 0
            for (x in x0 until x1) {
                val p = src.pixels[y * src.width + x]
                val v = (p shr 16 and 255) + (p shr 8 and 255) + (p and 255)
                low = min(low, v)
                high = max(high, v)
            }
            return high - low
        }
        val cuts = IntArray(n + 1) { it * h / n }
        val reach = h / n / 4
        for (i in 1 until n) {
            var best = cuts[i]
            for (y in max(1, cuts[i] - reach)..min(h - 1, cuts[i] + reach)) if (spread(y0 + y) < spread(y0 + best)) best = y
            cuts[i] = best
        }
        val tall = (1..n).maxOf { cuts[it] - cuts[it - 1] }
        val out = IntArray(w * n * tall)
        for (i in 0 until n) for (y in 0 until tall) {
            // Short pieces repeat their last row, which is background.
            val sy = y0 + min(cuts[i] + y, cuts[i + 1] - 1)
            src.pixels.copyInto(out, y * w * n + i * w, sy * src.width + x0, sy * src.width + x1)
        }
        return Frame(w * n, tall, out)
    }

    /** For each output position the source positions and their shares (which add up to 1). */
    private class Weights(from: Int, to: Int, count: Int) {
        val start = IntArray(count + 1)
        var index = IntArray(count * 4)
        var weight = FloatArray(count * 4)

        init {
            val step = (to - from).toDouble() / count
            var n = 0
            fun add(i: Int, w: Float) {
                if (n == index.size) {
                    index = index.copyOf(n * 2)
                    weight = weight.copyOf(n * 2)
                }
                index[n] = i.coerceIn(from, to - 1)
                weight[n++] = w
            }
            for (o in 0 until count) {
                start[o] = n
                if (step > 1.0) {
                    val a = from + o * step
                    val b = a + step
                    var i = floor(a).toInt()
                    while (i < b - 1e-9) {
                        add(i, ((min(b, i + 1.0) - max(a, i.toDouble())) / step).toFloat())
                        i++
                    }
                } else {
                    val c = from + (o + 0.5) * step - 0.5
                    val i = floor(c).toInt()
                    val f = (c - i).toFloat()
                    add(i, 1 - f)
                    add(i + 1, f)
                }
            }
            start[count] = n
        }
    }

    /**
     * [image] as 3 planes (blue, green, red, as PaddleOCR was trained) of [width] x [height] values
     * ((value/255)^gamma - mean) / std (gamma below 1
     * brightens dark parts). The picture sits at the top left; the rest stays 0.
     */
    fun planes(image: Frame, width: Int, height: Int, mean: FloatArray, std: FloatArray, gamma: Float = 1f): FloatArray {
        val out = FloatArray(3 * width * height)
        val tables = Array(3) { c -> FloatArray(256) { v -> ((v / 255f).pow(gamma) - mean[c]) / std[c] } }
        val size = width * height
        for (y in 0 until min(height, image.height)) {
            for (x in 0 until min(width, image.width)) {
                val p = image.pixels[y * image.width + x]
                val o = y * width + x
                out[o] = tables[0][p and 255]
                out[size + o] = tables[1][(p shr 8) and 255]
                out[2 * size + o] = tables[2][(p shr 16) and 255]
            }
        }
        return out
    }
}

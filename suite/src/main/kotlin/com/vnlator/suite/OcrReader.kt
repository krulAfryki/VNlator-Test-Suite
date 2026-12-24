package com.vnlator.suite

import java.io.File
import java.text.Normalizer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * [TextReader] with the PP-OCR mobile models (PaddleOCR, Apache 2.0) on ONNX Runtime: a detector finds lines of text,
 * a recognizer reads each of them. Horizontal text only. The models load on the first [read]. When a model or the
 * ONNX Runtime library is missing, [read] returns an empty list and says so once.
 */
class OcrReader(
    private val models: (String) -> ByteArray?,
    private val options: Options = Options(),
    private val log: (String) -> Unit = ::println,
) : TextReader {

    constructor(directory: File, options: Options = Options()) :
        this({ name -> File(directory, name).takeIf { it.isFile }?.readBytes() }, options)

    data class Options(
        /** The game needs the processor too. */
        val threads: Int = 2,
        /** Longest side of the picture given to the detector; larger pictures are shrunk to it. */
        val side: Int = 960,
        /**
         * Longest side of the second look, taken when the first found fewer than [enoughBoxes] lines or the picture
         * is dark; 0 = never. The detector then sees a brightened picture, which shows dim menu buttons.
         */
        val retrySide: Int = 1280,
        val enoughBoxes: Int = 3,
        /** At most this many lines of one picture are read, the largest first. */
        val maxBoxes: Int = 48,
        val threshold: Float = 0.3f,
        val boxThreshold: Float = 0.5f,
        val unclip: Float = 1.4f,
        /** Lines read with less confidence than this are dropped. */
        val minScore: Float = 0.5f,
    )

    private class Loaded(val detector: OcrNet, val recognizer: OcrNet, val characters: List<String>)

    private var loaded: Loaded? = null
    private var broken = false
    private var closed = false

    @Synchronized
    override fun read(frame: Frame): List<TextBox> {
        val nets = load() ?: return emptyList()
        if (frame.width < 8 || frame.height < 8 || frame.pixels.size < frame.width * frame.height) return emptyList()
        return try {
            var lines = look(nets, frame, options.side)
            val again = options.retrySide > 0 && !isFlat(frame) &&
                (lines.size < options.enoughBoxes || brightness(frame) < DARK)
            if (again) lines = merge(lines, look(nets, frame, options.retrySide, RETRY_GAMMA))
            lines.sortedWith(compareBy({ it.top }, { it.left }))
        } catch (e: Exception) {
            log("OCR failed on a ${frame.width}x${frame.height} picture: $e")
            emptyList()
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        loaded?.let {
            it.detector.close()
            it.recognizer.close()
        }
        loaded = null
    }

    private fun load(): Loaded? {
        if (loaded != null || broken || closed) return loaded
        var detector: OcrNet? = null
        var recognizer: OcrNet? = null
        try {
            val det = models(DETECTOR) ?: return fail("model $DETECTOR is missing")
            detector = OrtNet(det, options.threads)
            val rec = models(RECOGNIZER) ?: return fail("model $RECOGNIZER is missing").also { detector.close() }
            recognizer = OrtNet(rec, options.threads)
            val list = recognizer.characters() ?: error("the recognizer has no character list")
            // Class 0 is the CTC blank; the list is followed by the space.
            val characters = ArrayList<String>()
            characters.add("")
            characters.addAll(list.removeSuffix("\n").split('\n'))
            characters.add(" ")
            loaded = Loaded(detector, recognizer, characters)
        } catch (e: Throwable) {
            // Includes UnsatisfiedLinkError and NoClassDefFoundError: an APK or host without the library.
            detector?.close()
            recognizer?.close()
            fail(e.toString())
        }
        return loaded
    }

    private fun fail(reason: String): Loaded? {
        broken = true
        log("OCR not available: $reason")
        return null
    }

    private fun look(nets: Loaded, frame: Frame, side: Int, gamma: Float = 1f): List<TextBox> {
        // A small picture is enlarged up to twice for the second look; small text needs the pixels.
        val scale = min(side.toFloat() / max(frame.width, frame.height), if (side > options.side) 2f else 1f)
        val w = max(32, (frame.width * scale).roundToInt())
        val h = max(32, (frame.height * scale).roundToInt())
        val image = if (w == frame.width && h == frame.height) frame
        else OcrImage.scale(frame, 0, 0, frame.width, frame.height, w, h)
        // The detector takes sides that are multiples of 32; the rest is padding.
        val width = (w + 31) / 32 * 32
        val height = (h + 31) / 32 * 32
        val out = nets.detector.run(OcrImage.planes(image, width, height, DETECTOR_MEAN, DETECTOR_STD, gamma), height, width)
        val boxes = OcrBoxes.find(out.data, width, height, options.threshold, options.boxThreshold, options.unclip)
            .sortedByDescending { (it.right - it.left) * (it.bottom - it.top) }.take(options.maxBoxes)
        val lines = ArrayList<TextBox>()
        for (box in boxes) {
            val x0 = (box.left * frame.width / w).toInt().coerceIn(0, frame.width - 1)
            val y0 = (box.top * frame.height / h).toInt().coerceIn(0, frame.height - 1)
            val x1 = kotlin.math.ceil(box.right * frame.width / w).toInt().coerceIn(x0 + 1, frame.width)
            val y1 = kotlin.math.ceil(box.bottom * frame.height / h).toInt().coerceIn(y0 + 1, frame.height)
            val (text, score) = recognize(nets, frame, x0, y0, x1, y1)
            if (text.isEmpty() || score < options.minScore) continue
            lines.add(TextBox(text, x0.toFloat() / frame.width, y0.toFloat() / frame.height,
                x1.toFloat() / frame.width, y1.toFloat() / frame.height, score))
        }
        return lines
    }

    private fun recognize(nets: Loaded, frame: Frame, x0: Int, y0: Int, x1: Int, y1: Int): Pair<String, Float> {
        val w = ((x1 - x0) * HEIGHT.toFloat() / (y1 - y0)).roundToInt().coerceIn(8, MAX_WIDTH)
        val line = OcrImage.scale(frame, x0, y0, x1, y1, w, HEIGHT)
        val width = max(w, MIN_WIDTH)
        val out = nets.recognizer.run(OcrImage.planes(line, width, HEIGHT, HALF, HALF), HEIGHT, width)
        return decode(out.data, out.shape[1].toInt(), out.shape[2].toInt(), nets.characters)
    }

    /** CTC: the best class of each step, repeats and blanks removed. The score is the mean of the kept steps. */
    private fun decode(data: FloatArray, steps: Int, classes: Int, characters: List<String>): Pair<String, Float> {
        val text = StringBuilder()
        var sum = 0f
        var count = 0
        var last = 0
        for (step in 0 until steps) {
            var best = 0
            var value = data[step * classes]
            for (c in 1 until classes) {
                val v = data[step * classes + c]
                if (v > value) {
                    value = v
                    best = c
                }
            }
            if (best != 0 && best != last && best < characters.size) {
                text.append(characters[best])
                sum += value
                count++
            }
            last = best
        }
        return text.toString().trim() to if (count == 0) 0f else sum / count
    }

    /** A picture of one colour (black, white, a fade) has no text worth a second look. */
    private fun isFlat(frame: Frame): Boolean {
        var low = 255
        var high = 0
        samples(frame) {
            low = min(low, it)
            high = max(high, it)
        }
        return high - low < 24
    }

    private fun brightness(frame: Frame): Int {
        var sum = 0L
        var count = 0
        samples(frame) {
            sum += it
            count++
        }
        return (sum / max(1, count)).toInt()
    }

    /** The luminance of some 20000 pixels spread over the picture. */
    private inline fun samples(frame: Frame, use: (Int) -> Unit) {
        val step = max(1, frame.width * frame.height / 20000) or 1
        var i = 0
        while (i < frame.width * frame.height) {
            val p = frame.pixels[i]
            use((((p shr 16) and 255) + 2 * ((p shr 8) and 255) + (p and 255)) / 4)
            i += step
        }
    }

    /** The lines of the first look, and those of the second that cover another place. */
    private fun merge(first: List<TextBox>, second: List<TextBox>): List<TextBox> {
        val kept = ArrayList(first)
        for (box in second) {
            val covered = kept.any {
                val w = min(it.right, box.right) - max(it.left, box.left)
                val h = min(it.bottom, box.bottom) - max(it.top, box.top)
                w > 0 && h > 0 && w * h > 0.5f * min((it.right - it.left) * (it.bottom - it.top),
                    (box.right - box.left) * (box.bottom - box.top))
            }
            if (!covered) kept.add(box)
        }
        return kept
    }

    companion object {
        const val DETECTOR = "det.onnx"
        const val RECOGNIZER = "rec.onnx"

        private const val HEIGHT = 48
        private const val MIN_WIDTH = 48
        private const val MAX_WIDTH = 1600
        private const val RETRY_GAMMA = 0.5f
        private const val DARK = 70
        private val DETECTOR_MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val DETECTOR_STD = floatArrayOf(0.229f, 0.224f, 0.225f)
        private val HALF = floatArrayOf(0.5f, 0.5f, 0.5f)

        /**
         * Text made comparable: full width to half width (and half-width kana to full), lower case, no spaces or
         * punctuation, and characters the recognizer confuses folded into one (small kana to large, dash-like marks
         * and the kanji one to the long vowel mark, look-alike kanji and katakana). Use it on both sides of a match.
         */
        fun normalize(text: String): String {
            val folded = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
            val out = StringBuilder(folded.length)
            for (c in folded) {
                val alike = ALIKE[c]
                when {
                    alike != null -> out.append(alike)
                    Character.isLetterOrDigit(c) -> out.append(c)
                }
            }
            return out.toString()
        }

        private val ALIKE: Map<Char, Char> = HashMap<Char, Char>().apply {
            fun fold(from: String, to: String) = from.forEachIndexed { i, c -> put(c, to[i]) }
            fold("ぁぃぅぇぉっゃゅょゎァィゥェォッャュョヮヵヶ", "あいうえおつやゆよわアイウエオツヤユヨワカケ")
            "一-‐‑‒–—―−─━ｰ~〜".forEach { put(it, 'ー') }
            // Kanji and katakana (and hiragana) that look the same.
            fold("力口工夕二卜八", "カロエタニトハ")
            fold("へべぺりッ", "ヘベペリツ")
            put('0', 'o')
            put('×', 'x')
            // The multilingual recognizer sometimes answers Japanese kanji with the simplified Chinese one.
            fold("适终续设读记录开闭变选项环话统进戏继结动画语这", "適終続設読記録開閉変選項環話統進戯継結動画語這")
        }
    }
}

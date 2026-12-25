package com.vnlator.suite

import java.io.File
import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * [TextReader] with the PP-OCR mobile models (PaddleOCR, Apache 2.0) on ONNX Runtime: a detector finds lines of text,
 * a recognizer reads each of them; a line that runs downwards is turned or unstacked first. The models load on the first [read]. When a model or the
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
            var read = recognize(nets, frame, x0, y0, x1, y1)
            // Somewhat taller than wide and hardly anything in it: perhaps a short column with small print beside it.
            val tall = (y1 - y0).toFloat() / (x1 - x0)
            if (tall > TALL && tall < SENTENCE || tall > UPRIGHT && tall <= TALL && read.text.length < 2) read = downwards(nets, frame, x0, y0, x1, y1, read)
            val (text, score) = read
            if (text.isEmpty() || score < options.minScore) continue
            val line = TextBox(text, x0.toFloat() / frame.width, y0.toFloat() / frame.height,
                x1.toFloat() / frame.width, y1.toFloat() / frame.height, score)
            line.at = read.at?.let { at -> FloatArray(at.size) { (x0 + at[it] * (x1 - x0)) / frame.width } }
            lines.add(line)
        }
        return joinColumns(lines, frame.width, frame.height)
    }

    /**
     * A tall box: upright characters one below the other (Japanese and Chinese menus) or a line lying on its side.
     * Every way of reading it is tried; the surest answer wins.
     */
    private fun downwards(nets: Loaded, frame: Frame, x0: Int, y0: Int, x1: Int, y1: Int, plain: Line): Line {
        fun unstacked(): List<() -> Frame> = intArrayOf(x1, x1 - (x1 - x0) / 4).flatMap { right ->
            val n = ((y1 - y0).toFloat() / (right - x0)).roundToInt().coerceIn(2, 12)
            listOf(n, n + 1).map { count -> { OcrImage.unstack(frame, x0, y0, right, y1, count) } }
        }
        val turned = listOf(false, true).map { clockwise -> { OcrImage.turn(frame, x0, y0, x1, y1, clockwise) } }
        // A long thin box is more likely a line on its side.
        val views = if (y1 - y0 > 3 * (x1 - x0)) turned + unstacked() else unstacked() + turned
        var best = plain
        fun worth(r: Line) = if (r.text.length >= 2) r.score else r.score * 0.6f
        for (view in views) {
            // Sure enough: the other ways are not worth their time.
            if (worth(best) >= SURE) break
            val line = view()
            // Its character positions are not those of the box.
            val r = recognize(nets, line, 0, 0, line.width, line.height).copy(at = null)
            if (worth(r) > worth(best)) best = r
        }
        return best
    }

    /** Characters read one by one that stand in a column are one word. */
    private fun joinColumns(lines: List<TextBox>, width: Int, height: Int): List<TextBox> {
        fun single(b: TextBox) = b.text.length <= 2 && b.text.all { it.code >= 0x3000 } &&
            (b.bottom - b.top) * height < 1.8f * (b.right - b.left) * width
        val out = ArrayList<TextBox>()
        for (box in lines.sortedBy { it.top }) {
            val i = out.indexOfLast { a ->
                val w = (a.right - a.left) * width
                val gap = (box.top - a.bottom) * height
                single(box) && a.text.all { it.code >= 0x3000 } && abs(a.centerX - box.centerX) * width < 0.35f * w &&
                    (box.right - box.left) * width in 0.35f * w..1.3f * w &&
                    gap > -0.3f * w && gap < 0.6f * w
            }
            if (i < 0) out.add(box) else out[i] = out[i].let {
                TextBox(it.text + box.text, min(it.left, box.left), it.top, max(it.right, box.right), box.bottom, min(it.score, box.score))
            }
        }
        return out
    }

    /** What was read in a box; [at]: the centre of each character, as fractions of the box's width. */
    private data class Line(val text: String, val score: Float, val at: FloatArray?)

    private fun recognize(nets: Loaded, frame: Frame, x0: Int, y0: Int, x1: Int, y1: Int): Line {
        val w = ((x1 - x0) * HEIGHT.toFloat() / (y1 - y0)).roundToInt().coerceIn(8, MAX_WIDTH)
        val line = OcrImage.scale(frame, x0, y0, x1, y1, w, HEIGHT)
        val width = max(w, MIN_WIDTH)
        val out = nets.recognizer.run(OcrImage.planes(line, width, HEIGHT, HALF, HALF), HEIGHT, width)
        val steps = out.shape[1].toInt()
        val read = decode(out.data, steps, out.shape[2].toInt(), nets.characters)
        // The steps cover the padded line from left to right.
        return read.copy(at = read.at?.let { at -> FloatArray(at.size) { ((at[it] + 0.5f) / steps * width / w).coerceIn(0f, 1f) } })
    }

    /** CTC: the best class of each step, repeats and blanks removed. The score is the mean of the kept steps. */
    private fun decode(data: FloatArray, steps: Int, classes: Int, characters: List<String>): Line {
        val text = StringBuilder()
        val at = ArrayList<Int>()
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
                repeat(characters[best].length) { at.add(step) }
                sum += value
                count++
            }
            last = best
        }
        val raw = text.toString()
        val trimmed = raw.trim()
        val from = raw.length - raw.trimStart().length
        return Line(trimmed, if (count == 0) 0f else sum / count, FloatArray(trimmed.length) { at[from + it].toFloat() })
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
        /** Height over width from which a box is read as running downwards. */
        private const val TALL = 1.5f
        private const val UPRIGHT = 1.15f
        /** A column this long is a sentence of the story: not worth reading every way. */
        private const val SENTENCE = 7f
        private const val SURE = 0.97f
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

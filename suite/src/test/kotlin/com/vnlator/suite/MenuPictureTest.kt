package com.vnlator.suite

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.zip.InflaterInputStream

/**
 * Title menus that are hard to read, through the real models: a thin pale menu in a band under a bright sky and a
 * menu written downwards, right to left. The lettering is stored as 4-bit coverage (Noto Sans CJK and Ume, drawn
 * once); colours and background are made here. Skipped like [OcrReaderTest] where the models were not fetched.
 */
class MenuPictureTest {
    private val models = File("src/main/assets/testlab/ocr")

    @Test fun thinPaleMenuStartsWithStart() {
        val picture = picture("pale-menu") { x, y ->
            // Sky fading to white, and the pale band the menu sits in.
            val sky = y / 720f
            if (y in 600..690) rgb(232, 240, 248) else rgb((40 + 190 * sky).toInt(), (130 + 110 * sky).toInt(), 245)
        }
        firstClick(picture, rgb(90, 176, 240)) { x, y ->
            assertTrue("Start, not $x,$y", x in 0.25f..0.32f && y in 0.87f..0.95f)
        }
    }

    @Test fun verticalMenuStartsAtTheRight() {
        val picture = picture("vertical-menu") { _, y -> rgb(10 + y / 12, 8, 30) }
        val words = firstClick(picture, rgb(245, 245, 245)) { x, y ->
            assertTrue("開始, not $x,$y", x in 0.64f..0.69f && y in 0.58f..0.70f)
        }
        for (word in listOf("開始", "記録集")) {
            assertTrue("$word not in $words", words.any { PlayerWords.match(it, PlayerWords.normalize(word)) == 2 })
        }
    }

    /** The first click of the player on a still picture; returns the words it read. */
    private fun firstClick(background: IntArray, ink: Int, check: (Float, Float) -> Unit): List<String> {
        assumeTrue("no models", File(models, OcrReader.DETECTOR).isFile && File(models, OcrReader.RECOGNIZER).isFile)
        assumeTrue("no ONNX Runtime for the host", runCatching { Class.forName("ai.onnxruntime.OrtEnvironment") }.isSuccess)
        val frame = Frame(1280, 720, composed(background, ink))
        OcrReader(models).use { reader ->
            val player = AutoPlayer(reader, ocrExecutor = java.util.concurrent.Executor { it.run() })
            var t = 1000L
            while (t < 30_000) {
                val step = player.step(frame, Signals(t, windowSeen = true, alive = true))
                val click = step.acts.filterIsInstance<Act.Click>().firstOrNull()
                if (click != null) {
                    check(click.x, click.y)
                    return player.lastBoxes.map { it.text }
                }
                t += step.waitMs
            }
        }
        throw AssertionError("nothing was clicked")
    }

    private lateinit var coverage: ByteArray

    private fun picture(name: String, background: (Int, Int) -> Int): IntArray {
        coverage = InflaterInputStream(javaClass.getResourceAsStream("/$name.a4z")!!).use { it.readBytes() }
        return IntArray(1280 * 720) { background(it % 1280, it / 1280) }
    }

    private fun composed(background: IntArray, ink: Int) = IntArray(background.size) { i ->
        val a = coverage[i].toInt()
        val p = background[i]
        fun mix(shift: Int) = ((p shr shift and 255) * (15 - a) + (ink shr shift and 255) * a) / 15
        rgb(mix(16), mix(8), mix(0))
    }

    private fun rgb(r: Int, g: Int, b: Int) = -0x1000000 or (r shl 16) or (g shl 8) or b
}

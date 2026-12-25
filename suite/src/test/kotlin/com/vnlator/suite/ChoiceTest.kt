package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/** A choice over a painted street with shop signs, a date, a title bar, a row of buttons and falling snow. */
class StreetGame(private val options: List<String> = listOf("Wait for the bus", "Walk home"), private val boxed: Boolean = true) {
    var screen = "story"
    var line = 0
    var picked = -1
    val stray = ArrayList<Pair<Float, Float>>()
    private var now = 0L
    private var ctrl = false
    private var lastLine = 0L
    var pointerX = 0f
    var pointerY = 0f

    private fun top(i: Int) = 0.28f + i * 0.16f
    private fun option(x: Float, y: Float) = options.indices.firstOrNull { x in 0.2f..0.8f && y in top(it)..top(it) + 0.09f } ?: -1

    fun apply(acts: List<Act>) {
        for (a in acts) when (a) {
            is Act.Move -> { pointerX = a.x; pointerY = a.y }
            is Act.Click -> {
                pointerX = a.x; pointerY = a.y
                if (screen == "story") next()
                else if (screen == "choice") {
                    val i = option(a.x, a.y)
                    if (i >= 0) { picked = i; screen = "after" } else if (a.y < 0.7f) stray.add(a.x to a.y)
                }
            }
            is Act.Press -> if (a.key == Key.CTRL) ctrl = true
            is Act.Release -> if (a.key == Key.CTRL) ctrl = false
            is Act.Tap -> if (a.key == Key.ENTER && screen == "story") next()
            else -> {}
        }
    }

    private fun next() {
        line++
        lastLine = now
        if (line == 12) screen = "choice"
    }

    fun frame(time: Long): Frame {
        now = time
        if (screen == "story" && ctrl && now - lastLine > 80) next()
        val c = Canvas().scenery(3)
        // Signs.
        c.fill(0.72f, 0.12f, 0.8f, 0.2f, 0xD04040).fill(0.12f, 0.55f, 0.24f, 0.62f, 0xC0C060)
        c.fill(0.03f, 0.72f, 0.97f, 0.97f, 0x101030)
        for (i in 0 until 30) if ((line * 7 + i * 3) % 5 < 3) c.fill(0.08f + i * 0.028f, 0.8f, 0.1f + i * 0.028f, 0.86f, 0xF0F0F0)
        if (screen == "choice" && boxed) for (i in options.indices) {
            val lit = option(pointerX, pointerY) == i
            c.fill(0.2f, top(i), 0.8f, top(i) + 0.09f, if (lit) 0x8080C0 else 0x202850)
        }
        // Snow, also over the text window's edge.
        for (i in 0 until 60) {
            val x = ((i * 61) % 100) / 100f
            val y = (((i * 37) + time / 40) % 100) / 100f
            if (y < 0.7f) c.fill(x, y, x + 0.012f, y + 0.02f, 0xFFFFFF)
        }
        return c.frame()
    }

    private fun box(text: String, x: Float, y: Float, w: Float, h: Float) = TextBox(text, x - w / 2, y - h / 2, x + w / 2, y + h / 2, 0.95f)

    fun boxes(): List<TextBox> {
        val boxes = arrayListOf(
            box("Snowfall", 0.08f, 0.02f, 0.1f, 0.03f),
            box("February 6th", 0.1f, 0.1f, 0.14f, 0.05f),
            box("座星所", 0.76f, 0.16f, 0.09f, 0.07f),
            box("茂", 0.32f, 0.13f, 0.04f, 0.07f),
            box("酒", 0.5f, 0.12f, 0.05f, 0.07f),
            box("AUTO Q. SAVE Q.LOAD SYSTEM", 0.75f, 0.73f, 0.4f, 0.035f),
            box("Is there a reason he never talks about it, line $line", 0.48f, 0.83f, 0.8f, 0.055f),
            box("to anyone here?", 0.2f, 0.9f, 0.24f, 0.055f))
        if (screen == "choice") for (i in options.indices) boxes.add(box(options[i], 0.5f, top(i) + 0.045f, 0.2f + 0.02f * i, 0.055f))
        return boxes
    }

    fun play(player: AutoPlayer, limit: Long = 90_000) {
        var t = 1000L
        while (t < limit && picked < 0) {
            val step = player.step(frame(t), Signals(t, windowSeen = true, alive = true))
            apply(step.acts)
            t += step.waitMs
        }
    }
}

class ChoiceTest {
    private fun inStory(game: StreetGame): AutoPlayer {
        val reader = object : TextReader { override fun read(frame: Frame) = game.boxes() }
        val player = AutoPlayer(reader, ocrExecutor = Executor { it.run() })
        player.startInStory()
        return player
    }

    @Test fun clicksAChoiceBoxAndNotTheSigns() {
        val game = StreetGame()
        game.play(inStory(game))
        assertEquals(0, game.picked)
        assertTrue("clicked beside the options: ${game.stray}", game.stray.isEmpty())
    }

    @Test fun optionsWithoutBoxes() {
        val game = StreetGame(boxed = false)
        game.play(inStory(game))
        assertEquals(0, game.picked)
    }

    @Test fun aSingleOption() {
        val game = StreetGame(options = listOf("Open the door"))
        game.play(inStory(game))
        assertEquals(0, game.picked)
    }

    private fun box(text: String, x: Float, y: Float) = TextBox(text, x - 0.1f, y - 0.025f, x + 0.1f, y + 0.025f, 0.95f)

    @Test fun sideBySideBottomAndLeftAligned() {
        assertEquals(2, ChoiceFinder().find(listOf(box("Yes, go", 0.3f, 0.45f), box("No, stay", 0.7f, 0.45f)), null)[0].boxes.size)
        assertEquals(2, ChoiceFinder().find(listOf(box("Upstairs", 0.5f, 0.75f), box("Downstairs", 0.5f, 0.88f)), null)[0].boxes.size)
        val left = listOf("The park", "The library", "The roof").mapIndexed { i, s -> box(s, 0.2f, 0.2f + i * 0.12f) }
        assertEquals(3, ChoiceFinder().find(left, null)[0].boxes.size)
    }

    @Test fun wordsThatStayAreArt() {
        val finder = ChoiceFinder()
        val signs = listOf(box("BAKERY", 0.5f, 0.2f), box("HOTEL", 0.5f, 0.4f))
        for (i in 0..3) finder.observe(signs + TextBox("A rather long line of the story number $i", 0.1f, 0.8f, 0.9f, 0.86f, 1f))
        assertTrue(finder.find(signs, null).isEmpty())
    }
}

package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/** Title menus the player only partly understands, or whose entries answer only to some kinds of input. */
class MenuRuleTest {
    private fun box(text: String, x: Float, y: Float, w: Float = 0.06f, h: Float = 0.04f) =
        TextBox(text, x - w / 2, y - h / 2, x + w / 2, y + h / 2, 0.99f)

    private val atOnce = Executor { it.run() }

    /** A still (or [animated]) title; leaves it when [accepts] says so of what was sent. */
    private class Title(val animated: Boolean = false, val accepts: (Act, Pair<Float, Float>) -> Boolean) {
        val sent = ArrayList<Act>()
        var left = false
        var pointer = 0f to 0f
        private var frames = 0

        fun frame(): Frame {
            val c = Canvas()
            if (left) return c.scenery(9).frame()
            c.scenery(1)
            // Something that never stands still, like the sails of a mill.
            if (animated) {
                val at = 0.05f + (frames++ % 8) * 0.1f
                c.fill(at, 0.05f, at + 0.08f, 0.35f, 0xFFFFFF)
            }
            return c.frame()
        }

        fun apply(acts: List<Act>) {
            for (a in acts) {
                if (a is Act.Move) pointer = a.x to a.y
                if (a is Act.Click) pointer = a.x to a.y
                if (a is Act.Click || a is Act.Tap) {
                    sent.add(a)
                    if (accepts(a, pointer)) left = true
                }
            }
        }
    }

    private fun run(game: Title, player: AutoPlayer, limit: Long = 60_000, after: (Long) -> Unit = {}): Long {
        var t = 1000L
        while (t < limit && !game.left) {
            val step = player.step(game.frame(), Signals(t, windowSeen = true, alive = true))
            game.apply(step.acts)
            t += step.waitMs.coerceAtLeast(100)
            after(t)
        }
        return t
    }

    private fun reader(boxes: List<TextBox>) = object : TextReader {
        // The whole picture only: the enlarged bands of a closer look show the same words.
        override fun read(frame: Frame) = if (frame.width == 320) boxes else emptyList()
    }

    private val menu = listOf(box("Start", 0.3f, 0.9f), box("Load", 0.4f, 0.9f), box("Config", 0.5f, 0.9f), box("Exit", 0.7f, 0.9f))
    private fun on(p: Pair<Float, Float>, x: Float, y: Float) = kotlin.math.abs(p.first - x) < 0.04f && kotlin.math.abs(p.second - y) < 0.04f

    @Test fun aReadingSlowerThanTheAnimationIsStillUsed() {
        val game = Title(animated = true) { a, p -> a is Act.Click && on(p, 0.3f, 0.9f) }
        var pending: Runnable? = null
        var since = 0L
        var now = 0L
        val player = AutoPlayer(reader(menu), ocrExecutor = Executor { pending = it; since = now })
        // Six seconds for one reading, as on a busy phone.
        run(game, player) {
            now = it
            if (pending != null && it - since >= 6000) pending!!.run().also { pending = null }
        }
        assertTrue("sent ${game.sent}", game.left)
    }

    @Test fun holdsLongerWhenAClickDoesNothing() {
        val game = Title { a, p -> a is Act.Click && a.holdMs > 300 && on(p, 0.3f, 0.9f) }
        run(game, AutoPlayer(reader(menu), ocrExecutor = atOnce))
        assertTrue("sent ${game.sent}", game.left)
    }

    @Test fun usesTheKeyboardAndNeverAnotherEntry() {
        val game = Title { a, p -> a is Act.Tap && a.key == Key.ENTER && on(p, 0.3f, 0.9f) }
        run(game, AutoPlayer(reader(menu), ocrExecutor = atOnce))
        assertTrue("sent ${game.sent}", game.left)
        for (click in game.sent.filterIsInstance<Act.Click>()) {
            val p = click.x to click.y
            assertTrue("loaded or left: $click", !on(p, 0.4f, 0.9f) && !on(p, 0.7f, 0.9f))
        }
    }

    @Test fun takesThePlaceBeforeLoadWhenStartIsNotRead() {
        val game = Title { a, p -> a is Act.Click && on(p, 0.3f, 0.9f) }
        run(game, AutoPlayer(reader(menu.drop(1)), ocrExecutor = atOnce))
        assertTrue("sent ${game.sent}", game.left)
    }

    @Test fun takesAnUnknownWordBeforeTheKnownOnesRightToLeft() {
        fun column(text: String, x: Float) = box(text, x, 0.65f, 0.035f, 0.14f)
        val boxes = listOf(column("旅立ち", 0.66f), column("覚書", 0.55f), column("設定", 0.44f), column("出口", 0.33f))
        val game = Title { a, p -> a is Act.Click && on(p, 0.66f, 0.65f) }
        run(game, AutoPlayer(reader(boxes), ocrExecutor = atOnce))
        assertTrue("sent ${game.sent}", game.left)
        assertEquals(1, game.sent.size)
    }

    /** A column of small buttons written downwards at the side of the text window. */
    @Test fun aToolbarAtTheSideIsNoTitle() {
        fun tool(text: String, y: Float) = box(text, 0.1f, y, 0.02f, 0.08f)
        val boxes = listOf(tool("保存", 0.2f), tool("読込", 0.3f), tool("早送", 0.4f), tool("終了", 0.8f))
        val game = Title { _, _ -> false }
        run(game, AutoPlayer(reader(boxes), ocrExecutor = atOnce), 20_000)
        for (click in game.sent.filterIsInstance<Act.Click>()) assertTrue("clicked a button: $click", click.x > 0.2f)
    }

    @Test fun readsAfreshAfterAPersonPlayed() {
        val game = Title { _, _ -> false }
        val player = AutoPlayer(reader(menu), ocrExecutor = atOnce)
        run(game, player, 3000)
        assertTrue(player.lastBoxes.any { it.text == "Start" && it.chosen })
        player.reset()
        val count = game.sent.size
        var release = false
        var t = 3000L
        while (t < 8000 && game.sent.size == count) {
            val step = player.step(game.frame(), Signals(t, windowSeen = true, alive = true))
            release = release || Act.Release(Key.CTRL) in step.acts
            game.apply(step.acts)
            t += step.waitMs
        }
        assertTrue("control released", release)
        assertTrue("start clicked again", game.sent.size > count)
        assertNotNull(player.doing)
    }

    @Test fun probeTriesLetteringFirstAndSweepsSideways() {
        val thumb = Thumb.of(Canvas().fill(0.45f, 0.85f, 0.47f, 0.89f, 0xFFFFFF).fill(0.49f, 0.85f, 0.51f, 0.89f, 0xFFFFFF).frame())
        val blobs = ScreenAnalysis.textBlobs(thumb)
        assertTrue("$blobs", blobs.any { it.first in 0.44f..0.52f && it.second in 0.83f..0.91f })
        val probe = HoverProbe(false, first = listOf(0.3f to 0.9f))
        val places = ArrayList<Act.Move>()
        repeat(14) { probe.next(thumb)?.filterIsInstance<Act.Move>()?.let { places.addAll(it) } }
        assertEquals(Act.Move(0.3f, 0.9f), places.first())
        assertTrue("a row is swept: $places", places.zipWithNext().any { (a, b) -> a.y == b.y && a.x < b.x })
    }
}

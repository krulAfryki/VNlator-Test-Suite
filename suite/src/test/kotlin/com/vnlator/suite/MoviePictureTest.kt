package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** An 800x600 window with its title bar on an empty 1280x720 desktop, drawn at the size the player gets. */
private object Window {
    const val LEFT = 60
    const val TOP = 18
    const val WIDTH = 200
    const val HEIGHT = 150

    fun frame(pixel: (x: Int, y: Int) -> Int): Canvas {
        val c = Canvas()
        for (y in TOP - 6 until TOP) for (x in LEFT until LEFT + WIDTH) c.pixels[y * c.width + x] = rgb(if (x < LEFT + 30) 200 else 40)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) c.pixels[(TOP + y) * c.width + LEFT + x] = pixel(x, y)
        return c
    }

    fun rgb(v: Int) = 0xFF000000.toInt() or (v * 0x010101)

    /** Blocks of different brightness with flat parts between them, like drawn art. */
    fun art(x: Int, y: Int, seed: Int = 0): Int {
        val bx = Math.floorDiv(x, 14)
        val by = Math.floorDiv(y, 14)
        val h = ((bx * 73856093) xor (by * 19349663) xor (seed * 83492791)) ushr 3
        return rgb(if (h % 3 == 0) 220 else 40 + h % 160)
    }

    /** A story screen: still art, a text window at the bottom with [chars] letters of line [line]. */
    fun story(line: Int, chars: Int = 40, ground: (Int, Int) -> Int = { x, y -> art(x, y, 7) }) = frame { x, y ->
        if (y < HEIGHT * 0.72) ground(x, y)
        else {
            val i = (x - 8) / 5 + (y - 115) / 10 * 36
            val letter = x >= 8 && x < 188 && y >= 115 && y < 145 && (y - 115) % 10 < 6 && (x - 8) % 5 < 3
            rgb(if (letter && i < chars && (i * 7 + line * 5) % 11 < 7) 235 else 20)
        }
    }
}

class MoviePictureTest {
    private class Run(val judge: MovieJudge, val clicks: List<Long>)

    /** Pictures 100 to 300 ms apart; like the player, clicks every 300 ms unless the judge wants the hands off. */
    private fun run(seconds: Int, clicking: Boolean = true, picture: (t: Long, clicks: Int) -> Canvas): Run {
        val judge = MovieJudge()
        val random = Random(5)
        val clicks = ArrayList<Long>()
        var t = 0L
        var lastClick = 0L
        while (t < seconds * 1000L) {
            val now = 100_000 + t
            judge.observe(Thumb.of(picture(t, clicks.size).frame()), Signals(now, true, true), Stage.STORY)
            if (clicking && !judge.running && !judge.looking(now) && t - lastClick >= 300) {
                judge.inputSent(now)
                clicks.add(t)
                lastClick = t
            }
            t += random.nextLong(100, 301)
        }
        judge.finish(100_000 + t)
        return Run(judge, clicks)
    }

    private fun assertPlayed(run: Run) {
        val result = run.judge.results.single()
        assertEquals("picture", result.source)
        assertEquals(MovieVerdict.PLAYED, result.verdict)
    }

    private fun assertNoMovie(run: Run) = assertTrue("${run.judge.results}", run.judge.results.isEmpty())

    private fun pan(t: Long, x: Int, y: Int) = Window.art(x + (t / 60).toInt(), y + (t / 200).toInt())

    @Test fun windowedSlowPan() {
        val run = run(30) { t, _ -> Window.frame { x, y -> pan(t, x, y) } }
        assertPlayed(run)
        assertTrue("clicks during the movie ${run.clicks.filter { it in 2000..15_000 }}", run.clicks.none { it in 2000..15_000 })
    }

    @Test fun windowedCuts() = assertPlayed(run(30) { t, _ -> Window.frame { x, y -> Window.art(x + (t / 300).toInt(), y, (t / 1200).toInt()) } })

    @Test fun letterboxedInTheWindow() = assertPlayed(run(30) { t, _ ->
        Window.frame { x, y -> if (y < 19 || y >= Window.HEIGHT - 19) Window.rgb(0) else pan(t, x, y) }
    })

    @Test fun fullScreen() = assertPlayed(run(30) { t, _ -> Canvas().scenery((t / 100).toInt()) })

    @Test fun creditsOnBlack() = assertPlayed(run(30) { t, _ ->
        Window.frame { x, y -> val v = y + (t / 50).toInt(); Window.rgb(if (v % 18 < 6 && x in 30..170 && (x + v / 18 * 3) % 7 < 4) 230 else 0) }
    })

    @Test fun startsWhileClickingGoesOn() {
        val run = run(40) { t, clicks -> if (t < 8000) Window.story(clicks / 5) else Window.frame { x, y -> pan(t, x, y) } }
        assertPlayed(run)
        assertTrue("${run.clicks.filter { it > 8000 }}", run.clicks.none { it in 10_000..22_000 })
    }

    /** The skip does not work: the same movie goes on, is recorded once and the clicks go on. */
    @Test fun aLongMovieIsRecordedOnce() {
        val run = run(90) { t, _ ->
            // A quiet moment in the middle, as between two scenes.
            val at = if (t in 40_000..45_000) 40_000L else t
            Window.frame { x, y -> pan(at, x, y) }
        }
        assertPlayed(run)
        assertTrue(run.clicks.any { it > 60_000 })
    }

    @Test fun textTyping() = assertNoMovie(run(30, clicking = false) { t, _ -> Window.story((t / 4000).toInt(), ((t % 4000) / 60).toInt()) })

    @Test fun clickingThroughLines() {
        val run = run(30) { _, clicks -> Window.story(clicks) }
        assertNoMovie(run)
        assertTrue("clicks ${run.clicks.size}", run.clicks.size > 70)
    }

    @Test fun blinkingCursor() = assertNoMovie(run(30) { t, _ ->
        Window.story(1).also { if (t / 500 % 2 == 0L) it.fill(0.75f, 0.88f, 0.77f, 0.91f, 0xFFFFFF) }
    })

    @Test fun snowOverAStillPicture() {
        val flakes = Random(3).let { r -> List(140) { r.nextInt(Window.WIDTH) to r.nextInt(Window.HEIGHT) } }
        val run = run(60) { t, clicks ->
            val fallen = (t / 25).toInt()
            Window.story(clicks / 10, ground = { x, y ->
                if (flakes.any { (fx, fy) -> x - fx in 0..3 && (y - fy - fallen).mod(Window.HEIGHT) in 0..3 }) Window.rgb(255) else Window.art(x, y, 7)
            })
        }
        assertNoMovie(run)
        assertTrue("clicks go on: ${run.clicks.size}", run.clicks.size > 100)
    }

    @Test fun sceneTransition() = assertNoMovie(run(30) { t, _ ->
        if (t in 10_000..12_000) Window.frame { x, y -> Window.art(x + (t / 40).toInt(), y) } else Window.story(1, ground = { x, y -> Window.art(x, y, if (t < 10_000) 1 else 2) })
    })

    @Test fun scrollingGroundBehindATextWindow() {
        val run = run(60) { t, clicks -> Window.story(clicks, ground = { x, y -> Window.art(x + (t / 50).toInt(), y) }) }
        assertNoMovie(run)
        assertTrue("clicks go on: ${run.clicks.size}", run.clicks.size > 100)
    }

    /** Skipping with Ctrl held: new backgrounds all the time, which stop when the key is let go. */
    @Test fun screensHeldByTheSkipKey() {
        val judge = MovieJudge()
        var t = 100_000L
        var held = false
        var holding = 0L
        var line = 0
        while (t < 160_000) {
            if (held) {
                line++
                judge.inputSent(t)
            }
            judge.observe(Thumb.of(Window.story(line, ground = { x, y -> Window.art(x, y, line / 3) }).frame()), Signals(t, true, true), Stage.STORY)
            val looking = judge.looking(t)
            if (looking == held || judge.running) {
                held = !looking && !judge.running
                judge.inputSent(t)
            }
            if (held) holding += 150
            t += 150
        }
        assertTrue("${judge.results}", judge.results.isEmpty())
        assertTrue("held $holding ms of 60000", holding > 30_000)
    }

    /** A story in a window, then a movie of 40 seconds (or [length]) that no input ends, then the story again. */
    private class Game(val length: Long = 40_000) {
        var line = 0
        var movieFrom = -1L
        var movieTo = -1L
        var now = 0L
        val inputs = ArrayList<Long>()
        private var ctrl = false

        fun at(t: Long): Frame {
            now = t
            if (ctrl && movieFrom < 0) line++
            if (movieFrom < 0 && line >= 40) movieFrom = t
            if (movieFrom >= 0 && movieTo < 0 && t - movieFrom >= length) movieTo = t
            if (movieFrom >= 0 && movieTo < 0) return Window.frame { x, y -> Window.art(x + ((t - movieFrom) / 60).toInt(), y, ((t - movieFrom) / 7000).toInt()) }.frame()
            return Window.story(line, ground = { x, y -> Window.art(x, y, 7 + line / 40) }).frame()
        }

        fun apply(acts: List<Act>) {
            for (a in acts) {
                if (a is Act.Click || a is Act.Tap || a is Act.Press || a is Act.RightClick) inputs.add(now)
                if (a is Act.Press && a.key == Key.CTRL) ctrl = true
                if (a is Act.Release && a.key == Key.CTRL) ctrl = false
                if ((a is Act.Click || a is Act.Tap && a.key == Key.ENTER) && (movieFrom < 0 || movieTo >= 0)) line++
            }
        }

        fun play(player: AutoPlayer, until: Long) {
            player.startInStory()
            var t = 1000L
            while (t < until) {
                val step = player.step(at(t), Signals(t, true, true))
                apply(step.acts)
                t += step.waitMs.coerceIn(100, 1500)
            }
        }
    }

    @Test fun playerWatchesAWindowedMovieAndGoesOn() {
        val game = Game()
        val player = AutoPlayer(options = PlayerOptions(stopAfterStoryMovie = false))
        game.play(player, 120_000)
        val movie = player.movies.single()
        assertEquals(MovieVerdict.PLAYED, movie.verdict)
        assertEquals(Stage.STORY, movie.stage)
        assertEquals("picture", movie.source)
        // Hands off from shortly after its start until it is judged.
        val during = game.inputs.filter { it - game.movieFrom in 2500..15_000 }
        assertTrue("input during the watch $during", during.isEmpty())
        assertTrue("goes on: ${game.line} lines, ${game.inputs.size} inputs", game.line > 60 && game.inputs.last() > game.movieTo + 20_000)
    }

    @Test fun playerDoesNotRecordAnUnskippableMovieTwice() {
        val game = Game(length = 90_000)
        val player = AutoPlayer(options = PlayerOptions(stopAfterStoryMovie = false))
        game.play(player, 150_000)
        assertEquals("${player.movies}", 1, player.movies.size)
    }
}

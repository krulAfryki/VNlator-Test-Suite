package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieJudgeTest {
    private val signal = MovieSignal("wine", "op.wmv", "wmv")

    /** Feeds 10 pictures per second for [seconds]; returns the verdict. */
    private fun judge(seconds: Int, picture: (Int) -> Canvas): MovieResult {
        val judge = MovieJudge()
        var t = 1000L
        for (i in 0 until seconds * 10) {
            judge.observe(Thumb.of(picture(i).frame()), Signals(t, true, true, signal), Stage.STORY)
            t += 100
        }
        // The signal goes away.
        for (i in 0 until 20) {
            judge.observe(Thumb.of(Canvas().scenery(99).frame()), Signals(t, true, true), Stage.STORY)
            t += 100
        }
        assertEquals("one movie", 1, judge.results.size)
        return judge.results[0]
    }

    @Test fun moving() {
        val r = judge(10) { Canvas().scenery(it) }
        assertEquals(MovieVerdict.PLAYED, r.verdict)
        assertTrue(r.changesPerSecond > 8)
    }

    @Test fun shortMovie() = assertEquals(MovieVerdict.PLAYED, judge(3) { Canvas().scenery(it) }.verdict)

    @Test fun startsWithBlackAndLogo() = assertEquals(MovieVerdict.PLAYED, judge(16) {
        when {
            it < 40 -> Canvas()
            it < 80 -> Canvas().scenery(1)
            else -> Canvas().scenery(it)
        }
    }.verdict)

    @Test fun letterboxed() = assertEquals(MovieVerdict.PLAYED, judge(10) {
        Canvas().scenery(it).fill(0f, 0f, 1f, 0.15f, 0).fill(0f, 0.85f, 1f, 1f, 0)
    }.verdict)

    @Test fun inAWindow() = assertEquals(MovieVerdict.PLAYED, judge(10) {
        Canvas().scenery(3).fill(0.35f, 0.35f, 0.65f, 0.65f, (it * 37 % 256) * 0x010101)
    }.verdict)

    @Test fun black() = assertEquals(MovieVerdict.BLACK, judge(20) { Canvas() }.verdict)

    @Test fun blackInAWindowFrame() = assertEquals(MovieVerdict.BLACK, judge(20) { Canvas().fill(0f, 0f, 1f, 0.08f, 0x3080E0) }.verdict)

    @Test fun white() = assertEquals(MovieVerdict.WHITE, judge(20) { Canvas().fill(0f, 0f, 1f, 1f, 0xFFFFFF) }.verdict)

    @Test fun frozen() = assertEquals(MovieVerdict.FROZEN, judge(20) { Canvas().scenery(5) }.verdict)

    @Test fun stutter() = assertEquals(MovieVerdict.STUTTER, judge(25) { Canvas().scenery(it / 6) }.verdict)

    /** PONScripter reads the whole file and closes it before the first picture. */
    private fun loadedIntoMemory(picture: (Int) -> Canvas): MovieResult? {
        val judge = MovieJudge()
        val file = MovieSignal("file", "op.mpg", "mpg")
        for (i in 0 until 120) {
            val now = i * 200L
            judge.observe(Thumb.of(picture(i).frame()), Signals(now, true, true, if (now < 1200) file else null), Stage.STORY)?.let { return it }
        }
        return judge.finish(24_000)
    }

    @Test fun playedFromMemory() =
        assertEquals(MovieVerdict.PLAYED, loadedIntoMemory { if (it < 15) Canvas() else Canvas().scenery(it) }?.verdict)

    @Test fun fileOnlyTouched() = assertEquals(MovieVerdict.UNCLEAR, loadedIntoMemory { Canvas().scenery(5) }?.verdict)

    @Test fun crashed() {
        val judge = MovieJudge()
        for (i in 0 until 20) judge.observe(Thumb.of(Canvas().scenery(i).frame()), Signals(1000L + i * 100, true, true, signal), Stage.INTRO)
        judge.observe(null, Signals(4000, true, false), Stage.INTRO)
        assertEquals(MovieVerdict.CRASHED, judge.results.single().verdict)
    }

    @Test fun byPictureAlone() {
        val judge = MovieJudge()
        var t = 100_000L
        for (i in 0 until 200) {
            judge.observe(Thumb.of(Canvas().scenery(i).frame()), Signals(t, true, true), Stage.STORY)
            t += 100
        }
        assertEquals("picture", judge.results.single().source)
        assertEquals(MovieVerdict.PLAYED, judge.results.single().verdict)
    }

    @Test fun aShortBlackMovieIsNotCalledBroken() = assertEquals(MovieVerdict.UNCLEAR, judge(3) { Canvas() }.verdict)

    @Test fun aStillPictureWithoutASignalIsNeverAFailure() {
        val judge = MovieJudge()
        var t = 100_000L
        for (i in 0 until 300) {
            // Moves for a while, then stands.
            judge.observe(Thumb.of(Canvas().scenery(minOf(i, 60)).frame()), Signals(t, true, true), Stage.STORY)
            t += 100
        }
        assertTrue(judge.results.all { it.verdict == MovieVerdict.PLAYED || it.verdict == MovieVerdict.UNCLEAR })
    }

    @Test fun aSceneChangeIsNoMovie() {
        val judge = MovieJudge()
        var t = 100_000L
        for (i in 0 until 200) {
            judge.observe(Thumb.of(Canvas().scenery(i / 40).frame()), Signals(t, true, true), Stage.STORY)
            assertNull(judge.watching)
            t += 100
        }
        assertTrue(judge.results.isEmpty())
    }
}

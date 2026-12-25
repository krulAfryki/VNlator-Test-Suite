package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrozenGameTest {
    /** The last picture of a dead game with the mouse pointer on it. */
    private fun picture(x: Float, y: Float) = Canvas().scenery(3).fill(x, y, x + 0.015f, y + 0.035f, 0xFFFFFF).frame()

    private val places = listOf(0.5f to 0.86f, 0.5f to 0.4f, 0.97f to 0.45f, 0.5f to 0.5f, 0.3f to 0.3f)

    @Test fun thePointerDoesNotMakeThePictureNew() {
        val still = StillPicture()
        assertTrue(still.changed(Thumb.of(picture(0.5f, 0.5f)), 0.5f to 0.5f))
        for ((x, y) in places) assertFalse("pointer at $x,$y", still.changed(Thumb.of(picture(x, y)), x to y))
        // A line of text does.
        assertTrue(still.changed(Thumb.of(Canvas().scenery(3).fill(0.1f, 0.75f, 0.6f, 0.8f, 0xFFFFFF).frame()), 0.5f to 0.5f))
    }

    private fun lockLines(facts: CrashFacts, address: String) {
        facts.onLine("80101.197:00e0:00e4:trace:loaddll:build_module Loaded L\"D:\\\\games\\\\made up\\\\game.exe\" at 0000000000400000: native")
        facts.onLine("80101.197:00e0:00e4:trace:loaddll:build_module Loaded L\"C:\\\\windows\\\\system32\\\\wowbox64.dll\" at 000000007AA10000: builtin")
        facts.onLine("80169.978:00e0:01e4:err:sync:RtlpWaitForCriticalSection section $address \"?\" wait timed out in thread 01e4, blocked by 00e4, retrying (60 sec)")
    }

    @Test fun whereTheLockIs() {
        val emulator = CrashFacts().also { lockLines(it, "000000007B1310F0") }
        assertEquals("wowbox64.dll", emulator.lockWait())
        assertNull("alone it is no verdict", emulator.verdict(0))
        assertEquals("", CrashFacts().also { lockLines(it, "0000000000512340") }.lockWait())
        assertNull(CrashFacts().lockWait())
    }

    /** Ten seconds apart: a click somewhere else, the pointer in the picture, the game all but idle. */
    private fun watch(lockedIn: String?, cpu: Double, clicks: Boolean = true, fps: Float = 0f, keys: Boolean = false,
                      stage: Stage = Stage.STORY): Pair<Int, HangVerdict>? {
        val watch = HangWatch()
        val still = StillPicture()
        var changedAt = 0L
        var clickedAt = -1L
        for (second in 0..300) {
            val now = second * 1000L
            val (x, y) = places[second / 10 % places.size]
            if (still.changed(Thumb.of(picture(x, y)), x to y)) changedAt = now
            if (clicks && second % 10 == 5) clickedAt = now
            val verdict = watch.sample(HangSample(now, true, now - changedAt, false, cpu, ThreadLoad(cpu, "game.exe", false),
                stage, clickedAt, emptySet(), false, lockedIn, fps, keys && second / 10 % 2 == 1))
            if (verdict != null) return second to verdict
        }
        return null
    }

    @Test fun aDeadlockIsSaidWithItsPlace() {
        val (second, verdict) = watch("wowbox64.dll", 4.0)!!
        assertEquals("the emulator is deadlocked (wowbox64.dll)", verdict.why)
        assertEquals(HangVerdict.Kind.HUNG, verdict.kind)
        assertTrue("after $second s", second in 60..90)
        assertTrue(watch("", 4.0)!!.second.why.startsWith("the game is deadlocked"))
    }

    @Test fun aLockLineAloneIsNoHang() {
        assertNull("no input unanswered", watch("wowbox64.dll", 4.0, clicks = false))
        assertFalse(watch("wowbox64.dll", 30.0, keys = true)!!.second.why.contains("deadlock"))
    }

    @Test fun aGameThatStillRendersIsNeverHung() {
        assertNull(watch(null, 4.0, fps = 60f, keys = true))
        assertNull(watch("wowbox64.dll", 4.0, fps = 6f, keys = true))
        assertNull(watch(null, 4.0, fps = 30f, stage = Stage.TITLE))
        assertNull(EndRules.decide(EndRules.Now(100_000, 1_000, false, false, 95_000, 1.0, 600_000, true, 0, -1, presenting = true)))
        assertTrue(EndRules.decide(EndRules.Now(300_000, 1_000, false, false, 250_000, 1.0, 600_000, true, 0, -1, presenting = true))!!.stuck)
    }

    @Test fun withoutFramesTheStoryNeedsClicksAndKeysAndLonger() {
        for (fps in listOf(0f, -1f)) {
            assertNull("clicks alone", watch(null, 4.0, fps = fps))
            val (second, verdict) = watch(null, 4.0, fps = fps, keys = true)!!
            assertTrue("after $second s", second in 90..100)
            assertTrue(verdict.why.contains("did not react"))
        }
        // Before the story as before; a lock needs neither.
        assertTrue(watch(null, 4.0, stage = Stage.TITLE)!!.first in 60..70)
        assertTrue(watch("wowbox64.dll", 4.0, fps = -1f)!!.first in 60..70)
        assertNull(watch("wowbox64.dll", 4.0, fps = 60f))
    }

    @Test fun aFrozenPictureIsNoMovieAndNoText() {
        val player = AutoPlayer()
        player.startInStory()
        var x = 0.5f
        var y = 0.5f
        var t = 1000L
        while (t < 90_000) {
            val step = player.step(picture(x, y), Signals(t, true, true))
            for (a in step.acts) {
                if (a is Act.Click) { x = a.x; y = a.y }
                if (a is Act.Move) { x = a.x; y = a.y }
            }
            t += step.waitMs.coerceIn(100, 1500)
        }
        assertTrue("${player.movies}", player.movies.isEmpty())
        assertEquals(0, player.textScreens)
    }

    @Test fun aSeenMovieBeatsNoneInTheFiles() {
        val movie = MovieResult("picture 1", "", "picture", MovieVerdict.PLAYED, 15.0, 5.0, Stage.STORY, 0)
        val report = TestReport(DeviceInfo(), AppBuild(), "a", "b",
            listOf(GameReport("made up", moviesInFiles = MoviesInFiles.NONE_FOUND, movies = listOf(movie))))
        assertTrue(report.text(), report.text().contains("movies in files: none found, 1 seen"))
    }

    @Test fun frameRateOfTheApp() {
        val rates = FrameRates()
        assertEquals(0.0, rates.avg, 0.0)
        for ((i, fps) in listOf(30f, -1f, 0f, 10f).withIndex()) rates.sample(fps, i * 1000L)
        assertEquals(20.0, rates.avg, 0.001)
        assertEquals(10.0, rates.min, 0.001)
    }
}

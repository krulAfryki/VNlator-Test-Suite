package com.vnlator.suite

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class HangWatchTest {
    private val watch = HangWatch()

    /**
     * Samples every second from [from] to [to] seconds and returns the second of the first verdict with it. The picture
     * last changed at [changed]; [input] is the time of the last input at a second, or -1.
     */
    private fun run(to: Int, from: Int = 0, window: Boolean = true, blank: Boolean = false, cpu: Double = 30.0, thread: Double = cpu,
                    stage: Stage = Stage.TITLE, changed: Int = 0, input: (Int) -> Int = { -1 }, programs: Set<String> = setOf("game.exe"),
                    movie: Boolean = false): Pair<Int, HangVerdict>? {
        for (t in from..to) {
            val at = input(t)
            val verdict = watch.sample(HangSample(t * 1000L, window, (t - changed) * 1000L, blank, cpu, ThreadLoad(thread, "game.exe", false),
                stage, if (at < 0) -1 else at * 1000L, programs, movie))
            if (verdict != null) return t to verdict
        }
        return null
    }

    @Test fun aBlackPictureWithoutASpinningThreadEndsAfterHalfAMinute() {
        val (at, verdict) = run(200, blank = true, cpu = 35.0)!!
        assertEquals(31, at)
        assertEquals(HangVerdict.Kind.STUCK_BLACK, verdict.kind)
    }

    @Test fun aBusyThreadGetsLongerForABlackPicture() {
        assertNull(run(95, blank = true, cpu = 100.0))
        assertEquals(101, run(200, from = 96, blank = true, cpu = 100.0)!!.first)
    }

    @Test fun noWindowAndNothingWorkingEndsAfterFortySeconds() {
        val (at, verdict) = run(200, window = false, cpu = 8.0)!!
        assertEquals(41, at)
        assertEquals(HangVerdict.Kind.HUNG, verdict.kind)
    }

    @Test fun noWindowButWorkGetsTwoMinutes() {
        assertEquals(121, run(200, window = false, cpu = 100.0)!!.first)
    }

    @Test fun aStillPictureWaitingForInputIsNoHang() {
        assertNull(run(300, cpu = 1.0))
        // Two attempts are not enough.
        assertNull(run(600, from = 301, cpu = 1.0, input = { if (it < 320) -1 else if (it < 340) 320 else 340 }))
    }

    @Test fun aStillPictureThatIgnoresThreeInputsIsAHang() {
        val (at, verdict) = run(200, cpu = 5.0, input = { if (it < 10) -1 else it / 10 * 10 })!!
        assertEquals(61, at)
        assertTrue(verdict.why.contains("did not react"))
    }

    @Test fun inputsThatChangeThePictureStartAgain() {
        for (t in 0..300) assertNull(run(t, from = t, cpu = 5.0, changed = t / 20 * 20, input = { it / 5 * 5 }))
    }

    @Test fun aMovieANewStageAndAPauseStartTheWaitingAgain() {
        assertNull(run(40, blank = true, movie = true))
        assertNull(run(60, from = 41, blank = true, changed = 40))
        assertNull(run(85, from = 61, blank = true, changed = 40, stage = Stage.STORY))
        // Paused from 85 to 200.
        assertNull(run(225, from = 200, blank = true, changed = 40, stage = Stage.STORY))
        assertEquals(231, run(300, from = 226, blank = true, changed = 40, stage = Stage.STORY)!!.first)
    }

    @Test fun winesDebuggerMeansACrash() {
        val (at, verdict) = run(100, programs = setOf("game.exe", "winedbg.exe"), cpu = 150.0)!!
        assertEquals(4, at)
        assertEquals(HangVerdict.Kind.CRASHED, verdict.kind)
    }

    @Test fun theBusiestThreadIsMeasuredFromProc() {
        val root = java.nio.file.Files.createTempDirectory("proc").toFile()
        fun stat(tid: Int, name: String, state: Char, ticks: Int) = File(root, "7/task/$tid").run {
            mkdirs()
            File(this, "stat").writeText("$tid ($name) $state 1 1 1 0 -1 0 0 0 0 0 $ticks 0 0 0 20 0 1 0 0\n")
        }
        stat(7, "game.exe", 'S', 100); stat(8, "render", 'D', 100)
        val facts = ProcessFacts(root = root)
        assertNull(facts.sample(listOf(7), 1000, "").threads)
        stat(7, "game.exe", 'S', 120); stat(8, "render", 'D', 190)
        val load = facts.sample(listOf(7), 2000, "").threads!!
        assertEquals("render", load.name)
        assertEquals(90.0, load.busiest, 0.1)
        assertTrue(load.stuckSyscall)
        root.deleteRecursively()
    }

    @Test fun endRulesTakeTheVerdict() {
        val crash = HangVerdict("crashed", HangVerdict.Kind.CRASHED, emptyList())
        val end = EndRules.decide(EndRules.Now(10_000, 1_000, true, false, 0, 1.0, 600_000, true, 0, -1, crash))!!
        assertTrue(end.crashed && !end.hung)
        val black = HangVerdict("empty", HangVerdict.Kind.STUCK_BLACK, emptyList())
        assertTrue(EndRules.decide(EndRules.Now(40_000, 1_000, false, false, 31_000, 30.0, 600_000, false, -1, -1, black))!!.hung)
    }
}

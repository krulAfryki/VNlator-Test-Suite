package com.vnlator.suite

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class TestRunTest {
    @get:Rule val folder = TemporaryFolder()

    private fun run(games: Int = 3, tries: Int = 3) =
        TestRun.create("r1", 1000, RunOptions(tries = tries), (1..games).map { RunGame("/g$it.desktop", 1, "Game $it") })

    private fun result(outcome: Outcome, setup: String = "") = AttemptResult(outcome, "why", setup, "{}")

    private val change = SetupChange(mapOf("emulator" to "Box64"), "WoWBox64")

    @Test fun gamesGoInOrderAndTheRunEnds() {
        val s = run()
        for (i in 0..2) {
            assertEquals(i, TestRun.next(s))
            TestRun.startAttempt(s, i, 2000)
            assertFalse(TestRun.finishAttempt(s, i, result(Outcome.PLAYS), null, 3000))
        }
        assertTrue(s.finished)
        assertEquals(3000, s.endedAt)
        assertNull(TestRun.next(s))
    }

    @Test fun aFailedStartIsTriedAtMostThreeTimesAndTheBestResultCounts() {
        val s = run(games = 2, tries = 9)
        TestRun.startAttempt(s, 0, 1)
        assertTrue(TestRun.finishAttempt(s, 0, result(Outcome.NO_START), change, 2))
        assertEquals(0, TestRun.next(s)) // the retry comes before the next game
        TestRun.startAttempt(s, 0, 3)
        assertEquals("WoWBox64", s.games[0].setup)
        assertTrue(TestRun.finishAttempt(s, 0, result(Outcome.STARTS, "WoWBox64"), change, 4))
        TestRun.startAttempt(s, 0, 5)
        assertFalse(TestRun.finishAttempt(s, 0, result(Outcome.NO_START), change, 6))
        assertEquals(GameState.DONE, s.games[0].state)
        assertEquals(Outcome.STARTS, s.games[0].outcome)
        assertEquals("WoWBox64", s.games[0].best!!.setup)
        assertEquals(3, s.games[0].history.size)
        assertEquals(1, TestRun.next(s))
    }

    @Test fun aGameThatPlaysIsNotStartedAgain() {
        val s = run()
        TestRun.startAttempt(s, 0, 1)
        assertFalse(TestRun.finishAttempt(s, 0, result(Outcome.REACHES_TITLE), change, 2))
        val once = run(tries = 1)
        TestRun.startAttempt(once, 0, 1)
        assertFalse(TestRun.finishAttempt(once, 0, result(Outcome.NO_START), change, 2))
    }

    @Test fun aGameThatKilledTheAppIsCrashedAndTheRunGoesOn() {
        val s = run()
        TestRun.startAttempt(s, 0, 1)
        assertEquals(listOf(0), TestRun.recover(s, 5) { result(Outcome.CRASHED) })
        assertEquals(Outcome.CRASHED, s.games[0].outcome)
        assertEquals(GameState.DONE, s.games[0].state)
        assertEquals(1, TestRun.next(s))
        assertEquals(emptyList<Int>(), TestRun.recover(s, 6) { result(Outcome.CRASHED) })
    }

    @Test fun anAppThatKeepsRestartingStopsTheRun() {
        val s = run()
        repeat(4) { assertTrue(TestRun.noteResume(s)) }
        assertFalse(TestRun.noteResume(s))
        assertTrue(s.stopped)
        assertNull(TestRun.next(s))
        TestRun.resume(s)
        assertEquals(0, TestRun.next(s))
        TestRun.startAttempt(s, 0, 1)
        assertEquals(0, s.resumes)
    }

    @Test fun stoppingDuringAGameDoesNotCountThatStart() {
        val s = run()
        TestRun.startAttempt(s, 0, 1)
        TestRun.interrupt(s, 0, "stopped")
        assertEquals(0, s.games[0].attempts)
        assertEquals(GameState.PENDING, s.games[0].state)
        assertFalse(s.active)
    }

    @Test fun theStateSurvivesTheFileAndIsReplacedWhole() {
        val store = RunStore(folder.newFolder())
        val s = run()
        s.games[0].original = mapOf("emulator" to null, "screenSize" to "1280x720")
        s.preferences = mapOf("enable_vn_full_debug" to null, "enable_winlator_logs" to false)
        TestRun.startAttempt(s, 0, 7)
        TestRun.finishAttempt(s, 0, AttemptResult(Outcome.NO_START, "a \"quoted\"\nreason", "", "{\"title\":\"x\"}"), change, 8)
        s.games[1].saveState = SaveState.BACKED_UP
        store.save(s)
        val back = store.load()!!
        assertEquals(TestRun.toJson(s), TestRun.toJson(back))
        assertEquals(mapOf("emulator" to null, "screenSize" to "1280x720"), back.games[0].original)
        assertEquals(GameState.RETRY, back.games[0].state)
        assertNull(back.games[1].original)
        assertFalse(File(store.root, "run.json.tmp").exists())
        File(store.root, "run.json").writeText("{ half")
        assertNull(store.load())
    }

    @Test fun oldRunsAreRemovedByNumberAndSize() {
        val store = RunStore(folder.newFolder())
        for (i in 1..7) File(store.runDir("2026-$i"), "a").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(100)) }
        store.prune(current = "2026-1", keep = 5, limit = 350)
        assertEquals(listOf("2026-7", "2026-6", "2026-5", "2026-1"), store.runs().map { it.name })
    }

    @Test fun outcomesFollowWhatWasSeen() {
        val base = Facts(windowSeen = true, pictureSeen = true, exited = false, hung = false, stage = Stage.TITLE, storyMovie = false, seconds = 100.0)
        assertEquals(Outcome.REACHES_TITLE, OutcomeRules.decide(base).first)
        assertEquals(Outcome.PLAYS, OutcomeRules.decide(base.copy(stage = Stage.STORY)).first)
        assertEquals(Outcome.STARTS, OutcomeRules.decide(base.copy(stage = Stage.INTRO)).first)
        assertEquals(Outcome.NO_START, OutcomeRules.decide(base.copy(windowSeen = false, exited = true)).first)
        assertEquals(Outcome.NO_PICTURE, OutcomeRules.decide(base.copy(pictureSeen = false)).first)
        assertEquals(Outcome.CRASHED, OutcomeRules.decide(base.copy(exited = true, stage = Stage.STORY)).first)
        assertEquals(Outcome.HUNG, OutcomeRules.decide(base.copy(hung = true)).first)
    }
}

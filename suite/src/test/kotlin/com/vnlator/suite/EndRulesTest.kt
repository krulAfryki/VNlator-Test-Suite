package com.vnlator.suite

import org.junit.Assert.*
import org.junit.Test

class EndRulesTest {
    private fun at(active: Long = 300_000, window: Long = 5_000, still: Long = 0, cpu: Double = 50.0, picture: Boolean = true,
                   pictureAt: Long = active, ddraw: Long = -1, gone: Boolean = false) =
        EndRules.decide(EndRules.Now(active, window, gone, false, still, cpu, 600_000, picture, pictureAt, ddraw))

    @Test fun onlyAStillPictureWithoutWorkIsAHang() {
        assertNull(at(still = 100_000))
        assertTrue(at(still = 100_000, cpu = 0.5)!!.hung)
        assertNull(at(still = 100_000, cpu = -1.0))
        val stuck = at(still = 241_000)!!
        assertTrue(stuck.stuck && !stuck.hung)
        val outcome = OutcomeRules.decide(Facts(true, true, false, false, Stage.TITLE, false, 300.0)).first
        assertEquals(Outcome.REACHES_TITLE, outcome)
    }

    @Test fun aDirectDrawFailureWithoutAPictureEndsTheStart() {
        assertNull(at(active = 40_000, ddraw = 20_000, picture = false, pictureAt = -1))
        assertTrue(at(active = 51_000, ddraw = 20_000, picture = false, pictureAt = -1)!!.why.startsWith("DirectDraw"))
        // A picture came after the report: the game goes on.
        assertNull(at(active = 60_000, ddraw = 20_000, pictureAt = 30_000))
    }

    @Test fun theWatchdogEndsAnAppThatIsSilentForFiveMinutes() {
        assertEquals(Watch.Action.NOTHING, Watch.decide(60_000, false))
        assertEquals(Watch.Action.START, Watch.decide(91_000, false))
        assertEquals(Watch.Action.NOTHING, Watch.decide(200_000, true))
        assertEquals(Watch.Action.END_AND_START, Watch.decide(301_000, true))
    }

    @Test fun anAppThatStoppedAnsweringIsItsOwnResult() {
        val state = TestRun.create("x", 0, RunOptions(), listOf(RunGame("a", 1, "A")))
        TestRun.startAttempt(state, 0, 0)
        TestRun.recover(state, 1) { AttemptResult(Outcome.CRASHED, "the app stopped answering", "", "") }
        assertEquals(Outcome.CRASHED, state.games[0].outcome)
        assertNull(TestRun.next(state))
    }
}

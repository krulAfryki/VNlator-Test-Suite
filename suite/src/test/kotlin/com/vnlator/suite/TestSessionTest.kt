package com.vnlator.suite

import android.graphics.Bitmap
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import com.winlator.cmod.suite.HostButton
import com.winlator.cmod.suite.HostKey
import com.winlator.cmod.suite.HostProcess
import com.winlator.cmod.suite.RunningGame
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** One start of a game against the app's side of the contract: a game that never shows a window. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class TestSessionTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var host: FakeHost
    private lateinit var activity: AppCompatActivity

    private inner class Running(override val game: FakeGame) : RunningGame {
        override val activity get() = this@TestSessionTest.activity
        override val windowSeen = false
        override val watchable = true
        override val exitCode: Int? = null
        @Volatile var ends = 0
        override fun picture(width: Int): Bitmap? = null
        override fun movePointer(x: Float, y: Float) = false
        override fun pointer(): Pair<Float, Float>? = null
        override fun toScreen(x: Float, y: Float): Pair<Float, Float>? = null
        override fun fromScreen(rawX: Float, rawY: Float): Pair<Float, Float>? = null
        override fun button(button: HostButton, down: Boolean) {}
        override fun key(key: HostKey, down: Boolean) {}
        override fun programs() = emptyList<HostProcess>()
        override fun allPrograms() = emptyList<HostProcess>()
        override fun runHelper(exe: java.io.File, args: List<String>) {}
        override fun onLog(listener: (String) -> Unit) {}
        override fun log(line: String) {}
        override fun fps() = -1f
        override fun end() { ends++ }
    }

    @Before fun setUp() {
        host = FakeHost(RuntimeEnvironment.getApplication(), folder.root)
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).apply {
            get().setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
        }.setup().get()
    }

    private fun started(): Pair<TestSession, Running> {
        val game = FakeGame("Alpha", folder.root).also { host.list.add(it) }
        val state = RunController.create(host, listOf(game), RunOptions())
        RunController.prepare(host, state, state.games[0])
        TestRun.startAttempt(state, 0, 1000)
        RunController.store(host).save(state)
        val running = Running(game)
        assertNull(TestSession.attach(host, running, "another run"))
        val session = TestSession.attach(host, running, state.id)!!
        session.start()
        return session to running
    }

    private fun waitForEnd(running: Running) {
        val until = System.currentTimeMillis() + 20_000
        while (running.ends == 0 && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(50)
        }
        assertEquals(1, running.ends)
    }

    private fun game() = RunController.store(host).load()!!.games[0]

    @Test fun aProgramThatEndsWithoutAWindowDidNotStart() {
        val (session, running) = started()
        session.problem("missing runtime")
        session.guestExited()
        waitForEnd(running)
        session.onExit()
        session.dispose()
        assertEquals(Outcome.NO_START, game().outcome)
        assertTrue(GameReport.fromJson(game().best!!.report)!!.problems.contains("missing runtime"))
        assertTrue(running.game.hints!!.tryEmulator)
        assertNull(host.popups)
    }

    @Test fun skippingAGameThatShowedNothingSaysNothingAboutIt() {
        val (session, running) = started()
        session.skipGame()
        waitForEnd(running)
        session.dispose()
        assertEquals(Outcome.NOT_TESTED, game().outcome)
        assertEquals("skipped by the user", game().best!!.reason)
        assertNull(running.game.hints)
    }

    @Test fun closingTheGameByHandStopsTheRun() {
        val (session, _) = started()
        session.onExit()
        session.dispose()
        val state = RunController.store(host).load()!!
        assertTrue(state.stopped)
        assertEquals(GameState.PENDING, state.games[0].state)
    }
}

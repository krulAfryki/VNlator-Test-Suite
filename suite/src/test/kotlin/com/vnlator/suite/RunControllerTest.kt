package com.vnlator.suite

import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

/** A run against the app's side of the contract, across "restarts": every step reads the state from the file again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class RunControllerTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var host: FakeHost

    @Before fun host() { host = FakeHost(RuntimeEnvironment.getApplication(), folder.root) }

    private fun game(name: String) = FakeGame(name, folder.root).also { host.list.add(it) }

    private fun reloaded() = RunController.store(host).load()!!

    @Test fun settingsComeBackAfterACrashOfTheApp() {
        host.preferences["full_debug"] = false
        val game = game("Alpha")
        assertFalse(RunController.needsScreen(host))
        val state = RunController.create(host, listOf(game), RunOptions())
        assertTrue(RunController.needsScreen(host))
        assertEquals(true, host.preferences["full_debug"])
        assertEquals(true, host.preferences["winlator_logs"])

        RunController.prepare(host, state, state.games[0])
        assertEquals("0", game.extras["enableRelativeMouse"])
        TestRun.startAttempt(state, 0, 1000)
        // A retry changes the emulator; then the app dies.
        game.extras["emulator"] = "FEXCore"
        RunController.store(host).save(state)

        val after = reloaded()
        TestRun.recover(after, 2000) { RunController.crashed(host, it) }
        RunController.cleanup(host, after)
        RunController.store(host).save(after)

        assertEquals(Outcome.CRASHED, after.games[0].outcome)
        assertNull(TestRun.next(after))
        assertEquals("Box64", game.extras["emulator"])
        assertNull(game.extras["enableRelativeMouse"])
        assertEquals(false, host.preferences["full_debug"])
        assertFalse(host.preferences.containsKey("winlator_logs"))
        // Only the result is still to be shown.
        assertTrue(RunController.needsScreen(host))
        after.shown = true
        RunController.store(host).save(after)
        assertFalse(RunController.needsScreen(host))
    }

    @Test fun whatTheAppChangedForThePlayerIsSaidOnceAndUndone() {
        val game = game("Delta")
        game.extras["useDisplayX"] = "1"
        val state = RunController.create(host, listOf(game), RunOptions())
        RunController.prepare(host, state, state.games[0])
        assertEquals("0", game.extras["useDisplayX"])
        // A second start changes nothing more.
        RunController.prepare(host, state, state.games[0])
        assertEquals(1, Regex("normal renderer").findAll(state.games[0].saveNote).count())
        state.stopped = true
        RunController.cleanup(host, state)
        assertEquals("1", game.extras["useDisplayX"])
    }

    @Test fun aCopyThatWasNeverPutBackIsNamedAndSoAreNewSaves() {
        val game = game("Gamma")
        val own = File(game.saves, "slot.sav").apply { writeText("the player's") }
        val first = RunController.create(host, listOf(game), RunOptions(), 1000)
        RunController.prepare(host, first, first.games[0])
        assertEquals(SaveState.BACKED_UP, first.games[0].saveState)
        // The copy stays behind (as after a failed restore); the game's state is forgotten.
        val copy = File(first.games[0].saveBackup)
        first.games[0].original = null
        own.writeText("changed by a test")

        val second = RunController.create(host, listOf(game), RunOptions(), 2000)
        RunController.prepare(host, second, second.games[0])
        assertTrue(second.games[0].saveNote, copy.name in second.games[0].saveNote)

        File(game.saves, "system.dat").writeText("read flags")
        own.writeText("changed again")
        TestRun.stop(second, "stopped")
        RunController.cleanup(host, second)
        assertEquals("changed by a test", own.readText())
        assertEquals(SaveState.RESTORED, second.games[0].saveState)
        assertTrue(second.games[0].saveNote, "system.dat" in second.games[0].saveNote)
        assertTrue(File(game.saves, "system.dat").isFile)
    }

    @Test fun aStoppedRunPacksEveryGameEvenWhenItsShortcutIsGone() {
        val games = listOf(game("Alpha"), game("Beta"))
        val state = RunController.create(host, games, RunOptions())
        TestRun.startAttempt(state, 0, 1000)
        File(RunController.store(host).runDir(state.id), "shots/0/1-00_end.jpg").apply { parentFile!!.mkdirs(); writeText("jpg") }
        TestRun.interrupt(state, 0, "stopped by the user")
        games.forEach { it.gone = true }
        RunController.cleanup(host, state)
        val report = RunController.report(host, state)
        assertEquals(listOf("Alpha", "Beta"), report.games.map { it.title })
        ZipFile(RunController.pack(host, state, report)).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            assertTrue("report.json" in names && "report.txt" in names)
            assertTrue(names.toString(), names.any { it.endsWith("screenshots/1-00_end.jpg") })
        }
    }

    @Test fun stoppingGivesEverySettingBackAndKeepsAReport() {
        val games = listOf(game("Alpha"), game("Beta"))
        val state = RunController.create(host, games, RunOptions())
        RunController.prepare(host, state, state.games[0])
        games[0].extras["emulator"] = "FEXCore"
        TestRun.stop(state, "stopped")
        RunController.cleanup(host, state)
        assertEquals("Box64", games[0].extras["emulator"])
        val report = RunController.report(host, state)
        assertEquals(listOf("Alpha", "Beta"), report.games.map { it.title })
        ZipFile(RunController.pack(host, state, report)).use { zip ->
            assertTrue(zip.entries().asSequence().any { it.name.endsWith("settings/shortcut.desktop") })
        }
    }

    @Test fun resultsForTheListNameOnlyTestedGames() {
        val report = TestReport(DeviceInfo("Phone X"), AppBuild("90"), "2026-12-24T13:00:00Z", "2026-12-24T14:00:00Z", listOf(
            GameReport("A", outcome = Outcome.PLAYS, moviesInFiles = MoviesInFiles.NONE_FOUND),
            GameReport("B", outcome = Outcome.CRASHED, reason = "crash, mail maria@example.com"),
            GameReport("C")))
        val local = RunController.results(report)
        assertEquals(listOf("A", "B"), local.map { it.title })
        assertEquals(listOf("works", "none", "90"), listOf(local[0].status, local[0].movies, local[0].build))
        assertEquals("crash, mail <email>", local[1].note)
        assertEquals("crash, mail <email> - Phone X", RunController.results(report, device = true)[1].note)
    }

    @Test fun theWatchdogSeesTheRunAndCanStopADeadApp() {
        val suite = Suite().apply { attach(host) }
        assertNull(suite.watch())
        val state = RunController.create(host, listOf(game("Alpha")), RunOptions())
        RunController.store(host).beat(5000)
        assertEquals(1, suite.watch()!!.total)
        assertTrue(suite.watch()!!.active)
        suite.markStalled()
        suite.requestStop(appAlive = false)
        assertFalse(suite.watch()!!.active)
        assertTrue(RunController.store(host).takeStalled())
        assertTrue(suite.needsScreen())
        assertEquals(state.id, reloaded().id)
    }
}

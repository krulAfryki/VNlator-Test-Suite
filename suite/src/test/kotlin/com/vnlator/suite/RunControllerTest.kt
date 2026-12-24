package com.vnlator.suite

import androidx.preference.PreferenceManager
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.GPUInformation
import com.winlator.cmod.core.GameSaveManager
import com.winlator.cmod.core.VnMediaDebug
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.io.File
import java.util.zip.ZipFile

/** A run against a container on disk, across "restarts" of the app: every step reads the state from the file again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class, shadows = [RunControllerTest.Gpu::class])
class RunControllerTest {
    /** The container class asks the native library for the GPU. */
    @Implements(value = GPUInformation::class, isInAndroidSdk = false)
    class Gpu {
        companion object {
            @Implementation @JvmStatic fun getRenderer(driver: String?, context: android.content.Context?) = "Test GPU"
            @Implementation @JvmStatic fun __staticInitializer__() {}
        }
    }

    private val context get() = RuntimeEnvironment.getApplication()

    private fun shortcut(name: String): Shortcut {
        val home = File(context.filesDir, "imagefs/home/xuser-1").apply { mkdirs() }
        File(home, ".container").writeText("{\"name\":\"VN\"}")
        val container = ContainerManager(context).getContainerById(1)!!
        val file = File(container.desktopDir.apply { mkdirs() }, "$name.desktop")
        file.writeText("[Desktop Entry]\nName=$name\nExec=wine C:\\\\$name\\\\game.exe\nType=Application\n\n[Extra Data]\nemulator=Box64\n")
        return Shortcut(container, file)
    }

    private fun reloaded() = RunController.store(context).load()!!

    @Test fun settingsComeBackAfterACrashOfTheApp() {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        preferences.edit().putBoolean(VnMediaDebug.FULL_PREF_KEY, false).commit()
        val game = shortcut("Alpha")
        assertFalse(RunController.needsScreen(context))
        val state = RunController.create(context, listOf(game), RunOptions())
        assertTrue(RunController.needsScreen(context))
        assertTrue(preferences.getBoolean(VnMediaDebug.FULL_PREF_KEY, false))
        assertTrue(preferences.getBoolean("enable_winlator_logs", false))

        val prepared = RunController.prepare(context, state, state.games[0])!!
        assertEquals("0", prepared.getExtra("enableRelativeMouse"))
        TestRun.startAttempt(state, 0, 1000)
        // A retry changes the emulator; then the app dies.
        prepared.putExtra("emulator", "FEXCore")
        prepared.saveData()
        RunController.store(context).save(state)

        val after = reloaded()
        TestRun.recover(after, 2000) { RunController.crashed(context, it) }
        RunController.cleanup(context, after)
        RunController.store(context).save(after)

        assertEquals(Outcome.CRASHED, after.games[0].outcome)
        assertNull(TestRun.next(after))
        val own = Shortcut(game.container, game.file)
        assertEquals("Box64", own.getExtra("emulator"))
        assertEquals("", own.getExtra("enableRelativeMouse"))
        assertFalse(preferences.getBoolean(VnMediaDebug.FULL_PREF_KEY, true))
        assertFalse(preferences.contains("enable_winlator_logs"))
        // Only the result is still to be shown.
        assertTrue(RunController.needsScreen(context))
        after.shown = true
        RunController.store(context).save(after)
        assertFalse(RunController.needsScreen(context))
    }

    @Test fun displayXIsOffDuringTheTestOnly() {
        val game = shortcut("Delta")
        game.useDisplayX = true
        game.saveData()
        val state = RunController.create(context, listOf(game), RunOptions())
        assertFalse(RunController.prepare(context, state, state.games[0])!!.useDisplayX)
        // A second start changes nothing more.
        RunController.prepare(context, state, state.games[0])
        assertEquals(1, Regex("DisplayX").findAll(state.games[0].saveNote).count())
        state.stopped = true
        RunController.cleanup(context, state)
        assertTrue(Shortcut(game.container, game.file).useDisplayX)
    }

    private fun save(game: Shortcut, name: String, text: String) =
        File(game.container.rootDir, ".wine/drive_c/users/xuser/Documents/${game.name}/$name")
            .apply { parentFile!!.mkdirs(); writeText(text) }

    @Test fun aCopyThatWasNeverPutBackIsKeptAndNewSavesAreNamed() {
        val game = shortcut("Gamma")
        val own = save(game, "slot.sav", "the player's")
        val first = RunController.create(context, listOf(game), RunOptions(), 1000)
        RunController.prepare(context, first, first.games[0])
        assertEquals(SaveState.BACKED_UP, first.games[0].saveState)
        // The copy stays behind (as after a failed restore); the game's state is forgotten.
        val copy = File(first.games[0].saveBackup)
        val bytes = copy.readBytes()
        first.games[0].original = null
        own.writeText("changed by a test")

        val second = RunController.create(context, listOf(game), RunOptions(), 2000)
        RunController.prepare(context, second, second.games[0])
        val kept = GameSaveManager.keptTestCopies(game)
        assertEquals(1, kept.size)
        assertArrayEquals(bytes, kept[0].readBytes())
        assertTrue(GameSaveManager.isSafetyCopy(kept[0]))
        assertTrue(kept[0].name in second.games[0].saveNote)

        save(game, "system.dat", "read flags")
        TestRun.stop(second, "stopped")
        RunController.cleanup(context, second)
        assertEquals("changed by a test", own.readText())
        assertTrue("Documents/Gamma/system.dat" in second.games[0].saveNote)
        assertTrue(save(game, "slot.sav", "x").parentFile!!.resolve("system.dat").isFile)
    }

    @Test fun aStoppedRunPacksEveryGameEvenWhenItsShortcutIsGone() {
        val games = listOf(shortcut("Alpha"), shortcut("Beta"))
        val state = RunController.create(context, games, RunOptions())
        TestRun.startAttempt(state, 0, 1000)
        File(RunController.store(context).runDir(state.id), "shots/0/1-00_end.jpg").apply { parentFile!!.mkdirs(); writeText("jpg") }
        TestRun.interrupt(state, 0, "stopped by the user")
        games.forEach { assertTrue(it.file.delete()) }
        RunController.cleanup(context, state)
        val report = RunController.report(context, state)
        assertEquals(listOf("Alpha", "Beta"), report.games.map { it.title })
        ZipFile(RunController.pack(context, state, report)).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            assertTrue("report.json" in names && "report.txt" in names)
            assertTrue(names.toString(), names.any { it.endsWith("screenshots/1-00_end.jpg") })
        }
    }

    @Test fun stoppingGivesEverySettingBackAndKeepsAReport() {
        val games = listOf(shortcut("Alpha"), shortcut("Beta"))
        val state = RunController.create(context, games, RunOptions())
        RunController.prepare(context, state, state.games[0])!!.apply { putExtra("screenSize", "1600x900"); saveData() }
        TestRun.stop(state, "stopped")
        RunController.cleanup(context, state)
        assertEquals("", Shortcut(games[0].container, games[0].file).getExtra("screenSize"))
        val report = RunController.report(context, state)
        assertEquals(listOf("Alpha", "Beta"), report.games.map { it.title })
        assertTrue(RunController.pack(context, state, report).length() > 0)
    }
}

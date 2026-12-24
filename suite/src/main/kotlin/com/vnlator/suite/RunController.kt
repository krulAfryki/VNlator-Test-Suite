package com.vnlator.suite

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.preference.PreferenceManager
import com.winlator.cmod.XServerDisplayActivity
import com.winlator.cmod.container.ContainerManager
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.GPUInformation
import com.winlator.cmod.core.GameSaveManager
import com.winlator.cmod.core.VnEngine
import com.winlator.cmod.core.VnLogSession
import com.winlator.cmod.core.VnMediaDebug
import com.winlator.cmod.core.VnUpdates
import com.winlator.cmod.ui.library.GameStatsLoader
import com.winlator.cmod.widget.LogView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Starts, continues and ends a test run: everything that touches the games' settings and saves. */
object RunController {
    /** Settings, "Compatibility test mode". */
    const val PREF = "test_lab"
    /** Intent extra of a game started by a run: the run's id. */
    const val EXTRA_RUN = "testlab_run"
    private const val TAG = "TestLab"

    private const val WINLATOR_LOGS = "enable_winlator_logs"
    private val PREFERENCES = listOf(VnMediaDebug.FULL_PREF_KEY, WINLATOR_LOGS)

    /** Shortcut settings a run may change; all of them come back afterwards. */
    val EXTRAS = listOf("emulator", "fexcorePreset", "box64Preset", "box64Version", "dxwrapperConfig", "screenSize",
        "fitGameWindow", "startTried", "ddrawAsked", "screenAsked", "enableRelativeMouse", "disableMouse", "simTouchScreen",
        "useDisplayX", "lastRunAt")
    /** Input settings that would swallow the player's clicks. */
    private val PLAYABLE = listOf("enableRelativeMouse", "disableMouse", "simTouchScreen")

    @JvmStatic
    fun isEnabled(context: Context) = PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF, false)

    @JvmStatic
    fun store(context: Context) = RunStore(File(context.filesDir, "testlab"))

    /**
     * True while the app has to go back to the test screen: a run goes on, settings or saves wait to be restored,
     * or the results were not shown yet.
     */
    @JvmStatic
    fun needsScreen(context: Context): Boolean = File(context.filesDir, "testlab/run.json").isFile &&
        store(context).load()?.let(::needsScreen) == true

    fun needsScreen(state: RunState): Boolean =
        state.active || !state.shown || state.preferences != null || state.games.any { it.original != null }

    fun shortcuts(context: Context): List<Shortcut> =
        ContainerManager(context).loadShortcuts().sortedBy { it.name.lowercase(Locale.ROOT) }

    fun shortcut(context: Context, game: RunGame): Shortcut? {
        val file = File(game.shortcutPath)
        val container = ContainerManager(context).getContainerById(game.containerId)
        return if (file.isFile && container != null) Shortcut(container, file) else null
    }

    fun create(context: Context, shortcuts: List<Shortcut>, options: RunOptions, now: Long = System.currentTimeMillis()): RunState {
        val store = store(context)
        store.load()?.let { old -> old.stopped = true; cleanup(context, old) }
        store.delete()
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(now))
        val state = TestRun.create(id, now, options, shortcuts.map { RunGame(it.file.path, it.container.id, it.name) })
        applyPreferences(context, state)
        store.save(state)
        store.prune(id)
        return state
    }

    /** The full debug log and the Winlator log are on while the run goes; the user's settings are remembered. */
    fun applyPreferences(context: Context, state: RunState) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        if (state.preferences == null)
            state.preferences = PREFERENCES.associateWith { if (preferences.contains(it)) preferences.getBoolean(it, false) else null }
        val editor = preferences.edit()
        for (key in PREFERENCES) editor.putBoolean(key, true)
        editor.commit()
    }

    private fun restorePreferences(context: Context, state: RunState) {
        val saved = state.preferences ?: return
        val editor = PreferenceManager.getDefaultSharedPreferences(context).edit()
        for ((key, value) in saved) if (value == null) editor.remove(key) else editor.putBoolean(key, value)
        editor.commit()
        state.preferences = null
    }

    /**
     * Gives finished games (all games when the run does not go on) their own settings and saves back.
     * The game must not be running any more. Safe to call again.
     */
    fun cleanup(context: Context, state: RunState) {
        for (game in state.games) {
            val over = game.state == GameState.DONE || !state.active
            if (!over) continue
            if (game.state == GameState.RETRY) { game.state = GameState.PENDING; game.setup = "" }
            val original = game.original ?: continue
            val shortcut = shortcut(context, game)
            if (shortcut != null) {
                for ((key, value) in original) shortcut.putExtra(key, value)
                shortcut.saveData()
                restoreSaves(shortcut, game)
                noteNewSaves(context, state, shortcut, game)
            }
            game.original = null
        }
        if (!state.active) restorePreferences(context, state)
    }

    /** The settings of a game before its first start, its saves, and input settings the player can work with. */
    fun prepare(context: Context, state: RunState, game: RunGame): Shortcut? {
        val shortcut = shortcut(context, game) ?: return null
        if (game.original == null) {
            game.original = EXTRAS.associateWith { shortcut.getExtra(it, null) }
            backupSaves(shortcut, game)
            val list = savesList(context, state, game)
            list.parentFile?.mkdirs()
            list.writeText(GameSaveManager.saveFiles(shortcut).joinToString("\n"))
            if (shortcut.useDisplayX) note(game, "Tested with the normal renderer instead of DisplayX, whose picture the test cannot read.")
        }
        if (shortcut.useDisplayX) shortcut.useDisplayX = false
        for (key in PLAYABLE) shortcut.putExtra(key, "0")
        shortcut.saveData()
        return shortcut
    }

    /** The save files a game had before its first start. */
    private fun savesList(context: Context, state: RunState, game: RunGame) = File(store(context).runDir(state.id),
        "saves-before/${game.containerId}-${Integer.toHexString(game.shortcutPath.hashCode())}.txt")

    private fun note(game: RunGame, text: String) { game.saveNote = listOf(game.saveNote, text).filter { it.isNotEmpty() }.joinToString(" ") }

    /** Says which save files are new since [prepare]; they stay where they are. */
    private fun noteNewSaves(context: Context, state: RunState, shortcut: Shortcut, game: RunGame) {
        val list = savesList(context, state, game)
        if (!list.isFile) return
        val new = GameSaveManager.saveFiles(shortcut) - list.readText().split('\n').toSet()
        if (new.isNotEmpty()) note(game, "The test left new save files (nothing was deleted): " + new.take(8).joinToString(", ") +
            if (new.size > 8) " and ${new.size - 8} more." else ".")
        list.delete()
    }

    private fun backupSaves(shortcut: Shortcut, game: RunGame) {
        val result = GameSaveManager.backupBeforeTest(shortcut)
        GameSaveManager.keptTestCopies(shortcut).firstOrNull()?.let {
            note(game, "A copy of the saves from an earlier test that was never put back is kept: $it.")
        }
        when {
            result.ok -> { game.saveState = SaveState.BACKED_UP; game.saveBackup = result.path }
            result.error == "No per-game save location detected" || result.error == "No save files to back up" ||
                result.error == "Wine profile not found" -> game.saveState = SaveState.NOTHING_TO_SAVE
            else -> {
                game.saveState = SaveState.BACKUP_FAILED
                note(game, "The saves could not be backed up (${result.error}); they were not restored after the test.")
            }
        }
    }

    private fun restoreSaves(shortcut: Shortcut, game: RunGame) {
        if (game.saveState != SaveState.BACKED_UP) return
        val archive = File(game.saveBackup)
        val result = GameSaveManager.restoreAfterTest(shortcut, archive)
        if (result.ok) {
            game.saveState = SaveState.RESTORED
            archive.delete()
        } else {
            game.saveState = SaveState.RESTORE_FAILED
            note(game, "The saves could not be restored (${result.error}). The copy from before the test is $archive.")
            Log.e(TAG, game.saveNote)
        }
    }

    fun launch(activity: Activity, state: RunState, shortcut: Shortcut) {
        activity.startActivity(Intent(activity, XServerDisplayActivity::class.java).apply {
            putExtra("container_id", shortcut.container.id)
            putExtra("shortcut_path", shortcut.file.path)
            putExtra("shortcut_name", shortcut.name)
            putExtra("disableXinput", shortcut.getExtra("disableXinput", "0"))
            putExtra("native_rendering", shortcut.rendererNative)
            putExtra(EXTRA_RUN, state.id)
        })
    }

    /** A report for a game that was not played: what is known about it, with [outcome] and [reason]. */
    fun emptyReport(context: Context, game: RunGame, outcome: Outcome, reason: String): GameReport {
        val shortcut = shortcut(context, game)
        val exe = shortcut?.let { GameStatsLoader.resolveExeFile(it) }
        return GameReport(game.name, exe = exe?.name.orEmpty(), engine = exe?.let(::engine).orEmpty(),
            container = shortcut?.container?.name.orEmpty(), outcome = outcome, reason = reason, moviesInFiles = movies(context, exe))
    }

    fun engine(exe: File): String = VnEngine.gameDirOf(exe)?.let { VnEngine.forFolder(it) }?.name.orEmpty()

    private fun movies(context: Context, exe: File?): MoviesInFiles =
        exe?.let { VnEngine.gameDirOf(it) }?.let { MovieScan.cached(it, store(context).root)?.state } ?: MoviesInFiles.UNKNOWN

    /** The result of a game whose app process died while it ran. */
    fun crashed(context: Context, game: RunGame): AttemptResult {
        val stalled = store(context).takeStalled()
        val report = emptyReport(context, game, Outcome.CRASHED,
            if (stalled) "the app stopped answering" else "the app itself stopped while the game ran")
        return AttemptResult(Outcome.CRASHED, report.reason, game.setup, report.copy(setup = game.setup).toJson())
    }

    // ---- the report ----

    private fun iso(time: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(time))

    fun report(context: Context, state: RunState): TestReport {
        val games = state.games.map { game ->
            val best = game.best
            val report = best?.report?.let(GameReport::fromJson) ?: emptyReport(context, game, game.outcome,
                best?.reason ?: if (state.stopped) "the test was stopped before this game was tested" else "")
            val notes = ArrayList(report.problems)
            if (game.history.size > 1) notes.addAll(game.history)
            if (game.saveNote.isNotEmpty()) notes.add(game.saveNote)
            report.copy(starts = game.history.size, problems = notes)
        }
        val app = VnLogSession.buildText(try {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(context.packageName, android.content.pm.PackageManager.GET_META_DATA)
                .metaData?.getString("com.winlator.cmod.ACTIONS_BUILD")
        } catch (e: android.content.pm.PackageManager.NameNotFoundException) { null })
        val build = Regex("""build=#?(\S+)""").find(app)?.groupValues?.get(1).orEmpty()
        val commit = Regex("""commit=(\S+)""").find(app)?.groupValues?.get(1).orEmpty()
        val patches = try { VnUpdates.source(context).label() } catch (e: Exception) { "" }
        val gpu = try { GPUInformation.getRenderer(null, context).orEmpty() } catch (e: Throwable) { "" }
        val device = DeviceInfo("${Build.MANUFACTURER} ${Build.MODEL}",
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE, gpu, Build.VERSION.RELEASE.orEmpty())
        val ended = if (state.endedAt > 0) state.endedAt else System.currentTimeMillis()
        return TestReport(device, AppBuild(build, commit, patches), iso(state.startedAt), iso(ended), games)
    }

    /** The logs, pictures and settings of every game, for the zip. */
    fun files(context: Context, state: RunState): List<GameFiles> {
        val runDir = store(context).runDir(state.id)
        val logsRoot = LogView.getLogsRoot(context)
        return state.games.mapIndexed { i, game ->
            val logs = File(logsRoot, LogView.folderFor(game.name)).listFiles { f ->
                f.isFile && f.lastModified() >= state.startedAt - 1000
            }.orEmpty().sortedBy { it.name }
            val shots = File(runDir, "shots/$i").listFiles().orEmpty().sortedBy { it.name }
            val texts = LinkedHashMap<String, String>()
            shortcut(context, game)?.let { shortcut ->
                if (shortcut.file.isFile) texts["settings/shortcut.desktop"] = shortcut.file.readText()
                val config = File(shortcut.container.rootDir, ".container")
                if (config.isFile) texts["settings/container.json"] = config.readText()
            }
            GameFiles(game.name, logs, shots, texts)
        }
    }

    /** Writes report.json and the zip of a run into its folder; returns the zip. */
    fun pack(context: Context, state: RunState, report: TestReport = report(context, state)): File {
        val dir = store(context).runDir(state.id)
        dir.mkdirs()
        File(dir, "report.json").writeText(report.toJson())
        val zip = File(dir, ReportZip.fileName(report))
        ReportZip.write(zip, report, files(context, state))
        return zip
    }
}

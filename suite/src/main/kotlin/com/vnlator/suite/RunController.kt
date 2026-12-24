package com.vnlator.suite

import android.os.Build
import android.util.Log
import com.winlator.cmod.suite.CompatResult
import com.winlator.cmod.suite.HostGame
import com.winlator.cmod.suite.HostSaves
import com.winlator.cmod.suite.SuiteHost
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Starts, continues and ends a test run: everything that touches the games' settings and saves, through the app. */
object RunController {
    private const val TAG = "TestLab"

    fun store(host: SuiteHost) = RunStore(host.dataDir)

    /**
     * True while the app has to go back to the test screen: a run goes on, settings or saves wait to be restored,
     * or the results were not shown yet.
     */
    fun needsScreen(host: SuiteHost): Boolean = File(host.dataDir, "run.json").isFile &&
        store(host).load()?.let(::needsScreen) == true

    fun needsScreen(state: RunState): Boolean =
        state.active || !state.shown || state.preferences != null || state.games.any { it.original != null }

    fun game(host: SuiteHost, game: RunGame): HostGame? = host.game(game.shortcutPath, game.containerId)

    fun create(host: SuiteHost, games: List<HostGame>, options: RunOptions, now: Long = System.currentTimeMillis()): RunState {
        val store = store(host)
        store.load()?.let { old -> old.stopped = true; cleanup(host, old) }
        store.delete()
        val id = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(now))
        val state = TestRun.create(id, now, options, games.map { RunGame(it.shortcutPath, it.containerId, it.name) })
        applyPreferences(host, state)
        store.save(state)
        store.prune(id)
        return state
    }

    /** The log switches a run needs are on while it goes; the user's settings are remembered. */
    fun applyPreferences(host: SuiteHost, state: RunState) {
        val switches = host.debugSwitches()
        if (state.preferences == null) state.preferences = switches
        host.setDebugSwitches(switches.keys.associateWith { true })
    }

    private fun restorePreferences(host: SuiteHost, state: RunState) {
        host.setDebugSwitches(state.preferences ?: return)
        state.preferences = null
    }

    /**
     * Gives finished games (all games when the run does not go on) their own settings and saves back.
     * The game must not be running any more. Safe to call again.
     */
    fun cleanup(host: SuiteHost, state: RunState) {
        for (game in state.games) {
            val over = game.state == GameState.DONE || !state.active
            if (!over) continue
            if (game.state == GameState.RETRY) { game.state = GameState.PENDING; game.setup = "" }
            val original = game.original ?: continue
            val found = game(host, game)
            if (found != null) {
                found.restoreSettings(original)
                restoreSaves(found, game)
                noteNewSaves(host, state, found, game)
            }
            game.original = null
        }
        if (!state.active) restorePreferences(host, state)
    }

    /** The settings of a game before its first start, its saves, and input settings the player can work with. */
    fun prepare(host: SuiteHost, state: RunState, game: RunGame): HostGame? {
        val found = game(host, game) ?: return null
        if (game.original == null) {
            game.original = found.settings()
            backupSaves(found, game)
            val list = savesList(host, state, game)
            list.parentFile?.mkdirs()
            list.writeText(found.saveFiles().joinToString("\n"))
        }
        val changed = found.makePlayable()
        if (changed.isNotEmpty() && changed !in game.saveNote) note(game, changed)
        return found
    }

    /** The save files a game had before its first start. */
    private fun savesList(host: SuiteHost, state: RunState, game: RunGame) = File(store(host).runDir(state.id),
        "saves-before/${game.containerId}-${Integer.toHexString(game.shortcutPath.hashCode())}.txt")

    private fun note(game: RunGame, text: String) { game.saveNote = listOf(game.saveNote, text).filter { it.isNotEmpty() }.joinToString(" ") }

    /** Says which save files are new since [prepare]; they stay where they are. */
    private fun noteNewSaves(host: SuiteHost, state: RunState, found: HostGame, game: RunGame) {
        val list = savesList(host, state, game)
        if (!list.isFile) return
        val new = found.saveFiles() - list.readText().split('\n').toSet()
        if (new.isNotEmpty()) note(game, "The test left new save files (nothing was deleted): " + new.take(8).joinToString(", ") +
            if (new.size > 8) " and ${new.size - 8} more." else ".")
        list.delete()
    }

    private fun backupSaves(found: HostGame, game: RunGame) {
        val result = found.backupSaves()
        if (result.keptCopy.isNotEmpty())
            note(game, "A copy of the saves from an earlier test that was never put back is kept: ${result.keptCopy}.")
        when (result.state) {
            HostSaves.BACKED_UP -> { game.saveState = SaveState.BACKED_UP; game.saveBackup = result.path }
            HostSaves.NOTHING_TO_SAVE -> game.saveState = SaveState.NOTHING_TO_SAVE
            HostSaves.FAILED -> {
                game.saveState = SaveState.BACKUP_FAILED
                note(game, "The saves could not be backed up (${result.error}); they were not restored after the test.")
            }
        }
    }

    private fun restoreSaves(found: HostGame, game: RunGame) {
        if (game.saveState != SaveState.BACKED_UP) return
        val error = found.restoreSaves(game.saveBackup)
        if (error == null) {
            game.saveState = SaveState.RESTORED
            File(game.saveBackup).delete()
        } else {
            game.saveState = SaveState.RESTORE_FAILED
            note(game, "The saves could not be restored ($error). The copy from before the test is ${game.saveBackup}.")
            Log.e(TAG, game.saveNote)
        }
    }

    /** A report for a game that was not played: what is known about it, with [outcome] and [reason]. */
    fun emptyReport(host: SuiteHost, game: RunGame, outcome: Outcome, reason: String): GameReport {
        val found = game(host, game)
        // Reading a game's folder for movies is slow the first time: only for games the run got to.
        val movies = if (found != null && game.attempts > 0) MoviesInFiles.of(found.movies().state) else MoviesInFiles.UNKNOWN
        return GameReport(game.name, vndb = found?.vndb.orEmpty(), exe = found?.exe?.name.orEmpty(), engine = found?.engineName.orEmpty(),
            container = found?.containerName.orEmpty(), outcome = outcome, reason = reason, moviesInFiles = movies)
    }

    /** The result of a game whose app process died while it ran. */
    fun crashed(host: SuiteHost, game: RunGame): AttemptResult {
        val stalled = store(host).takeStalled()
        val report = emptyReport(host, game, Outcome.CRASHED,
            if (stalled) "the app stopped answering" else "the app itself stopped while the game ran")
        return AttemptResult(Outcome.CRASHED, report.reason, game.setup, report.copy(setup = game.setup).toJson())
    }

    // ---- the report ----

    private fun iso(time: Long) = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(time))

    fun report(host: SuiteHost, state: RunState): TestReport {
        val games = state.games.map { game ->
            val best = game.best
            val report = best?.report?.let(GameReport::fromJson) ?: emptyReport(host, game, game.outcome,
                best?.reason ?: if (state.stopped) "the test was stopped before this game was tested" else "")
            val notes = ArrayList(report.problems)
            if (game.history.size > 1) notes.addAll(game.history)
            if (game.saveNote.isNotEmpty()) notes.add(game.saveNote)
            report.copy(starts = game.history.size, problems = notes)
        }
        val app = host.app
        val device = DeviceInfo("${Build.MANUFACTURER} ${Build.MODEL}",
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else Build.HARDWARE, app.gpu, Build.VERSION.RELEASE.orEmpty())
        val ended = if (state.endedAt > 0) state.endedAt else System.currentTimeMillis()
        return TestReport(device, AppBuild(app.build, app.commit, app.patches), iso(state.startedAt), iso(ended), games)
    }

    /**
     * What a run says about each game it tested, for the library and the compatibility list. [device] adds the phone
     * model to the note (for the public list, where results of many phones meet).
     */
    fun results(report: TestReport, device: Boolean = false): List<CompatResult> =
        report.games.filter { testStatus(it) != TestStatus.NOT_TESTED }.map {
            val note = listOf(it.reason, report.device.model.takeIf { device }.orEmpty())
                .filter { s -> s.isNotEmpty() }.joinToString(" - ")
            CompatResult(it.title, it.vndb, testStatus(it).name.lowercase(Locale.ROOT), movieState(it).name.lowercase(Locale.ROOT),
                cleanText(VnLogText.redact(note), 300), report.app.build, report.started)
        }

    /** The logs, pictures and settings of every game, for the zip. */
    fun files(host: SuiteHost, state: RunState): List<GameFiles> {
        val runDir = store(host).runDir(state.id)
        return state.games.mapIndexed { i, game ->
            val logs = host.logs(game.name, state.startedAt - 1000).filter { it.isFile }.sortedBy { it.name }
            val shots = File(runDir, "shots/$i").listFiles().orEmpty().sortedBy { it.name }
            val texts = game(host, game)?.settingsFiles().orEmpty().entries
                .associate { "settings/" + it.key.substringAfterLast('/') to it.value }
            GameFiles(game.name, logs, shots, texts)
        }
    }

    /** Writes report.json and the zip of a run into its folder; returns the zip. */
    fun pack(host: SuiteHost, state: RunState, report: TestReport = report(host, state)): File {
        val dir = store(host).runDir(state.id)
        dir.mkdirs()
        File(dir, "report.json").writeText(report.toJson())
        val zip = File(dir, ReportZip.fileName(report))
        ReportZip.write(zip, report, files(host, state))
        return zip
    }
}

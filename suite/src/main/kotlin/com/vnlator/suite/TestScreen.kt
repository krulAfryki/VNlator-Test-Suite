package com.vnlator.suite

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.winlator.cmod.suite.HostGame
import com.winlator.cmod.suite.SuiteHost
import com.winlator.cmod.suite.SuiteScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The screens of the compatibility test, and what happens between two games of a run: the app restarts after every
 * game, opens this screen again, and it gives the last game its settings back and starts the next one.
 */
class TestScreen(private val host: SuiteHost, private val activity: AppCompatActivity) : SuiteScreen {
    private class Progress(val headline: String, val message: String, val finished: List<Pair<String, Outcome>>, val stoppable: Boolean)
    private data class Result(val report: TestReport, val pictures: Map<String, List<Bitmap>>, val state: RunState?, val zip: File?,
                              val busy: Boolean, val list: Map<String, String>)

    private var setup by mutableStateOf<SetupModel?>(null)
    private var progress by mutableStateOf<Progress?>(null)
    private var result by mutableStateOf<Result?>(null)
    private var games = emptyList<HostGame>()
    private var runner: Job? = null
    private var waiting: Pair<List<HostGame>, RunOptions>? = null
    private val store = RunController.store(host)
    private val scope get() = activity.lifecycleScope

    override val view: View = ComposeView(activity).apply {
        setContent {
            SuiteTheme {
                val current = result
                val running = progress
                val model = setup
                when {
                    running != null -> ProgressScreen(running.headline, running.message, running.finished,
                        if (running.stoppable) ::stopRun else null)
                    current != null -> ResultScreen(current.report, current.pictures, current.state?.stopReason.orEmpty(),
                        current.state?.let { it.stopped && !it.finished } == true, current.busy, resultActions, host.canPublish,
                        list = current.list)
                    model != null -> SetupScreen(model, setupActions) { choice ->
                        games.firstOrNull { it.shortcutPath == choice.key }?.let { Badge(it) }
                    }
                }
            }
        }
    }

    init {
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val state = store.load()
        if (state != null && RunController.needsScreen(state)) continueRun() else showSetup()
    }

    /** What is known about a game: tested before, or a copy protection that stops it. */
    @Composable
    private fun Badge(game: HostGame) {
        // The protection is read from the game's folder.
        val info by produceState<Pair<String, String?>?>(null, game.shortcutPath) {
            value = withContext(Dispatchers.IO) { game.status to game.protection }
        }
        val (status, protection) = info ?: return
        val known = statusOf(status).takeIf { it != TestStatus.NOT_TESTED }
        Column {
            if (known != null) Text(Texts.status(known), style = MaterialTheme.typography.bodySmall, color = colorOf(known))
            if (protection != null) Text(protection, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }

    override fun onResume() {
        setup?.let { setup = SetupModel(it.games, it.options, warnings(), overlayAllowed(), it.pastRuns) }
    }

    override fun onBack(): Boolean = when {
        progress != null -> { stopRun(); true }
        result != null -> { showSetup(); true }
        else -> false
    }

    override fun onPermissionResult() {
        val (games, options) = waiting ?: return
        waiting = null
        // A refused notification permission only hides the Stop button there; without the files nothing starts.
        if (storageAllowed()) start(games, options)
    }

    override fun onDestroy() {
        runner?.cancel()
    }

    // ---- between games ----

    private fun continueRun() {
        setup = null
        result = null
        progress = Progress("", Texts.preparing, emptyList(), false)
        runner?.cancel()
        runner = scope.launch {
            val state = withContext(Dispatchers.IO) { settle() } ?: return@launch showSetup()
            val index = TestRun.next(state)
            if (index == null) showResults(state) else startGame(state, index)
        }
    }

    /** What the last session of the app left behind: a crash, settings and saves to restore. */
    private fun settle(): RunState? {
        val state = store.load() ?: return null
        store.beat()
        if (store.stopRequested()) {
            TestRun.stop(state, "stopped from the notification")
            store.clearStop()
        }
        TestRun.recover(state, System.currentTimeMillis()) { RunController.crashed(host, it) }
        RunController.cleanup(host, state)
        if (state.active) TestRun.noteResume(state)
        if (!state.active) RunController.cleanup(host, state)
        store.save(state)
        return state
    }

    private suspend fun startGame(state: RunState, index: Int) {
        val game = state.games[index]
        val headline = Texts.nextGame(index + 1, state.games.size, game.name)
        val done = state.games.filter { it.state == GameState.DONE }.map { it.name to it.outcome }
        fun show(message: String) {
            store.beat()
            progress = Progress(headline, message, done, true)
        }
        RunController.applyPreferences(host, state)
        store.save(state)
        host.startWatchdog()
        cool(::show)
        // Somebody pressed the power button: a game started now would run behind the lock screen.
        while (screenOff(activity) && !store.stopRequested()) {
            show(Texts.screenOff)
            delay(5000)
        }
        for (seconds in COUNTDOWN downTo 1) {
            show(Texts.startingIn(seconds))
            delay(1000)
            if (store.stopRequested()) return stopRun()
        }
        show(Texts.preparing)
        val prepared = withContext(Dispatchers.IO) {
            val prepared = try {
                store.beat()
                RunController.prepare(host, state, game)
            } catch (e: RuntimeException) {
                Log.e(TAG, "cannot prepare ${game.name}", e)
                null
            }
            val exe = prepared?.exe
            if (prepared == null || exe == null || !exe.isFile) {
                val reason = if (prepared == null) "the shortcut or its container is gone" else "the program file is missing"
                val report = RunController.emptyReport(host, game, Outcome.NO_START, reason)
                TestRun.skip(state, index, AttemptResult(Outcome.NO_START, reason, "", report.toJson()), System.currentTimeMillis())
                RunController.cleanup(host, state)
                store.save(state)
                null
            } else {
                TestRun.startAttempt(state, index, System.currentTimeMillis())
                store.save(state)
                prepared
            }
        }
        if (prepared == null) return continueRun()
        host.launch(activity, prepared, state.id)
        activity.finish()
    }

    /** Waits while the battery is too warm. */
    private suspend fun cool(show: (String) -> Unit) {
        var temperature = battery()?.first ?: return
        if (temperature <= HOT) return
        var waited = 0
        while (temperature > COOL && waited < MAX_COOLING_S && !store.stopRequested()) {
            show(Texts.cooling(String.format(Locale.getDefault(), "%.1f", temperature)))
            delay(10_000)
            waited += 10
            temperature = battery()?.first ?: return
        }
    }

    /** Temperature in °C and charge in percent with "is charging". */
    private fun battery(): Triple<Double, Int, Boolean>? {
        val intent = activity.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        return Triple(intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0, level,
            intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0)
    }

    private fun stopRun() {
        runner?.cancel()
        store.requestStop()
        continueRun()
    }

    // ---- results ----

    private suspend fun showResults(state: RunState) {
        host.stopWatchdog()
        progress = Progress("", Texts.packing, emptyList(), false)
        val built = withContext(Dispatchers.IO) {
            val report = RunController.report(host, state)
            var zip: File? = null
            var error: String? = null
            try {
                zip = RunController.pack(host, state, report)
            } catch (e: java.io.IOException) {
                Log.e(TAG, "pack", e)
                error = e.message
            }
            if (!state.shown) {
                host.recordResults(RunController.results(report))
                state.shown = true
                store.save(state)
                store.prune(state.id)
            }
            Result(report, pictures(state), state, zip, false, listed(report)) to error
        }
        built.second?.let { toast(Texts.exportFailed(it)) }
        progress = null
        result = built.first
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    /** What the public list says about the games of [report]. Blocking. */
    private fun listed(report: TestReport): Map<String, String> {
        val titles = report.games.mapTo(HashSet()) { it.title }
        return host.games().filter { it.name in titles }.associate { it.name to it.status }
    }

    /** One game at a time: a game that is about to be fixed must not be reported as broken along with the others. */
    private fun publish(game: GameReport) {
        val shown = result ?: return
        val one = RunController.results(shown.report.copy(games = listOf(game)), device = true).singleOrNull() ?: return
        host.confirm(activity, Texts.publish, Texts.publishText(one.title, testStatus(game), movieState(game), one.note),
            Texts.publishYes, Texts.cancel) {
            result = result?.copy(busy = true)
            host.publish(listOf(one)) { error ->
                if (activity.isDestroyed) return@publish
                scope.launch {
                    val list = withContext(Dispatchers.IO) { listed(shown.report) }
                    result = result?.copy(busy = false, list = list)
                    host.info(activity, Texts.publish, error?.let(Texts::publishFailed) ?: Texts.published)
                }
            }
        }
    }

    /** A few pictures per game: title, story and the movies, else the last ones. */
    private fun pictures(state: RunState): Map<String, List<Bitmap>> = state.games.mapIndexed { i, game ->
        val files = File(store.runDir(state.id), "shots/$i").listFiles().orEmpty().sortedBy { it.name }
        val picked = (files.filter { it.name.contains("title") || it.name.contains("story") || it.name.contains("movie") || it.name.contains("_end") }
            .ifEmpty { files }).takeLast(6)
        val options = BitmapFactory.Options().apply { inSampleSize = 3 }
        game.name to picked.mapNotNull { BitmapFactory.decodeFile(it.path, options) }
    }.toMap()

    private fun openPastRun(id: String) {
        scope.launch {
            val opened = withContext(Dispatchers.IO) {
                val dir = store.runDir(id)
                val json = File(dir, "report.json")
                val report = if (json.isFile) TestReport.fromJson(json.readText()) else null
                report?.let {
                    Result(it, emptyMap(), null, dir.listFiles().orEmpty().firstOrNull { f -> f.name.endsWith(".zip") }, false, listed(it))
                }
            }
            if (opened != null) {
                setup = null
                result = opened
            }
        }
    }

    private val resultActions = object : ResultActions {
        override fun export() {
            val zip = result?.zip ?: return
            host.saveToDownloads(zip)?.let { toast(Texts.savedDownload(it.name)) }
            host.share(activity, zip)
        }

        override fun publish(game: GameReport) = this@TestScreen.publish(game)

        override fun retryFailed() {
            val shown = result ?: return
            val failed = shown.report.games.filter { testStatus(it) == TestStatus.BROKEN || testStatus(it) == TestStatus.MINOR }
                .mapTo(HashSet()) { it.title }
            scope.launch {
                val again = withContext(Dispatchers.IO) { allGames().filter { it.name in failed } }
                if (again.isNotEmpty()) askThenStart(again, shown.state?.options ?: options())
            }
        }

        override fun resume() {
            val state = store.load() ?: return
            TestRun.resume(state)
            state.shown = false
            store.clearStop()
            RunController.applyPreferences(host, state)
            store.save(state)
            continueRun()
        }

        override fun done() = activity.finish()
    }

    private fun allGames() = host.games().sortedBy { it.name.lowercase(Locale.ROOT) }

    // ---- setup ----

    private fun showSetup() {
        progress = null
        result = null
        setup = SetupModel(setup?.games, options(), warnings(), overlayAllowed(), emptyList())
        scope.launch {
            val (choices, past) = withContext(Dispatchers.IO) {
                games = allGames()
                val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                val parse = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
                games.map { GameChoice(it.shortcutPath, it.name, it.engineName, it.cover(), true) } to store.runs().filter { File(it, "report.json").isFile }.map {
                    PastRun(it.name, try { format.format(parse.parse(it.name)!!) } catch (e: java.text.ParseException) { it.name })
                }
            }
            val model = setup ?: return@launch
            setup = SetupModel(choices, model.options, model.warnings, model.overlayAllowed, past)
        }
    }

    private fun options(): RunOptions {
        val p = preferences()
        return RunOptions(p.getInt("minutes", 10), p.getInt("tries", TestRun.MAX_TRIES),
            if (p.getBoolean("goOn", false)) AfterMovie.GO_ON else AfterMovie.NEXT_GAME, p.getBoolean("dim", false))
    }

    private fun preferences() = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun storageAllowed() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(activity, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Android must not have anything to ask once the run goes; the app hands the answer to [onPermissionResult]. */
    private fun askThenStart(games: List<HostGame>, options: RunOptions) {
        if (!storageAllowed()) {
            toast(Texts.warnFiles)
            if (Build.VERSION.SDK_INT >= 30) {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:${activity.packageName}")))
            } else ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_STORAGE)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(activity,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            waiting = games to options
            ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            return
        }
        start(games, options)
    }

    private fun overlayAllowed() = Settings.canDrawOverlays(activity)

    private fun warnings(): List<String> {
        val out = ArrayList<String>()
        battery()?.let { (temperature, level, charging) ->
            if (!charging && level < 25) out.add(Texts.warnBattery(level))
            if (temperature > HOT) out.add(Texts.warnHeat(String.format(Locale.getDefault(), "%.1f", temperature)))
        }
        if (StatFs(host.dataDir.apply { mkdirs() }.path).availableBytes < 1L shl 30) out.add(Texts.warnStorage)
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) out.add(Texts.warnFiles)
        return out
    }

    private val setupActions = object : SetupActions {
        private fun change(games: List<GameChoice>?, options: RunOptions? = null) {
            val model = setup ?: return
            setup = SetupModel(games, options ?: model.options, model.warnings, model.overlayAllowed, model.pastRuns)
        }

        private fun check(predicate: (GameChoice) -> Boolean) =
            change(setup?.games?.map { it.copy(checked = predicate(it)) })

        override fun toggle(key: String) =
            change(setup?.games?.map { if (it.key == key) it.copy(checked = !it.checked) else it })

        override fun selectAll(on: Boolean) = check { on }

        override fun selectUntested() {
            scope.launch {
                val untested = withContext(Dispatchers.IO) {
                    games.filter { it.status == "untested" }.mapTo(HashSet()) { it.shortcutPath }
                }
                check { it.key in untested }
            }
        }

        override fun options(options: RunOptions) {
            preferences().edit().putInt("minutes", options.minutes).putInt("tries", options.tries)
                .putBoolean("goOn", options.afterMovie == AfterMovie.GO_ON).putBoolean("dim", options.dimScreen).apply()
            change(setup?.games, options)
        }

        override fun start() {
            val model = setup ?: return
            val checked = model.games.orEmpty().filter { it.checked }.mapTo(HashSet()) { it.key }
            askThenStart(games.filter { it.shortcutPath in checked }, model.options)
        }

        override fun allowOverlay() {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
        }

        override fun openRun(id: String) = openPastRun(id)
    }

    private fun start(games: List<HostGame>, options: RunOptions) {
        if (games.isEmpty()) return
        setup = null
        result = null
        progress = Progress("", Texts.preparing, emptyList(), false)
        scope.launch {
            withContext(Dispatchers.IO) { RunController.create(host, games, options) }
            continueRun()
        }
    }

    companion object {
        private const val TAG = "TestLab"
        private const val REQUEST_STORAGE = 1
        private const val REQUEST_NOTIFICATIONS = 2

        private const val PREFS = "testlab_options"
        /** Time to stop the run between two games. */
        private const val COUNTDOWN = 8
        private const val HOT = 43.0
        private const val COOL = 39.0
        private const val MAX_COOLING_S = 15 * 60
    }
}

/** Dark or locked: a game on screen cannot be seen. */
fun screenOff(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java)?.isInteractive == false ||
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

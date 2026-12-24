package com.vnlator.suite

import android.Manifest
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
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.winlator.cmod.MainActivity
import com.winlator.cmod.R
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.VnEngine
import com.winlator.cmod.ui.library.GameStatsLoader
import com.winlator.cmod.ui.theme.WinZTheme
import com.winlator.cmod.xenvironment.ImageFs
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
 * The screens of the compatibility test mode, and what happens between two games of a run: the app restarts after
 * every game, [MainActivity] comes here, and this gives the last game its settings back and starts the next one.
 */
class TestLabActivity : AppCompatActivity() {
    private class Progress(val headline: String, val message: String, val finished: List<Pair<String, Outcome>>, val stoppable: Boolean)
    private class Result(val report: TestReport, val pictures: Map<String, List<Bitmap>>, val state: RunState?, val zip: File?,
                         val busy: Boolean)

    private var setup by mutableStateOf<SetupModel?>(null)
    private var progress by mutableStateOf<Progress?>(null)
    private var result by mutableStateOf<Result?>(null)
    private var shortcuts = emptyList<Shortcut>()
    private var runner: Job? = null
    private var waiting: Pair<List<Shortcut>, RunOptions>? = null
    private val store by lazy { RunController.store(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        com.winlator.cmod.ui.UiStrings.install(this)
        setContent {
            WinZTheme {
                val current = result
                val running = progress
                val model = setup
                when {
                    running != null -> ProgressScreen(running.headline, running.message, running.finished,
                        if (running.stoppable) ::stopRun else null)
                    current != null -> ResultScreen(current.report, current.pictures, current.state?.stopReason.orEmpty(),
                        current.state?.let { it.stopped && !it.finished } == true, current.busy, resultActions)
                    model != null -> SetupScreen(model, setupActions) { game ->
                        shortcuts.firstOrNull { it.file.path == game.key }?.let { Badge(it) }
                    }
                }
            }
        }
        val state = store.load()
        if (state != null && RunController.needsScreen(state)) continueRun() else showSetup()
    }

    @Composable
    private fun Badge(shortcut: Shortcut) {
        // Reading the shortcut's game folder is file work.
        val info by produceState<Pair<GameRef, File?>?>(null, shortcut.file.path) {
            value = withContext(Dispatchers.IO) { CompatDb.ref(shortcut) to CompatDb.gameDir(shortcut) }
        }
        info?.let { CompatLine(it.first, it.second) }
    }

    override fun onResume() {
        super.onResume()
        setup?.let { setup = SetupModel(it.games, it.options, warnings(), overlayAllowed(), it.pastRuns) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            progress != null -> stopRun()
            result != null -> showSetup()
            else -> close()
        }
    }

    private fun close() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    // ---- between games ----

    private fun continueRun() {
        setup = null
        result = null
        progress = Progress("", getString(R.string.testlab_preparing), emptyList(), false)
        runner?.cancel()
        runner = lifecycleScope.launch {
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
        TestRun.recover(state, System.currentTimeMillis()) { RunController.crashed(this, it) }
        RunController.cleanup(this, state)
        if (state.active) TestRun.noteResume(state)
        if (!state.active) RunController.cleanup(this, state)
        store.save(state)
        return state
    }

    private suspend fun startGame(state: RunState, index: Int) {
        val game = state.games[index]
        val headline = getString(R.string.testlab_next_game, index + 1, state.games.size, game.name)
        val done = state.games.filter { it.state == GameState.DONE }.map { it.name to it.outcome }
        fun show(message: String) {
            store.beat()
            progress = Progress(headline, message, done, true)
        }
        RunController.applyPreferences(this, state)
        store.save(state)
        TestWatchService.start(this)
        cool(::show)
        // Somebody pressed the power button: a game started now would run behind the lock screen.
        while (screenOff(this) && !store.stopRequested()) {
            show(getString(R.string.testlab_screen_off))
            delay(5000)
        }
        for (seconds in COUNTDOWN downTo 1) {
            show(getString(R.string.testlab_starting_in, seconds))
            delay(1000)
            if (store.stopRequested()) return stopRun()
        }
        show(getString(R.string.testlab_preparing))
        val shortcut = withContext(Dispatchers.IO) {
            val shortcut = try {
                store.beat()
                RunController.prepare(this@TestLabActivity, state, game)
            } catch (e: RuntimeException) {
                Log.e(TAG, "cannot prepare ${game.name}", e)
                null
            }
            val exe = shortcut?.let { GameStatsLoader.resolveExeFile(it) }
            if (shortcut == null || exe == null || !exe.isFile) {
                val reason = if (shortcut == null) "the shortcut or its container is gone" else "the program file is missing"
                val report = RunController.emptyReport(this@TestLabActivity, game, Outcome.NO_START, reason)
                TestRun.skip(state, index, AttemptResult(Outcome.NO_START, reason, "", report.toJson()), System.currentTimeMillis())
                RunController.cleanup(this@TestLabActivity, state)
                store.save(state)
                null
            } else {
                TestRun.startAttempt(state, index, System.currentTimeMillis())
                store.save(state)
                shortcut
            }
        }
        if (shortcut == null) return continueRun()
        RunController.launch(this, state, shortcut)
        finish()
    }

    /** Waits while the battery is too warm. */
    private suspend fun cool(show: (String) -> Unit) {
        var temperature = battery()?.first ?: return
        if (temperature <= HOT) return
        var waited = 0
        while (temperature > COOL && waited < MAX_COOLING_S && !store.stopRequested()) {
            show(getString(R.string.testlab_cooling, String.format(Locale.getDefault(), "%.1f", temperature)))
            delay(10_000)
            waited += 10
            temperature = battery()?.first ?: return
        }
    }

    /** Temperature in °C and charge in percent with "is charging". */
    private fun battery(): Triple<Double, Int, Boolean>? {
        val intent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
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
        TestWatchService.stop(this)
        progress = Progress("", getString(R.string.testlab_packing), emptyList(), false)
        val built = withContext(Dispatchers.IO) {
            val report = RunController.report(this@TestLabActivity, state)
            var zip: File? = null
            var error: String? = null
            try {
                zip = RunController.pack(this@TestLabActivity, state, report)
            } catch (e: java.io.IOException) {
                Log.e(TAG, "pack", e)
                error = e.message
            }
            if (!state.shown) {
                CompatDb.of(this@TestLabActivity).recordRun(report)
                state.shown = true
                store.save(state)
                store.prune(state.id)
            }
            Result(report, pictures(state), state, zip, false) to error
        }
        built.second?.let { Toast.makeText(this, getString(R.string.testlab_export_failed, it), Toast.LENGTH_LONG).show() }
        progress = null
        result = built.first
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
        lifecycleScope.launch {
            val opened = withContext(Dispatchers.IO) {
                val dir = store.runDir(id)
                val json = File(dir, "report.json")
                val report = if (json.isFile) TestReport.fromJson(json.readText()) else null
                report?.let {
                    Result(it, emptyMap(), null, dir.listFiles().orEmpty().firstOrNull { f -> f.name.endsWith(".zip") }, false)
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
            val saved = ReportShare.saveToDownloads(this@TestLabActivity, zip)
            if (saved != null) Toast.makeText(this@TestLabActivity, getString(R.string.testlab_saved_download, saved.name), Toast.LENGTH_LONG).show()
            ReportShare.share(this@TestLabActivity, zip)
        }

        override fun upload() {
            result?.let { ReportUpload.show(this@TestLabActivity, it.report) }
        }

        override fun retryFailed() {
            val shown = result ?: return
            val failed = shown.report.games.filter { testStatus(it) == TestStatus.BROKEN || testStatus(it) == TestStatus.MINOR }
                .mapTo(HashSet()) { it.title }
            lifecycleScope.launch {
                val again = withContext(Dispatchers.IO) { RunController.shortcuts(this@TestLabActivity).filter { it.name in failed } }
                if (again.isNotEmpty()) askThenStart(again, shown.state?.options ?: options())
            }
        }

        override fun resume() {
            val state = store.load() ?: return
            TestRun.resume(state)
            state.shown = false
            store.clearStop()
            RunController.applyPreferences(this@TestLabActivity, state)
            store.save(state)
            continueRun()
        }

        override fun done() = close()
    }

    // ---- setup ----

    private fun showSetup() {
        progress = null
        result = null
        setup = SetupModel(setup?.games, options(), warnings(), overlayAllowed(), emptyList())
        lifecycleScope.launch {
            val (games, past) = withContext(Dispatchers.IO) {
                shortcuts = RunController.shortcuts(this@TestLabActivity)
                val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
                val parse = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT)
                shortcuts.map { shortcut ->
                    val engine = GameStatsLoader.resolveExeFile(shortcut)?.let(RunController::engine).orEmpty()
                    GameChoice(shortcut.file.path, shortcut.name, engine, shortcut.coverArt ?: shortcut.icon, true)
                } to store.runs().filter { File(it, "report.json").isFile }.map {
                    PastRun(it.name, try { format.format(parse.parse(it.name)!!) } catch (e: java.text.ParseException) { it.name })
                }
            }
            val model = setup ?: return@launch
            setup = SetupModel(games, model.options, model.warnings, model.overlayAllowed, past)
        }
    }

    private fun options(): RunOptions {
        val p = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return RunOptions(p.getInt("minutes", 10), p.getInt("tries", TestRun.MAX_TRIES),
            if (p.getBoolean("goOn", false)) AfterMovie.GO_ON else AfterMovie.NEXT_GAME, p.getBoolean("dim", false))
    }

    private fun storageAllowed() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /**
     * Android must not have anything to ask once the run goes. Without access to the files nothing starts; a refused
     * notification permission only hides the Stop button there.
     */
    private fun askThenStart(games: List<Shortcut>, options: RunOptions) {
        if (!storageAllowed()) {
            Toast.makeText(this, R.string.testlab_warn_files, Toast.LENGTH_LONG).show()
            if (Build.VERSION.SDK_INT >= 30) {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            } else ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_STORAGE)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this,
                Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            waiting = games to options
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
            return
        }
        start(games, options)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_NOTIFICATIONS) return
        val (games, options) = waiting ?: return
        waiting = null
        start(games, options)
    }

    private fun overlayAllowed() = Settings.canDrawOverlays(this)

    private fun warnings(): List<String> {
        val out = ArrayList<String>()
        battery()?.let { (temperature, level, charging) ->
            if (!charging && level < 25) out.add(getString(R.string.testlab_warn_battery, level))
            if (temperature > HOT) out.add(getString(R.string.testlab_warn_heat, String.format(Locale.getDefault(), "%.1f", temperature)))
        }
        if (StatFs(filesDir.path).availableBytes < 1L shl 30) out.add(getString(R.string.testlab_warn_storage))
        if (!ImageFs.find(this).isValid) out.add(getString(R.string.testlab_warn_system))
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) out.add(getString(R.string.testlab_warn_files))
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
            lifecycleScope.launch {
                val untested = withContext(Dispatchers.IO) {
                    val db = CompatDb.of(this@TestLabActivity)
                    shortcuts.filter { db.statusFor(CompatDb.ref(it)).status == TestStatus.NOT_TESTED }.mapTo(HashSet()) { it.file.path }
                }
                check { it.key in untested }
            }
        }

        override fun options(options: RunOptions) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("minutes", options.minutes).putInt("tries", options.tries)
                .putBoolean("goOn", options.afterMovie == AfterMovie.GO_ON).putBoolean("dim", options.dimScreen).apply()
            change(setup?.games, options)
        }

        override fun start() {
            val model = setup ?: return
            val checked = model.games.orEmpty().filter { it.checked }.mapTo(HashSet()) { it.key }
            askThenStart(shortcuts.filter { it.file.path in checked }, model.options)
        }

        override fun allowOverlay() {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        override fun openRun(id: String) = openPastRun(id)
    }

    private fun start(games: List<Shortcut>, options: RunOptions) {
        if (games.isEmpty()) return
        setup = null
        result = null
        progress = Progress("", getString(R.string.testlab_preparing), emptyList(), false)
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { RunController.create(this@TestLabActivity, games, options) }
            continueRun()
        }
    }

    companion object {
        private const val TAG = "TestLab"
        private const val REQUEST_STORAGE = 1
        private const val REQUEST_NOTIFICATIONS = 2

        /** Dark or locked: a game on screen cannot be seen. */
        fun screenOff(context: Context): Boolean =
            context.getSystemService(PowerManager::class.java)?.isInteractive == false ||
                context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        private const val PREFS = "testlab_options"
        /** Time to stop the run between two games. */
        private const val COUNTDOWN = 8
        private const val HOT = 43.0
        private const val COOL = 39.0
        private const val MAX_COOLING_S = 15 * 60

        @JvmStatic
        fun open(context: Context) = context.startActivity(Intent(context, TestLabActivity::class.java))

        /** From [MainActivity] after a restart during a run. */
        @JvmStatic
        fun resume(context: Context) = open(context)
    }
}

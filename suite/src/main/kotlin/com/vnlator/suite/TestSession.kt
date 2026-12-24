package com.vnlator.suite

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.winlator.cmod.R
import com.winlator.cmod.XServerDisplayActivity
import com.winlator.cmod.container.Shortcut
import com.winlator.cmod.core.AppUtils
import com.winlator.cmod.core.DDrawAdvisor
import com.winlator.cmod.core.DDrawWatch
import com.winlator.cmod.core.ExeFile
import com.winlator.cmod.core.GuestScheduler
import com.winlator.cmod.core.ProcessHelper
import com.winlator.cmod.core.Protection
import com.winlator.cmod.core.ScreenAdvisor
import com.winlator.cmod.core.StartHelp
import com.winlator.cmod.core.VnEngine
import com.winlator.cmod.ui.library.GameStatsLoader
import com.winlator.cmod.vndb.VndbLinks
import com.winlator.cmod.renderer.ViewTransformation
import com.winlator.cmod.xserver.Pointer
import com.winlator.cmod.xserver.XKeycode
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plays the game of one start of a test run inside [XServerDisplayActivity]: pictures and signals go to the [Player],
 * its acts become input, the result goes to the run's file and the game is closed. One instance per activity.
 */
class TestSession private constructor(
    private val activity: XServerDisplayActivity,
    private val store: RunStore,
    private val state: RunState,
    private val index: Int,
    private val shortcut: Shortcut
) {
    private val game = state.games[index]
    private val runId = state.id
    private val facts = LogFacts()
    private val problems = LinkedHashSet<String>()
    private val timeline = ArrayList<TimelineEvent>()
    private val shotDir = File(store.runDir(state.id), "shots/$index")
    private val ended = AtomicBoolean(false)
    private val heldKeys = LinkedHashSet<XKeycode>()
    private val heldButtons = LinkedHashSet<Pointer.Button>()

    @Volatile private var running = true
    @Volatile private var guestExit = false
    @Volatile private var pausedAt = 0L
    @Volatile private var ddrawHint: String? = null
    @Volatile private var ddrawAtMs = -1L
    @Volatile private var screenHint: Pair<String, ScreenAdvisor.Kind>? = null
    private var thread: Thread? = null
    private var pixelThread: HandlerThread? = null
    private var pixelHandler: Handler? = null

    private var status: TextView? = null
    private var bar: View? = null
    private var shots = 0

    private var beganAt = 0L
    private var activeMs = 0L
    private var windowAtMs = -1L
    private var stage = Stage.STARTING

    private val exe = GameStatsLoader.resolveExeFile(shortcut)
    private val engine = exe?.let { VnEngine.gameDirOf(it) }?.let { VnEngine.forFolder(it) }
    private var protection: Protection? = null
    private var movieScan: MovieScanResult? = null
    private var setupText = ""

    /** Registers for Wine's output and starts the player thread; after the activity's debug callbacks were reset. */
    fun start() {
        beganAt = SystemClock.elapsedRealtime()
        store.beat()
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ProcessHelper.addDebugCallback { line -> facts.onLine(line) }
        if (state.options.dimScreen) activity.window.attributes = activity.window.attributes.apply { screenBrightness = 0.05f }
        addOverlay()
        pixelThread = HandlerThread("VnTestPicture").apply { start(); pixelHandler = Handler(looper) }
        thread = Thread({ play() }, "VnTestPlayer").apply { isDaemon = true; start() }
    }

    // ---- hooks of the activity (UI thread unless said) ----

    /** A popup or notice that nobody can answer. */
    fun problem(text: String) {
        synchronized(problems) { if (problems.size < 30 && text.isNotBlank()) problems.add(text.take(300)) }
        event("problem: ${text.take(200)}")
    }

    fun ddrawFailure(reason: String) {
        ddrawHint = reason
        if (ddrawAtMs < 0) ddrawAtMs = activeMs
        problem(reason)
    }

    fun screenTooSmall(screen: String, kind: ScreenAdvisor.Kind) {
        screenHint = screen to kind
        problem("the game wants a larger screen than the current one ($screen, ${kind.name.lowercase()})")
    }

    /** The program in the container ended. */
    fun guestExited() { guestExit = true }

    /** The activity cannot start the game and will close through its normal exit. */
    fun startFailed(reason: String) {
        if (!ended.compareAndSet(false, true)) return
        running = false
        val report = RunController.emptyReport(activity, game, Outcome.NO_START, reason).copy(starts = game.attempts)
        store.update { TestRun.finishAttempt(it, index, AttemptResult(Outcome.NO_START, reason, "", report.toJson()), null,
            System.currentTimeMillis()) }
    }

    /** The activity gives up before the game has anything to close: the app restarts and the run goes on. */
    fun abort(reason: String) {
        startFailed(reason)
        dispose()
        AppUtils.restartApplication(activity.applicationContext)
    }

    /** The activity is closing. When the session did not ask for it, the user did: the run stops. */
    fun onExit() {
        if (ended.compareAndSet(false, true)) {
            running = false
            interrupted("the game was closed by hand")
        }
    }

    /** Back: pause and show the bar. */
    fun onBack() { if (pausedAt == 0L) pause() else resumePlay() }

    /** True when the touch belongs to the test and the game must not get it. */
    fun handleTouch(event: MotionEvent): Boolean {
        val view = bar ?: return false
        val location = IntArray(2).also { view.getLocationOnScreen(it) }
        if (Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
                .contains(event.rawX.toInt(), event.rawY.toInt())) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) { if (pausedAt == 0L) pause() else resumePlay() }
        return true
    }

    fun dispose() {
        running = false
        PopupGuard.sink = null
        thread?.interrupt()
        pixelThread?.quitSafely()
    }

    private fun pause() {
        pausedAt = SystemClock.elapsedRealtime()
        updateStatus(activity.getString(R.string.testlab_paused))
    }

    private fun resumePlay() { pausedAt = 0 }

    private fun interrupted(reason: String) {
        store.update { s -> TestRun.interrupt(s, index, reason) }
        ProcessHelper.emitDebugLine("[testlab] stopped: $reason")
    }

    // ---- overlay ----

    private fun addOverlay() {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val text = TextView(activity).apply { setTextColor(Color.WHITE); textSize = 12f; setPadding(px(10), px(4), px(10), px(4)) }
        val stop = TextView(activity).apply {
            setText(R.string.testlab_stop)
            setTextColor(Color.parseColor("#FF8A80"))
            textSize = 12f
            setPadding(px(10), px(4), px(10), px(4))
            setOnClickListener {
                if (ended.compareAndSet(false, true)) {
                    running = false
                    interrupted("stopped by the user")
                    activity.testEnd()
                }
            }
        }
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { setColor(0xB0000000.toInt()); cornerRadius = px(8).toFloat() }
            addView(text)
            addView(stop)
        }
        activity.addContentView(layout, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        status = text
        bar = layout
    }

    private fun updateStatus(extra: String? = null) {
        val seconds = activeMs / 1000
        val line = extra ?: activity.getString(R.string.testlab_status, state.done + 1, state.games.size,
            seconds / 60, seconds % 60, activity.getString(stageName(stage)))
        activity.runOnUiThread { status?.text = line }
    }

    // ---- the game ----

    private fun play() {
        var player: AutoPlayer? = null
        try {
            store.beat()
            prepareFacts()
            store.beat()
            player = createPlayer()
            loop(player)
        } catch (e: InterruptedException) {
            // The activity went away.
        } catch (e: Throwable) {
            Log.e(TAG, "the test player failed", e)
            problem("the test player failed: $e")
            finish(player, "the test player failed", false)
        } finally {
            releaseAll()
            try { player?.close() } catch (e: Exception) { Log.w(TAG, "close", e) }
        }
    }

    private fun prepareFacts() {
        protection = exe?.let { Protection.of(it) }
        protection?.let { problem("copy protection: ${activity.getString(it.text, it.label)}") }
        movieScan = exe?.let { VnEngine.gameDirOf(it) }?.let { MovieScan.forGame(it, store.root) }
        val parsed = exe?.let { ExeFile.read(it) }
        val setup = StartHelp.describe(activity, StartHelp.current(shortcut), parsed)
        val wrapper = DDrawAdvisor.currentWrapper(shortcut)
        setupText = listOfNotNull(setup, shortcut.getExtra("screenSize").takeIf { game.setup.isNotEmpty() && it.isNotEmpty() }?.let { "screen $it" },
            wrapper.takeIf { it != DDrawAdvisor.NONE }?.let { "DirectDraw: $it" }).joinToString(", ")
        event("start ${game.attempts}: $setupText")
    }

    private fun createPlayer(): AutoPlayer = AutoPlayer(
        OcrReader.create(activity.applicationContext),
        PlayerOptions(stopAfterStoryMovie = state.options.afterMovie == AfterMovie.NEXT_GAME, engine = engine?.id),
        { grab(BIG_WIDTH) })

    private fun loop(player: AutoPlayer) {
        val scan = movieScan
        val gameDir = exe?.let { VnEngine.gameDirOf(it) }
        val paths = scan?.movies.orEmpty().filter { it.archive == null && gameDir != null }
            .mapTo(HashSet()) { File(gameDir, it.path).absolutePath }
        val processes = ProcessFacts(paths)
        val limitMs = state.options.minutes * 60_000L
        var last = SystemClock.elapsedRealtime()
        var beat = 0L
        var pictureSeen = false
        var pictureAtMs = -1L
        var screenWasOff = false
        var seenAlive = 0L
        var aliveAt = 0L
        var changedAt = 0L
        var hash = 0L
        var movieShots = 0
        var movieName: String? = null
        var nextMovieShot = 0L
        var lastStage = Stage.STARTING
        var moviesBefore = 0

        while (running) {
            val now = SystemClock.elapsedRealtime()
            if (now - beat > 10_000) { beat = now; store.beat() }
            if (store.stopRequested()) {
                if (ended.compareAndSet(false, true)) {
                    interrupted("stopped from the notification")
                    activity.runOnUiThread { activity.testEnd() }
                }
                return
            }
            if (pausedAt != 0L && now - pausedAt > PAUSE_MS) resumePlay()
            // Covered (a call), in the background, locked or paused: the clocks stand still.
            val off = TestLabActivity.screenOff(activity)
            if (off && !screenWasOff) problem("the screen went off during the test; it waited until it was on again")
            screenWasOff = off
            if (off || pausedAt != 0L || !activity.isTestWatchable) {
                last = now
                changedAt = now
                aliveAt = now
                releaseAll()
                Thread.sleep(500)
                continue
            }
            activeMs += now - last
            last = now

            val window = activity.isTestGameWindowSeen
            if (window && windowAtMs < 0) { windowAtMs = activeMs; changedAt = now; event("first window") }
            val pids = GuestScheduler.guestProcesses().keys
            if (pids.isNotEmpty()) { seenAlive = now; aliveAt = now }
            val sample = processes.sample(pids, now, facts.movieName(60_000))
            val frame = if (window) grab(SMALL_WIDTH) else null
            if (frame != null) {
                if (DDrawWatch.blankPicture(frame.pixels, frame.width, frame.height) == null) { pictureSeen = true; pictureAtMs = activeMs }
                val h = coarseHash(frame)
                if (h != hash) { hash = h; changedAt = now }
            }
            val gone = guestExit || seenAlive > 0 && now - aliveAt > GONE_MS
            val signals = Signals(now, window, !gone, sample.movie, sample.cpu, facts.openDialog(), scan?.movies?.size ?: 0)
            val step = player.step(frame, signals)
            stage = step.stage
            step.note?.let { event(it) }
            if (stage != lastStage) {
                lastStage = stage
                screenshot(stage.name.lowercase())
            }
            // Three pictures of each movie: at its start, two and five seconds later.
            val movie = sample.movie
            if (movie != null && movie.name != movieName) { movieName = movie.name; movieShots = 0; nextMovieShot = now }
            if (movie != null && movieShots < 3 && now >= nextMovieShot) {
                screenshot("movie${moviesBefore}_${movieShots}")
                movieShots++
                nextMovieShot = now + if (movieShots == 1) 2000 else 3000
            }
            if (movie == null && movieName != null) { movieName = null; moviesBefore++ }
            updateStatus()
            act(step.acts)

            val seconds = activeMs / 1000.0
            val end = EndRules.decide(EndRules.Now(activeMs, windowAtMs, gone, step.stage == Stage.FINISHED, now - changedAt,
                sample.cpu, limitMs, pictureSeen, pictureAtMs, ddrawAtMs))
            if (end != null) {
                screenshot("end")
                val why = if (!end.stuck) end.why else end.why + " (screen: " + stage.name.lowercase() +
                    (facts.openDialog()?.let { ", a message is open: ${it.take(120)}" } ?: "") + ")"
                event("end after ${seconds.toInt()} s: $why")
                finish(player, why, pictureSeen, windowAtMs >= 0, gone, end.hung, end.stuck)
                return
            }
            Thread.sleep(step.waitMs.coerceIn(20, 2000))
        }
    }

    private fun finish(player: AutoPlayer?, why: String, pictureSeen: Boolean, window: Boolean = windowAtMs >= 0,
                       exited: Boolean = false, hung: Boolean = false, stuck: Boolean = false) {
        if (!ended.compareAndSet(false, true)) return
        player?.finish(SystemClock.elapsedRealtime())
        val movies = player?.movies.orEmpty().toList()
        val seconds = activeMs / 1000.0
        val (outcome, ruled) = OutcomeRules.decide(Facts(window, pictureSeen, exited, hung, stage,
            movies.any { it.stage == Stage.STORY }, seconds))
        val reason = if (stuck && window && pictureSeen) why else ruled
        val dialogs = facts.messageBoxes
        dialogs.forEach { problem("message box: $it") }
        movies.filter { it.verdict != MovieVerdict.PLAYED && it.verdict != MovieVerdict.UNCLEAR }.forEach { problem("movie ${it.name}: ${it.verdict}") }
        val report = GameReport(
            title = game.name,
            vndb = VndbLinks.linkedId(shortcut).orEmpty(),
            engine = engine?.name.orEmpty(),
            exe = exe?.name.orEmpty(),
            container = shortcut.container.name,
            outcome = outcome,
            reason = reason,
            setup = setupText,
            starts = game.attempts,
            seconds = seconds.toInt(),
            stage = stage,
            choices = player?.choices ?: 0,
            textScreens = player?.textScreens ?: 0,
            moviesInFiles = movieScan?.state ?: MoviesInFiles.UNKNOWN,
            movies = movies,
            fpsAvg = facts.fpsAvg,
            fpsMin = facts.fpsMin,
            problems = synchronized(problems) { problems.toList() },
            timeline = synchronized(timeline) { timeline.toList() })
        val result = AttemptResult(outcome, reason, setupText, report.toJson())
        var again = false
        store.update { s ->
            val change = if (TestRun.mayRetry(s, index, outcome)) nextSetup(outcome) else null
            again = TestRun.finishAttempt(s, index, result, change, System.currentTimeMillis())
        }
        ProcessHelper.emitDebugLine("[testlab] result $outcome ($why) again=$again")
        activity.runOnUiThread { activity.testEnd() }
    }

    /**
     * What to try on the next start, already stored in the shortcut (the run gives it back its own settings
     * afterwards): the larger screen the game asked for, another DirectDraw wrapper, then the next StartHelp step.
     */
    private fun nextSetup(outcome: Outcome): SetupChange? {
        // A copy protection does not go away with another setting.
        if (protection != null) return null
        screenHint?.let { (screen, kind) ->
            if (screen != shortcut.getExtra("screenSize")) {
                ScreenAdvisor.apply(shortcut, screen, kind)
                return SetupChange(mapOf("screenSize" to screen), "screen $screen")
            }
        }
        if (ddrawHint != null) {
            val tried = shortcut.getExtra("ddrawAsked").split(' ').toSet() + DDrawAdvisor.currentWrapper(shortcut)
            val wrapper = DDrawAdvisor.WRAPPERS.firstOrNull { it !in tried }
            if (wrapper != null) {
                val config = shortcut.getExtra("dxwrapperConfig", shortcut.container.dxWrapperConfig)
                shortcut.putExtra("dxwrapperConfig", DDrawAdvisor.withWrapper(config, wrapper))
                shortcut.putExtra("ddrawAsked", tried.filter { it.isNotEmpty() }.joinToString(" "))
                shortcut.saveData()
                return SetupChange(mapOf("dxwrapperConfig" to "ddrawrapper=$wrapper"), "DirectDraw: $wrapper")
            }
        }
        if (outcome >= Outcome.STARTS) return null
        val parsed = exe?.let { ExeFile.read(it) }
        if (parsed?.kind == ExeFile.Kind.WIN16 || parsed?.kind == ExeFile.Kind.DOS) return null
        val next = StartHelp.suggest(shortcut, parsed) ?: return null
        StartHelp.apply(shortcut, next, parsed)
        return SetupChange(mapOf("startTried" to shortcut.getExtra("startTried")), StartHelp.describe(activity, next, parsed))
    }

    private fun event(text: String) {
        val at = (SystemClock.elapsedRealtime() - beganAt) / 1000.0
        synchronized(timeline) { if (timeline.size < 500) timeline.add(TimelineEvent(at, text.take(200))) }
        ProcessHelper.emitDebugLine("[testlab] t=${at.toInt()} $text")
    }

    // ---- pictures ----

    /** Where the game is inside the renderer view, and the part of the screen it shows (x, y, w, h). */
    private fun areas(): Pair<Rect, IntArray>? {
        val view = activity.xServerView ?: return null
        if (view.width <= 0 || view.height <= 0 || !view.holder.surface.isValid) return null
        val screen = activity.xServer.screenInfo
        val shown = view.fitRect ?: intArrayOf(0, 0, screen.width.toInt(), screen.height.toInt())
        if (view.isFullscreen) return Rect(0, 0, view.width, view.height) to shown
        val t = ViewTransformation()
        t.update(view.width, view.height, shown[2], shown[3], view.isIntegerScaling)
        val area = Rect(t.viewOffsetX, t.viewOffsetY, t.viewOffsetX + t.viewWidth, t.viewOffsetY + t.viewHeight)
        if (!area.intersect(0, 0, view.width, view.height)) return null
        return area to shown
    }

    private fun bitmap(width: Int): Bitmap? {
        val view = activity.xServerView ?: return null
        val (area, _) = areas() ?: return null
        val handler = pixelHandler ?: return null
        val w = minOf(width, area.width())
        val bitmap = Bitmap.createBitmap(w, maxOf(1, w * area.height() / area.width()), Bitmap.Config.ARGB_8888)
        val ready = CountDownLatch(1)
        var ok = false
        try {
            PixelCopy.request(view, area, bitmap, { result -> ok = result == PixelCopy.SUCCESS; ready.countDown() }, handler)
        } catch (e: IllegalArgumentException) {
            return null // the surface went away
        }
        return if (ready.await(2, TimeUnit.SECONDS) && ok) bitmap else null
    }

    private fun grab(width: Int): Frame? {
        val bitmap = bitmap(width) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val frame = Frame(bitmap.width, bitmap.height, pixels)
        bitmap.recycle()
        return frame
    }

    private fun screenshot(label: String) {
        if (shots >= MAX_SHOTS && label != "end") return
        val bitmap = bitmap(SHOT_WIDTH) ?: return
        shotDir.mkdirs()
        val name = String.format(java.util.Locale.ROOT, "%d-%02d_%s.jpg", game.attempts, shots++, label)
        try {
            File(shotDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        } catch (e: java.io.IOException) {
            Log.w(TAG, "screenshot", e)
        }
        bitmap.recycle()
    }

    // ---- input ----

    private fun point(x: Float, y: Float): Pair<Int, Int>? {
        val (_, shown) = areas() ?: return null
        return shown[0] + (x * shown[2]).toInt().coerceIn(0, shown[2] - 1) to shown[1] + (y * shown[3]).toInt().coerceIn(0, shown[3] - 1)
    }

    /** The player's last click or key (SystemClock.elapsedRealtime), -1 if none; DDrawWatch asks for it. */
    @Volatile var lastInputAt = -1L
        private set

    private fun move(x: Float, y: Float) {
        val (px, py) = point(x, y) ?: return
        activity.xServer.injectPointerMove(px, py)
    }

    private fun click(x: Float, y: Float, button: Pointer.Button, holdMs: Long) {
        move(x, y)
        // Engines that poll once a frame must see the pointer there before the button, and the button for a while.
        Thread.sleep(60)
        lastInputAt = android.os.SystemClock.elapsedRealtime()
        heldButtons.add(button)
        activity.xServer.injectPointerButtonPress(button)
        Thread.sleep(holdMs)
        activity.xServer.injectPointerButtonRelease(button)
        heldButtons.remove(button)
    }

    private fun press(key: Key) {
        val code = code(key)
        lastInputAt = android.os.SystemClock.elapsedRealtime()
        heldKeys.add(code)
        activity.xServer.injectKeyPress(code)
    }

    private fun release(key: Key) {
        val code = code(key)
        heldKeys.remove(code)
        activity.xServer.injectKeyRelease(code)
    }

    private fun act(acts: List<Act>) {
        for (act in acts) {
            if (!running || pausedAt != 0L) return
            when (act) {
                is Act.Move -> move(act.x, act.y)
                is Act.Click -> click(act.x, act.y, Pointer.Button.BUTTON_LEFT, act.holdMs)
                is Act.RightClick -> click(act.x, act.y, Pointer.Button.BUTTON_RIGHT, 120)
                is Act.Tap -> { press(act.key); Thread.sleep(act.holdMs); release(act.key) }
                is Act.Press -> press(act.key)
                is Act.Release -> release(act.key)
                is Act.Wait -> Thread.sleep(act.ms)
            }
        }
    }

    @Synchronized
    private fun releaseAll() {
        val server = activity.xServer ?: return
        for (code in heldKeys.toList()) server.injectKeyRelease(code)
        heldKeys.clear()
        for (button in heldButtons.toList()) server.injectPointerButtonRelease(button)
        heldButtons.clear()
    }

    companion object {
        private const val TAG = "TestLab"
        private const val SMALL_WIDTH = 320
        private const val BIG_WIDTH = 1280
        private const val SHOT_WIDTH = 960
        private const val MAX_SHOTS = 40
        /** A touch pauses the player; a stray one must not stall the run for good. */
        private const val PAUSE_MS = 3 * 60_000L
        private const val GONE_MS = 8_000L

        /** The session of this activity, when it was started by the run that is going on. */
        @JvmStatic
        fun attach(activity: XServerDisplayActivity, intent: Intent): TestSession? {
            val runId = intent.getStringExtra(RunController.EXTRA_RUN) ?: return null
            val store = RunController.store(activity)
            val state = store.load() ?: return null
            if (state.id != runId || !state.active) return null
            val index = state.games.indexOfFirst {
                it.state == GameState.RUNNING && it.shortcutPath == intent.getStringExtra("shortcut_path")
            }
            if (index < 0) return null
            val shortcut = RunController.shortcut(activity, state.games[index]) ?: return null
            val session = TestSession(activity, store, state, index, shortcut)
            PopupGuard.sink = { title, message -> session.problem("popup: $title: $message") }
            return session
        }

        /** The picture reduced to 32 x 18 cells of rough grey: noise and a blinking cursor do not change it. */
        fun coarseHash(frame: Frame): Long {
            var hash = 1125899906842597L
            for (j in 0 until 18) for (i in 0 until 32) {
                val x = (i * frame.width + frame.width / 2) / 32
                val y = (j * frame.height + frame.height / 2) / 18
                val p = frame.pixels[y * frame.width + x]
                hash = 31 * hash + ((Color.red(p) + Color.green(p) + Color.blue(p)) / 3 shr 5)
            }
            return hash
        }

        private fun code(key: Key) = when (key) {
            Key.ENTER -> XKeycode.KEY_ENTER
            Key.SPACE -> XKeycode.KEY_SPACE
            Key.ESCAPE -> XKeycode.KEY_ESC
            Key.CTRL -> XKeycode.KEY_CTRL_L
            Key.UP -> XKeycode.KEY_UP
            Key.DOWN -> XKeycode.KEY_DOWN
            Key.LEFT -> XKeycode.KEY_LEFT
            Key.RIGHT -> XKeycode.KEY_RIGHT
            Key.TAB -> XKeycode.KEY_TAB
            Key.Y -> XKeycode.KEY_Y
            Key.F4 -> XKeycode.KEY_F4
        }

        fun stageName(stage: Stage) = when (stage) {
            Stage.STARTING -> R.string.testlab_stage_starting
            Stage.INTRO -> R.string.testlab_stage_intro
            Stage.TITLE -> R.string.testlab_stage_title
            Stage.STORY -> R.string.testlab_stage_story
            Stage.FINISHED -> R.string.testlab_stage_finished
        }
    }
}

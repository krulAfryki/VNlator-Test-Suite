package com.vnlator.suite

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import com.winlator.cmod.suite.HostButton
import com.winlator.cmod.suite.HostKey
import com.winlator.cmod.suite.RunningGame
import com.winlator.cmod.suite.SetupHints
import com.winlator.cmod.suite.SuiteHost
import com.winlator.cmod.suite.SuiteSession
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Plays the game of one start of a test run: pictures and signals go to the [Player], its acts become input, the result
 * goes to the run's file and the game is closed. One instance per running game.
 */
class TestSession private constructor(
    private val host: SuiteHost,
    private val running: RunningGame,
    private val store: RunStore,
    private val state: RunState,
    private val index: Int
) : SuiteSession, HudActions {
    private val activity = running.activity
    private val hostGame = running.game
    private val game = state.games[index]
    private val facts = LogFacts()
    private val movieLog = MovieLog(SystemClock::elapsedRealtime)
    private val frameRates = FrameRates()
    @Volatile private var pids = emptyList<Int>()
    private val hangWatch = HangWatch()
    private val crashFacts = CrashFacts()
    private val problems = LinkedHashSet<String>()
    private val timeline = ArrayList<TimelineEvent>()
    /** What worked in this game, kept between runs. */
    private val learnedFile = File(host.dataDir, "learned/${game.containerId}-${Integer.toHexString(game.shortcutPath.hashCode())}")
    private val shotDir = File(store.runDir(state.id), "shots/$index")
    private val ended = AtomicBoolean(false)
    private val heldKeys = LinkedHashSet<HostKey>()
    private val heldButtons = LinkedHashSet<HostButton>()

    @Volatile private var alive = true
    @Volatile private var guestExit = false
    /** When the test paused the game or handed it to the user (elapsedRealtime), 0 while the player plays. */
    @Volatile private var pausedAt = 0L
    /** A pause by the back key ends by itself; one the user chose does not. */
    @Volatile private var keyPause = false
    @Volatile private var manual = false
    /** The user played: the player has to look at the screen anew. */
    @Volatile private var renew = false
    @Volatile private var skip = false
    @Volatile private var ddrawHint: String? = null
    @Volatile private var ddrawAtMs = -1L
    @Volatile private var screenHint: Pair<String, String>? = null
    @Volatile private var lastLog = ""
    private var thread: Thread? = null

    private var hud: SessionHud? = null
    private var shots = 0

    private var beganAt = 0L
    @Volatile private var activeMs = 0L
    private var windowAtMs = -1L
    private var lastInputActiveMs = -1L
    private var lastInputKey = false
    private var stage = Stage.STARTING
    private var target: Pair<Float, Float>? = null
    private var doing = ""
    private var seen: List<SeenBox> = emptyList()

    private var bestStage = Stage.STARTING

    private var protection: String? = null
    private var movieState = MoviesInFiles.UNKNOWN
    private var movieFiles = emptySet<String>()
    private var movieCount = 0
    private var setupText = ""

    /** Registers for the game's log and starts the player thread. */
    override fun start() {
        beganAt = SystemClock.elapsedRealtime()
        store.beat()
        host.swallowPopups { title, message -> problem("popup: $title: $message") }
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        running.onLog { line ->
            // Not the test's own lines.
            if (!line.startsWith("[testlab]")) {
                facts.onLine(line)
                movieLog.onLine(line)
                crashFacts.onLine(line)
                if (!line.startsWith("[vnperf]")) lastLog = line.take(200)
            }
        }
        if (state.options.dimScreen) activity.window.attributes = activity.window.attributes.apply { screenBrightness = 0.05f }
        hud = SessionHud(activity, running, this).also {
            activity.addContentView(it.view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        thread = Thread({ play() }, "VnTestPlayer").apply { isDaemon = true; start() }
    }

    // ---- hooks of the app (UI thread) ----

    override fun problem(text: String) {
        synchronized(problems) { if (problems.size < 30 && text.isNotBlank()) problems.add(text.take(300)) }
        event("problem: ${text.take(200)}")
    }

    override fun ddrawFailure(reason: String) {
        ddrawHint = reason
        if (ddrawAtMs < 0) ddrawAtMs = activeMs
        problem(reason)
    }

    override fun screenTooSmall(screen: String, kind: String) {
        screenHint = screen to kind
        problem("the game wants a larger screen than the current one ($screen, ${kind.lowercase()})")
    }

    override fun guestExited() { guestExit = true }

    override fun startFailed(reason: String) {
        if (!ended.compareAndSet(false, true)) return
        alive = false
        val report = RunController.emptyReport(host, game, Outcome.NO_START, reason).copy(starts = game.attempts)
        store.update { TestRun.finishAttempt(it, index, AttemptResult(Outcome.NO_START, reason, "", report.toJson()), null,
            System.currentTimeMillis()) }
    }

    /** When the session did not ask for the game to close, the user did: the run stops. */
    override fun onExit() {
        if (ended.compareAndSet(false, true)) {
            alive = false
            interrupted("the game was closed by hand")
        }
    }

    /** Back: pause, or go on. */
    override fun onBack() {
        if (pausedAt == 0L) { pausedAt = SystemClock.elapsedRealtime(); keyPause = true } else resumePlay()
    }

    /**
     * The HUD decides: false is for its own buttons, everything else is the user's hand on the mouse or is swallowed,
     * so that a stray touch neither reaches the game nor stops the test.
     */
    override fun handleTouch(event: MotionEvent): Boolean = hud?.handleTouch(event) ?: false

    override fun dispose() {
        alive = false
        host.swallowPopups(null)
        thread?.interrupt()
        hud?.dispose()
        hud = null
    }

    // ---- the HUD's buttons (UI thread) ----

    override fun stop() {
        if (ended.compareAndSet(false, true)) {
            alive = false
            interrupted("stopped by the user")
            running.end()
        }
    }

    override fun skipGame() { skip = true }

    override fun pause(on: Boolean) {
        if (!on) return resumePlay()
        manual = false
        keyPause = false
        pausedAt = SystemClock.elapsedRealtime()
    }

    override fun manual(on: Boolean) {
        if (!on) return resumePlay()
        manual = true
        renew = true
        keyPause = false
        pausedAt = SystemClock.elapsedRealtime()
    }

    private fun resumePlay() {
        manual = false
        pausedAt = 0
    }

    private fun interrupted(reason: String) {
        store.update { s -> TestRun.interrupt(s, index, reason) }
        running.log("[testlab] stopped: $reason")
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
        protection = hostGame.protection
        protection?.let { problem("copy protection: $it") }
        val movies = hostGame.movies()
        movieState = MoviesInFiles.of(movies.state)
        movieFiles = movies.files
        movieCount = movies.count
        setupText = hostGame.describeSetup()
        event("start ${game.attempts}: $setupText")
    }

    private fun createPlayer(): AutoPlayer = AutoPlayer(
        OcrReader.create(host.suiteDir),
        PlayerOptions(stopAfterStoryMovie = state.options.afterMovie == AfterMovie.NEXT_GAME,
            engine = hostGame.engineId.ifEmpty { null },
            learned = learnedFile.takeIf { it.isFile }?.readText()),
        { grab(BIG_WIDTH) })

    private fun loop(player: AutoPlayer) {
        val processes = ProcessFacts()
        val files = OpenMovies(movieFiles)
        // The game's open files, on a thread of their own.
        Thread({
            val reads = MovieReads(movieFiles, files)
            reads.start()
            while (alive) {
                try {
                    files.poll(pids, SystemClock.elapsedRealtime())
                    Thread.sleep(500)
                } catch (e: InterruptedException) {
                    break
                } catch (e: Exception) {
                    Log.w(TAG, "open files", e)
                    break
                }
            }
            reads.stop()
        }, "VnTestFiles").apply { isDaemon = true; start() }
        val limitMs = state.options.minutes * 60_000L
        var last = SystemClock.elapsedRealtime()
        var beat = 0L
        var pictureSeen = false
        var pictureAtMs = -1L
        var screenWasOff = false
        var seenAlive = 0L
        var aliveAt = 0L
        var changedAtMs = 0L
        val still = StillPicture()
        var movieShots = 0
        var movieName: String? = null
        var nextMovieShot = 0L
        var lastStage = Stage.STARTING
        var moviesBefore = 0

        while (alive) {
            val now = SystemClock.elapsedRealtime()
            if (now - beat > 10_000) { beat = now; store.beat() }
            if (store.stopRequested()) {
                if (ended.compareAndSet(false, true)) {
                    interrupted("stopped from the notification")
                    activity.runOnUiThread { running.end() }
                }
                return
            }
            if (skip) return skipped(player, pictureSeen)
            if (pausedAt != 0L && keyPause && now - pausedAt > PAUSE_MS) resumePlay()
            // Covered (a call), in the background, locked, paused or in the user's hands: the clocks stand still.
            val off = screenOff(activity)
            if (off && !screenWasOff) problem("the screen went off during the test; it waited until it was on again")
            screenWasOff = off
            val held = pausedAt != 0L
            // A game the user closed themselves does not come back.
            if (held && manual && guestExit) resumePlay()
            else if (off || held || !running.watchable) {
                last = now
                aliveAt = now
                releaseAll()
                show(if (manual) HudState.Mode.MANUAL else if (held) HudState.Mode.PAUSED else HudState.Mode.AUTO, -1.0, 0, "")
                Thread.sleep(500)
                continue
            }
            if (renew) {
                renew = false
                player.reset()
                changedAtMs = activeMs
            }
            activeMs += now - last
            last = now

            val window = running.windowSeen
            val fps = if (window) running.fps() else -1f
            frameRates.sample(fps, activeMs)
            if (window && windowAtMs < 0) { windowAtMs = activeMs; changedAtMs = activeMs; event("first window") }
            pids = running.programs().map { it.pid }
            if (pids.isNotEmpty()) { seenAlive = now; aliveAt = now }
            val sample = processes.sample(pids, now, facts.movieName(60_000))
            val frame = if (window) grab(SMALL_WIDTH) else null
            var blank = false
            if (frame != null) {
                blank = Blank.of(frame.pixels, frame.width, frame.height) != null
                if (!blank) { pictureSeen = true; pictureAtMs = activeMs }
                if (still.changed(Thumb.of(frame), running.pointer())) changedAtMs = activeMs
            }
            val stillMs = activeMs - changedAtMs
            val gone = guestExit || seenAlive > 0 && now - aliveAt > GONE_MS
            // The log knows most, then the open file, then the decoder threads.
            val seenMovie = movieLog.signal() ?: files.signal ?: sample.movie
            movieLog.failures().forEach { problem("movie would not open: $it") }
            val signals = Signals(now, window, !gone, seenMovie, sample.cpu, facts.openDialog(), movieCount)
            val step = player.step(frame, signals)
            stage = step.stage
            bestStage = maxOf(bestStage, step.stage)
            step.note?.let { event(it) }
            doing = player.doing
            seen = player.lastBoxes
            if (stage != lastStage) {
                lastStage = stage
                screenshot(stage.name.lowercase())
            }
            // Three pictures of each movie: at its start, two and five seconds later.
            // One that only the picture shows gets its pictures too.
            val movie = seenMovie?.takeIf { it.source != "animation" }
                ?: player.pictureMovie?.let { MovieSignal("picture", it, "") }
            if (movie != null && movie.name != movieName) { movieName = movie.name; movieShots = 0; nextMovieShot = now }
            if (movie != null && movieShots < 3 && now >= nextMovieShot) {
                screenshot("movie${moviesBefore}_${movieShots}")
                movieShots++
                nextMovieShot = now + if (movieShots == 1) 2000 else 3000
            }
            if (movie == null && movieName != null) { movieName = null; moviesBefore++ }
            // The aim of an earlier screen is not the movie's.
            if (player.judging) target = null
            show(HudState.Mode.AUTO, sample.cpu, (stillMs / 1000).toInt(),
                movie?.let { listOf(it.name, it.format).filter(String::isNotEmpty).joinToString(" ") }.orEmpty())
            act(step.acts)

            val seconds = activeMs / 1000.0
            val verdict = crashFacts.verdict(activeMs) ?: hangWatch.sample(HangSample(activeMs, window, stillMs, blank, sample.cpu,
                sample.threads, stage, lastInputActiveMs, running.allPrograms().mapTo(HashSet()) { it.name }, movie != null,
                crashFacts.lockWait(), fps, lastInputKey))
            if (verdict != null) {
                screenshot("end")
                verdict.evidence.take(12).forEach { problem("evidence: $it") }
                event("end after ${seconds.toInt()} s: ${verdict.why}")
                finish(player, verdict.why, pictureSeen, windowAtMs >= 0, verdict = verdict)
                return
            }
            // The time limit does not cut a movie in two.
            val end = EndRules.decide(EndRules.Now(activeMs, windowAtMs, gone, step.stage == Stage.FINISHED, stillMs,
                sample.cpu, if (player.judging) limitMs + MOVIE_GRACE_MS else limitMs, pictureSeen, pictureAtMs, ddrawAtMs,
                presenting = fps > 5f))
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

    private fun show(mode: HudState.Mode, cpu: Double, stillSeconds: Int, movie: String) {
        // Boxes from before a click on them are kept by the player while it waits for the answer.
        val boxes = seen.map { HudBox(it.left, it.top, it.right, it.bottom, it.text, it.chosen) }
        val info = HudState(state.done + 1, state.games.size, game.name, (activeMs / 1000).toInt(), stage, doing, cpu, running.fps(),
            stillSeconds, waiting(cpu, stillSeconds), movie, target, boxes, lastLog, mode)
        activity.runOnUiThread { hud?.update(info) }
    }

    /** What the HUD says while a hang is not certain yet. */
    private fun waiting(cpu: Double, stillSeconds: Int) = when {
        stillSeconds < SUSPICIOUS_S -> ""
        cpu < 0 -> "nothing changes"
        cpu < 50 -> "nothing changes and the game does nothing"
        else -> "nothing changes, the game is working"
    }

    /** The user wants the next game: what was reached counts, nothing is tried again. */
    private fun skipped(player: AutoPlayer, pictureSeen: Boolean) {
        event("skipped by the user")
        finish(player, "skipped by the user", pictureSeen, skippedByUser = true)
    }

    private fun finish(player: AutoPlayer?, why: String, pictureSeen: Boolean, window: Boolean = windowAtMs >= 0,
                       exited: Boolean = false, hung: Boolean = false, stuck: Boolean = false, verdict: HangVerdict? = null,
                       skippedByUser: Boolean = false) {
        if (!ended.compareAndSet(false, true)) return
        player?.finish(SystemClock.elapsedRealtime())
        player?.let { try { learnedFile.apply { parentFile?.mkdirs() }.writeText(it.learned) } catch (e: java.io.IOException) { Log.w(TAG, "learned", e) } }
        val movies = player?.movies.orEmpty()
        val seconds = activeMs / 1000.0
        val reached = maxOf(bestStage, stage)
        val (ruled, rule) = OutcomeRules.decide(Facts(window, pictureSeen, exited, hung, reached,
            movies.any { it.stage == Stage.STORY }, seconds))
        var outcome = ruled
        var reason = if (stuck && window && pictureSeen) why else rule
        if (verdict != null) {
            outcome = when (verdict.kind) {
                HangVerdict.Kind.CRASHED -> Outcome.CRASHED
                HangVerdict.Kind.HUNG -> Outcome.HUNG
                HangVerdict.Kind.ERROR_BOX -> Outcome.CRASHED
                HangVerdict.Kind.STUCK_BLACK -> Outcome.NO_PICTURE
            }
            if (!window) outcome = Outcome.NO_START
            reason = why
        }
        // Getting into the story is not playing when it stops there for good.
        if (outcome == Outcome.HUNG && reached == Stage.STORY) reason = "hung after ${seconds.toInt()} s in the story: $reason"
        if (skippedByUser) {
            // Short of the title screen a skipped start says nothing about the game.
            if (outcome != Outcome.PLAYS && outcome != Outcome.REACHES_TITLE) outcome = Outcome.NOT_TESTED
            reason = why
        }
        facts.messageBoxes.forEach { problem("message box: $it") }
        movies.filter { it.verdict != MovieVerdict.PLAYED && it.verdict != MovieVerdict.UNCLEAR }.forEach { problem("movie ${it.name}: ${it.verdict}") }
        val report = GameReport(
            title = game.name,
            vndb = hostGame.vndb,
            engine = hostGame.engineName,
            exe = hostGame.exe?.name.orEmpty(),
            container = hostGame.containerName,
            outcome = outcome,
            reason = reason,
            setup = setupText,
            starts = game.attempts,
            seconds = seconds.toInt(),
            stage = reached,
            choices = player?.choices ?: 0,
            textScreens = player?.textScreens ?: 0,
            moviesInFiles = movieState,
            movies = movies,
            fpsAvg = frameRates.avg.takeIf { it > 0 } ?: facts.fpsAvg,
            fpsMin = frameRates.min.takeIf { it > 0 } ?: facts.fpsMin,
            problems = synchronized(problems) { problems.toList() },
            timeline = synchronized(timeline) { timeline.toList() })
        val result = AttemptResult(outcome, reason, setupText, report.toJson())
        var again = false
        store.update { s ->
            val change = if (!skippedByUser && TestRun.mayRetry(s, index, outcome)) nextSetup(outcome) else null
            again = TestRun.finishAttempt(s, index, result, change, System.currentTimeMillis())
        }
        running.log("[testlab] result $outcome ($why) again=$again")
        activity.runOnUiThread { running.end() }
    }

    /**
     * What to try on the next start, already stored in the shortcut by the app (the run gives it back its own settings
     * afterwards).
     */
    private fun nextSetup(outcome: Outcome): SetupChange? {
        // A copy protection does not go away with another setting.
        if (protection != null) return null
        val hints = SetupHints(screenHint?.first, screenHint?.second, ddrawHint != null, outcome < Outcome.STARTS)
        return hostGame.nextSetup(hints)?.let { SetupChange(emptyMap(), it) }
    }

    private fun event(text: String) {
        val at = (SystemClock.elapsedRealtime() - beganAt) / 1000.0
        synchronized(timeline) { if (timeline.size < 500) timeline.add(TimelineEvent(at, text.take(200))) }
        running.log("[testlab] t=${at.toInt()} $text")
    }

    // ---- pictures ----

    private fun grab(width: Int): Frame? {
        val bitmap = running.picture(width) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return Frame(bitmap.width, bitmap.height, pixels)
    }

    private fun screenshot(label: String) {
        if (shots >= MAX_SHOTS && label != "end") return
        val bitmap = running.picture(SHOT_WIDTH) ?: return
        shotDir.mkdirs()
        val name = String.format(java.util.Locale.ROOT, "%d-%02d_%s.jpg", game.attempts, shots++, label)
        try {
            File(shotDir, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        } catch (e: java.io.IOException) {
            Log.w(TAG, "screenshot", e)
        }
    }

    // ---- input ----

    private fun input(key: Boolean) {
        lastInputKey = key
        lastInputAt = SystemClock.elapsedRealtime()
        lastInputActiveMs = activeMs
    }

    /** The player's last click or key (SystemClock.elapsedRealtime), -1 if none. */
    @Volatile override var lastInputAt = -1L
        private set

    private fun move(x: Float, y: Float): Boolean {
        target = x to y
        return running.movePointer(x, y)
    }

    private fun click(x: Float, y: Float, button: HostButton, holdMs: Long) {
        if (!move(x, y)) return
        // Engines that poll once a frame must see the pointer there before the button, and the button for a while.
        Thread.sleep(60)
        input(false)
        synchronized(this) { heldButtons.add(button); running.button(button, true) }
        Thread.sleep(holdMs)
        synchronized(this) { running.button(button, false); heldButtons.remove(button) }
    }

    @Synchronized
    private fun press(key: Key) {
        val code = code(key)
        input(true)
        heldKeys.add(code)
        running.key(code, true)
    }

    @Synchronized
    private fun release(key: Key) {
        val code = code(key)
        heldKeys.remove(code)
        running.key(code, false)
    }

    private fun act(acts: List<Act>) {
        for (act in acts) {
            if (!alive || pausedAt != 0L) return
            when (act) {
                is Act.Move -> move(act.x, act.y)
                is Act.Click -> click(act.x, act.y, HostButton.LEFT, act.holdMs)
                is Act.RightClick -> click(act.x, act.y, HostButton.RIGHT, 120)
                is Act.Tap -> { press(act.key); Thread.sleep(act.holdMs); release(act.key) }
                is Act.Press -> press(act.key)
                is Act.Release -> release(act.key)
                is Act.Wait -> Thread.sleep(act.ms)
            }
        }
    }

    @Synchronized
    private fun releaseAll() {
        for (code in heldKeys.toList()) running.key(code, false)
        heldKeys.clear()
        for (button in heldButtons.toList()) running.button(button, false)
        heldButtons.clear()
    }

    companion object {
        private const val TAG = "TestLab"
        private const val SMALL_WIDTH = 320
        private const val BIG_WIDTH = 1280
        private const val SHOT_WIDTH = 960
        private const val MAX_SHOTS = 40
        /** Back pauses the player; a stray press must not stall the run for good. */
        private const val PAUSE_MS = 3 * 60_000L
        private const val SUSPICIOUS_S = 20
        private const val MOVIE_GRACE_MS = 30_000L
        private const val GONE_MS = 8_000L

        /** The session of this game, when it was started by the run that is going on. */
        fun attach(host: SuiteHost, running: RunningGame, runId: String): TestSession? {
            val store = RunController.store(host)
            val state = store.load() ?: return null
            if (state.id != runId || !state.active) return null
            val index = state.games.indexOfFirst {
                it.state == GameState.RUNNING && it.shortcutPath == running.game.shortcutPath && it.containerId == running.game.containerId
            }
            if (index < 0) return null
            return TestSession(host, running, store, state, index)
        }

        private fun code(key: Key) = when (key) {
            Key.ENTER -> HostKey.ENTER
            Key.SPACE -> HostKey.SPACE
            Key.ESCAPE -> HostKey.ESCAPE
            Key.CTRL -> HostKey.CTRL
            Key.UP -> HostKey.UP
            Key.DOWN -> HostKey.DOWN
            Key.LEFT -> HostKey.LEFT
            Key.RIGHT -> HostKey.RIGHT
            Key.TAB -> HostKey.TAB
            Key.Y -> HostKey.Y
            Key.F4 -> HostKey.F4
        }
    }
}

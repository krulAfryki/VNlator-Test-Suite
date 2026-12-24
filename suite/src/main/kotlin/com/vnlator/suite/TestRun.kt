package com.vnlator.suite

import org.json.JSONArray
import org.json.JSONObject

/*
 * The state of one test run and the rules that move it forward. The app restarts itself after every game, so all of it
 * lives on disk ([RunStore]). No Android code.
 */

enum class AfterMovie { NEXT_GAME, GO_ON }

data class RunOptions(val minutes: Int = 10, val tries: Int = 3, val afterMovie: AfterMovie = AfterMovie.NEXT_GAME,
                      val dimScreen: Boolean = false)

enum class GameState { PENDING, RUNNING, RETRY, DONE }

/** The save folder of a game: backed up before the first start, put back after the last one. */
enum class SaveState { NOT_CHECKED, BACKED_UP, NOTHING_TO_SAVE, BACKUP_FAILED, RESTORED, RESTORE_FAILED }

/** How one start went. [report] is the GameReport as JSON text. */
data class AttemptResult(val outcome: Outcome, val reason: String, val setup: String, val report: String = "")

/** Settings to try on the next start: shortcut extras (temporary, the originals come back) and words for the report. */
data class SetupChange(val extras: Map<String, String?>, val describe: String)

class RunGame(val shortcutPath: String, val containerId: Int, val name: String) {
    var state = GameState.PENDING
    var attempts = 0
    var attemptStartedAt = 0L
    /** The shortcut extras as they were before the first start (null value: the extra did not exist). */
    var original: Map<String, String?>? = null
    /** Where the setup now being tried came from, "" for the user's own settings. */
    var setup = ""
    var best: AttemptResult? = null
    /** One line per start: setup and what came out. */
    val history = ArrayList<String>()
    var saveState = SaveState.NOT_CHECKED
    var saveBackup = ""
    var saveNote = ""

    val outcome get() = best?.outcome ?: Outcome.NOT_TESTED
}

class RunState(val id: String, val startedAt: Long, val options: RunOptions, val games: List<RunGame>) {
    var endedAt = 0L
    /** Stopped by the user or a guard; "Continue" clears it. */
    var stopped = false
    var stopReason = ""
    /** All games are done. */
    var finished = false
    /** The result popup was shown. */
    var shown = false
    /** Starts of the app since the last game started; guards against an endless restart loop. */
    var resumes = 0
    /** The user's preferences the run changed (null value: it was not set). */
    var preferences: Map<String, Boolean?>? = null

    val active get() = !finished && !stopped
    val done get() = games.count { it.state == GameState.DONE }
}

object TestRun {
    const val MAX_TRIES = 3
    private const val MAX_RESUMES = 4

    fun create(id: String, now: Long, options: RunOptions, games: List<RunGame>) = RunState(id, now, options, games)

    /** The game to start now: a retry goes on at once, otherwise the first one not tested. */
    fun next(state: RunState): Int? {
        if (!state.active) return null
        val retry = state.games.indexOfFirst { it.state == GameState.RETRY }
        if (retry >= 0) return retry
        val pending = state.games.indexOfFirst { it.state == GameState.PENDING }
        return if (pending >= 0) pending else null
    }

    fun startAttempt(state: RunState, index: Int, now: Long) {
        val game = state.games[index]
        game.state = GameState.RUNNING
        game.attempts++
        game.attemptStartedAt = now
        state.resumes = 0
    }

    /** Whether another start with other settings can still tell something new. */
    fun mayRetry(state: RunState, index: Int, outcome: Outcome): Boolean =
        outcome < Outcome.REACHES_TITLE && state.games[index].attempts < minOf(state.options.tries, MAX_TRIES)

    /**
     * Records a start. [change] is what to try next, or null. Returns true when the game will be started again.
     * The best of all starts is the game's result (a later one wins a tie).
     */
    fun finishAttempt(state: RunState, index: Int, result: AttemptResult, change: SetupChange?, now: Long): Boolean {
        val game = state.games[index]
        game.history.add("${game.attempts}. ${result.setup.ifEmpty { "as configured" }}: ${result.outcome}" +
            (if (result.reason.isEmpty()) "" else " (${result.reason})"))
        val old = game.best
        if (old == null || result.outcome >= old.outcome) game.best = result
        val again = change != null && mayRetry(state, index, result.outcome)
        game.state = if (again) GameState.RETRY else GameState.DONE
        if (again) game.setup = change!!.describe
        checkFinished(state, now)
        return again
    }

    /** The user ended the game or the run while it was running: the start does not count. */
    fun interrupt(state: RunState, index: Int, reason: String) {
        val game = state.games[index]
        if (game.state == GameState.RUNNING) {
            game.attempts = maxOf(0, game.attempts - 1)
            game.state = if (game.setup.isEmpty()) GameState.PENDING else GameState.RETRY
        }
        stop(state, reason)
    }

    fun stop(state: RunState, reason: String) {
        if (state.finished) return
        state.stopped = true
        state.stopReason = reason
    }

    /** Takes up a stopped run again. */
    fun resume(state: RunState) {
        state.stopped = false
        state.stopReason = ""
        state.resumes = 0
    }

    /** A game that was running when the app process died. Its result is [crash]; it is not started again. */
    fun recover(state: RunState, now: Long, crash: (RunGame) -> AttemptResult): List<Int> {
        val lost = state.games.indices.filter { state.games[it].state == GameState.RUNNING }
        for (i in lost) finishAttempt(state, i, crash(state.games[i]), null, now)
        return lost
    }

    /** Called on every start of the app during a run. False: something is wrong, the run was stopped. */
    fun noteResume(state: RunState): Boolean {
        if (++state.resumes <= MAX_RESUMES) return true
        stop(state, "the app restarted $MAX_RESUMES times without starting a game")
        return false
    }

    /** Takes a game out of the run without a start (its shortcut is gone, its exe is missing, ...). */
    fun skip(state: RunState, index: Int, result: AttemptResult, now: Long) {
        val game = state.games[index]
        game.best = result
        game.history.add("${result.outcome} (${result.reason})")
        game.state = GameState.DONE
        // The app got as far as this game: not a restart loop.
        state.resumes = 0
        checkFinished(state, now)
    }

    private fun checkFinished(state: RunState, now: Long) {
        if (state.games.all { it.state == GameState.DONE }) {
            state.finished = true
            state.stopped = false
            state.endedAt = now
        }
    }

    fun toJson(state: RunState): String = JSONObject().apply {
        put("id", state.id)
        put("startedAt", state.startedAt)
        put("endedAt", state.endedAt)
        put("options", JSONObject().put("minutes", state.options.minutes).put("tries", state.options.tries)
            .put("afterMovie", state.options.afterMovie.name).put("dim", state.options.dimScreen))
        put("stopped", state.stopped)
        put("stopReason", state.stopReason)
        put("finished", state.finished)
        put("shown", state.shown)
        put("resumes", state.resumes)
        state.preferences?.let { put("preferences", nullable(it)) }
        put("games", JSONArray().also { array ->
            for (g in state.games) array.put(JSONObject().apply {
                put("shortcut", g.shortcutPath)
                put("container", g.containerId)
                put("name", g.name)
                put("state", g.state.name)
                put("attempts", g.attempts)
                put("attemptStartedAt", g.attemptStartedAt)
                g.original?.let { put("original", nullable(it)) }
                put("setup", g.setup)
                g.best?.let {
                    put("best", JSONObject().put("outcome", it.outcome.name).put("reason", it.reason)
                        .put("setup", it.setup).put("report", it.report))
                }
                put("history", JSONArray(g.history))
                put("saveState", g.saveState.name)
                put("saveBackup", g.saveBackup)
                put("saveNote", g.saveNote)
            })
        })
    }.toString()

    /** Throws org.json.JSONException or IllegalArgumentException for a damaged file. */
    fun fromJson(text: String): RunState {
        val json = JSONObject(text)
        val o = json.getJSONObject("options")
        val options = RunOptions(o.getInt("minutes"), o.getInt("tries"), AfterMovie.valueOf(o.getString("afterMovie")), o.optBoolean("dim"))
        val array = json.getJSONArray("games")
        val games = (0 until array.length()).map { i ->
            val j = array.getJSONObject(i)
            RunGame(j.getString("shortcut"), j.getInt("container"), j.getString("name")).apply {
                state = GameState.valueOf(j.getString("state"))
                attempts = j.getInt("attempts")
                attemptStartedAt = j.optLong("attemptStartedAt")
                original = j.optJSONObject("original")?.let { values(it) { v -> v as String } }
                setup = j.optString("setup")
                best = j.optJSONObject("best")?.let {
                    AttemptResult(Outcome.valueOf(it.getString("outcome")), it.optString("reason"), it.optString("setup"), it.optString("report"))
                }
                j.optJSONArray("history")?.let { h -> for (k in 0 until h.length()) history.add(h.getString(k)) }
                saveState = SaveState.valueOf(j.getString("saveState"))
                saveBackup = j.optString("saveBackup")
                saveNote = j.optString("saveNote")
            }
        }
        return RunState(json.getString("id"), json.getLong("startedAt"), options, games).apply {
            endedAt = json.optLong("endedAt")
            stopped = json.optBoolean("stopped")
            stopReason = json.optString("stopReason")
            finished = json.optBoolean("finished")
            shown = json.optBoolean("shown")
            resumes = json.optInt("resumes")
            preferences = json.optJSONObject("preferences")?.let { values(it) { v -> v as Boolean } }
        }
    }

    private fun nullable(map: Map<String, Any?>) = JSONObject().apply { for ((k, v) in map) put(k, v ?: JSONObject.NULL) }

    private fun <T> values(json: JSONObject, read: (Any) -> T): Map<String, T?> =
        json.keys().asSequence().associateWith { k -> if (json.isNull(k)) null else read(json.get(k)) }
}

/** What the session saw of one start, for the outcome. */
data class Facts(
    val windowSeen: Boolean,
    /** A picture that was not one-coloured black or white. */
    val pictureSeen: Boolean,
    /** The program ended by itself before the test did. */
    val exited: Boolean,
    /** No new picture and nothing running for a long time. */
    val hung: Boolean,
    val stage: Stage,
    /** A movie of the story got a verdict. */
    val storyMovie: Boolean,
    val seconds: Double
)

object OutcomeRules {
    fun decide(f: Facts): Pair<Outcome, String> {
        val reached = when {
            f.storyMovie || f.stage == Stage.STORY || f.stage == Stage.FINISHED -> Outcome.PLAYS
            f.stage == Stage.TITLE -> Outcome.REACHES_TITLE
            else -> Outcome.STARTS
        }
        val after = "after ${f.seconds.toInt()} s"
        return when {
            !f.windowSeen -> Outcome.NO_START to if (f.exited) "closed $after without a window" else "no window $after"
            // The end of a trial looks the same as a crash from here; the log tells.
            f.exited -> Outcome.CRASHED to "the program ended $after (stage ${f.stage})" +
                if (reached == Outcome.PLAYS) ": a crash, or the game closed itself (end of a trial?)" else ""
            !f.pictureSeen -> Outcome.NO_PICTURE to "a window, but never a picture"
            f.hung -> Outcome.HUNG to "no new picture and no activity (stage ${f.stage})"
            reached == Outcome.STARTS -> reached to "no title screen or story reached"
            else -> reached to ""
        }
    }
}

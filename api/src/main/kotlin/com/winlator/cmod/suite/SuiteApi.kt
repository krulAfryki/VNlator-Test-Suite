package com.winlator.cmod.suite

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/*
 * The contract between the app and the downloaded test suite (github.com/krulAfryki/VNlator-Test-Suite). This file is
 * the same in both repositories, byte for byte; the suite's build checks that. The app implements SuiteHost, HostGame
 * and RunningGame, the suite implements TestSuite, SuiteScreen and SuiteSession.
 * A change that breaks either side raises VERSION. The app only downloads and loads a suite of its own VERSION.
 */
object SuiteApi {
    const val VERSION = 1
    /** The class of the suite the app creates (public, constructor without parameters, a [TestSuite]). */
    const val ENTRY = "com.vnlator.suite.Suite"
    /** Intent extra of a game started by a run: the run's id. */
    const val EXTRA_RUN = "testlab_run"
}

// ---- implemented by the suite ----

interface TestSuite {
    /** Once per process, before anything else. Fast: no scanning, no network. */
    fun attach(host: SuiteHost)
    /** A run goes on, something waits to be put back, or results were not shown: the app opens the suite's screen at its start. */
    fun needsScreen(): Boolean
    fun screen(activity: AppCompatActivity): SuiteScreen
    /** The session of a game that was started with [runId], or null when that run is over. */
    fun session(game: RunningGame, runId: String): SuiteSession?
    /** For the watchdog, which runs in a process of its own; null without a run. */
    fun watch(): WatchState?
    /** The user tapped Stop in the notification; [appAlive] false: nobody else can end the run. */
    fun requestStop(appAlive: Boolean)
    /** The watchdog is about to end an app that no longer answers. */
    fun markStalled()
}

/** [beat]: changes while the run is alive. */
data class WatchState(val active: Boolean, val done: Int, val total: Int, val beat: Long)

interface SuiteScreen {
    val view: View
    fun onResume()
    /** False: the app closes the screen. */
    fun onBack(): Boolean
    fun onPermissionResult()
    fun onDestroy()
}

/** One running game. Called on the UI thread. */
interface SuiteSession {
    fun start()
    /** Something the app would have shown as a popup or notice. */
    fun problem(text: String)
    fun ddrawFailure(reason: String)
    /** The game wants [screen] ("1600x900"); [kind] is the name of the reason. */
    fun screenTooSmall(screen: String, kind: String)
    fun guestExited()
    /** The game cannot be started; the app closes the activity afterwards. */
    fun startFailed(reason: String)
    /** The activity is closing. */
    fun onExit()
    fun onBack()
    /** True when the touch belongs to the suite and the game must not get it. */
    fun handleTouch(event: MotionEvent): Boolean
    /** SystemClock.elapsedRealtime of the last input the suite sent, -1 without one. */
    val lastInputAt: Long
    fun dispose()
}

// ---- implemented by the app ----

interface SuiteHost {
    val context: Context
    /** Unpacked suite: text reader models, programs for the container. Read only. */
    val suiteDir: File
    /** Kept between updates of the suite: runs, reports, logs. */
    val dataDir: File
    val app: AppFacts

    fun games(): List<HostGame>
    /** Null when the shortcut or its container is gone. */
    fun game(shortcutPath: String, containerId: Int): HostGame?
    fun launch(activity: Activity, game: HostGame, runId: String)
    fun restartApp()
    fun startWatchdog()
    fun stopWatchdog()

    /** The log switches a run needs, by preference name; null: not set by the user. */
    fun debugSwitches(): Map<String, Boolean?>
    /** Null removes the preference again. */
    fun setDebugSwitches(values: Map<String, Boolean?>)
    /** Log files written for a game since [since] (System.currentTimeMillis). */
    fun logs(gameName: String, since: Long): List<File>

    /** Popups in the design of the app. */
    fun info(activity: AppCompatActivity, title: String, message: String, done: (() -> Unit)? = null)
    fun confirm(activity: AppCompatActivity, title: String, message: String, yes: String, no: String, onYes: () -> Unit)
    /** While set, the app shows no popups and hands their text over. */
    fun swallowPopups(sink: ((title: String, message: String) -> Unit)?)
    fun share(activity: Activity, file: File)
    /** The copy in Download, or null. */
    fun saveToDownloads(file: File): File?

    /** Results of a run: kept on this phone and shown next to what the public list says. */
    fun recordResults(results: List<CompatResult>)
    /** This phone holds the owner's key of the compatibility list. */
    val canPublish: Boolean
    /** Writes to the public compatibility list. [done] on the UI thread with null or what went wrong. */
    fun publish(results: List<CompatResult>, done: (error: String?) -> Unit)
}

data class AppFacts(val build: String, val commit: String, val patches: String, val gpu: String)

/** [status]: works, minor, broken. [movies]: works, broken, none, unknown. */
data class CompatResult(val title: String, val vndb: String, val status: String, val movies: String, val note: String,
                        val build: String, val date: String)

enum class HostSaves { BACKED_UP, NOTHING_TO_SAVE, FAILED }
/** [path] is the backup, [error] why it failed, [keptCopy] an older copy that was never put back. */
data class SavesBackup(val state: HostSaves, val path: String = "", val error: String = "", val keptCopy: String = "")

/** [state]: name of the movie answer (FOUND, MAYBE, NONE_FOUND, UNKNOWN). [files]: absolute paths of plain movie files. */
data class MovieFacts(val state: String, val count: Int, val files: Set<String>)

/** What a failed start hints at, for [HostGame.nextSetup]. */
data class SetupHints(val screen: String? = null, val screenKind: String? = null, val ddrawFailed: Boolean = false,
                      /** The game showed nothing usable: other emulator settings may help. */
                      val tryEmulator: Boolean = false)

/** A shortcut of the library. */
interface HostGame {
    val shortcutPath: String
    val containerId: Int
    val containerName: String
    val name: String
    val exe: File?
    val gameDir: File?
    /** Id of the engine ("kirikiri", "siglus", ...) and its name, or "". */
    val engineId: String
    val engineName: String
    val vndb: String
    /** What the public list says: works, minor, broken, untested. */
    val status: String
    /** Text of a known copy protection that stops the game, or null. */
    val protection: String?
    fun cover(): Bitmap?
    /** Slow the first time (reads the game's folder). */
    fun movies(): MovieFacts

    /** The settings a run may change, as they are now; null: not set. */
    fun settings(): Map<String, String?>
    fun restoreSettings(values: Map<String, String?>)
    /** Input and renderer settings the player can work with; returns a note for the report or "". */
    fun makePlayable(): String
    fun describeSetup(): String
    /** Changes the shortcut to the next thing worth trying and describes it; null: nothing left. */
    fun nextSetup(hints: SetupHints): String?

    fun backupSaves(): SavesBackup
    /** Null or what went wrong. */
    fun restoreSaves(path: String): String?
    fun saveFiles(): List<String>
    /** File name to content: the shortcut and the container settings, for the report. */
    fun settingsFiles(): Map<String, String>
}

/** Mouse buttons and keys the suite may press. */
enum class HostButton { LEFT, RIGHT, MIDDLE }
enum class HostKey { ENTER, SPACE, ESCAPE, CTRL, ALT, SHIFT, TAB, UP, DOWN, LEFT, RIGHT, PAGE_UP, PAGE_DOWN, Y, N, F4 }

/** A program running in the container; [pid] is the Linux process id, [name] the exe name in lower case. */
data class HostProcess(val pid: Int, val name: String)

/** The game on the screen. Thread safe unless said. Positions are fractions (0..1) of the picture [picture] returns. */
interface RunningGame {
    val activity: AppCompatActivity
    val game: HostGame
    /** The first window of the game was seen. */
    val windowSeen: Boolean
    /** The game is on the screen and running: not paused, covered or closing. */
    val watchable: Boolean
    /** Set by the app when the program ended normally. */
    val exitCode: Int?

    /** The game's picture without the suite's own views, at most [width] wide; null when there is none. Not on the UI thread. */
    fun picture(width: Int): Bitmap?
    /** False when there is no picture to point at. */
    fun movePointer(x: Float, y: Float): Boolean
    /** Where the X server has the pointer now, or null. */
    fun pointer(): Pair<Float, Float>?
    /** The same place on the phone's screen, in pixels; null when there is no picture. */
    fun toScreen(x: Float, y: Float): Pair<Float, Float>?
    fun fromScreen(rawX: Float, rawY: Float): Pair<Float, Float>?
    fun button(button: HostButton, down: Boolean)
    fun key(key: HostKey, down: Boolean)

    /** Programs of the container that are not part of Wine itself. */
    fun programs(): List<HostProcess>
    /** All of them, with Wine's own (winedbg.exe, explorer.exe, services.exe, ...). */
    fun allPrograms(): List<HostProcess>
    /** Starts a program of the suite inside the container; its output reaches [onLog]. */
    fun runHelper(exe: File, args: List<String>)
    /** Every line of the game's log, from many threads. */
    fun onLog(listener: (String) -> Unit)
    /** Writes a line to the game's log. */
    fun log(line: String)
    /** Frames per second of the game's window now, or -1. */
    fun fps(): Float

    /** Closes the game; the app restarts and opens the suite's screen again. UI thread. */
    fun end()
}

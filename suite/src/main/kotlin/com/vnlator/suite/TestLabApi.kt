package com.vnlator.suite

/*
 * Contracts of the compatibility test mode (project-management/COMPAT_TEST_MODE.md). No Android code in this file: the
 * same player, movie judge and text reader run in the app and in the lab (tools/vnlab/testlab) against real games.
 */

/** One picture of the game area, 0xAARRGGBB, row by row. */
class Frame(val width: Int, val height: Int, val pixels: IntArray)

enum class Key { ENTER, SPACE, ESCAPE, CTRL, UP, DOWN, LEFT, RIGHT, TAB, Y, F4 }

/** Input for the game. Positions are fractions (0..1) of the game area. */
sealed interface Act {
    data class Move(val x: Float, val y: Float) : Act
    data class Click(val x: Float, val y: Float, val holdMs: Long = 120) : Act
    data class RightClick(val x: Float, val y: Float) : Act
    data class Tap(val key: Key, val holdMs: Long = 80) : Act
    data class Press(val key: Key) : Act
    data class Release(val key: Key) : Act
    data class Wait(val ms: Long) : Act
}

/** A piece of text on the screen; edges as fractions of the picture, [score] 0..1. */
data class TextBox(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float, val score: Float) {
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
    /** Where each character of [text] is (x in the picture); null when the reader does not say. */
    var at: FloatArray? = null
}

/** Reads text from a picture; slow (hundreds of ms), never called on the UI thread. */
interface TextReader : AutoCloseable {
    fun read(frame: Frame): List<TextBox>
    override fun close() {}
}

/** A movie that seems to be playing. [source]: wine (DirectShow, Media Foundation, MCI, ...), file (a movie file is open), picture. */
data class MovieSignal(val source: String, val name: String, val format: String)

/** What the app knows besides the picture at one moment. */
data class Signals(
    val nowMs: Long,
    val windowSeen: Boolean,
    val alive: Boolean,
    val movie: MovieSignal? = null,
    /** CPU use of the game in percent of one core, or -1. */
    val cpu: Double = -1.0,
    /** Text of a Windows message box or dialog that is open, or null. */
    val dialog: String? = null,
    /** Movie files the game folder is known to have. */
    val movieFiles: Int = 0
)

enum class Stage { STARTING, INTRO, TITLE, STORY, FINISHED }

/** What to do now. [waitMs] until the next call; [note] goes to the log and the report timeline when it is not null. */
data class Step(val stage: Stage, val acts: List<Act>, val waitMs: Long, val note: String? = null)

/** Plays a game without a person: from the first window through the title menu into the story, skipping text and taking choices. */
interface Player {
    fun step(frame: Frame?, signals: Signals): Step
    /** Facts for the report. */
    val stage: Stage
    val choices: Int
    val textScreens: Int
}

enum class MovieVerdict { PLAYED, BLACK, WHITE, FROZEN, STUTTER, CRASHED, UNCLEAR }

data class MovieResult(val name: String, val format: String, val source: String, val verdict: MovieVerdict, val seconds: Double,
                       /** Different pictures per second while it ran, as far as the samples can tell. */
                       val changesPerSecond: Double, val stage: Stage, val atMs: Long)

/** How a game did as a whole, best last. */
enum class Outcome { NOT_TESTED, NO_START, NO_PICTURE, CRASHED, HUNG, STARTS, REACHES_TITLE, PLAYS }

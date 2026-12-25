package com.vnlator.suite

/**
 * What the threads of the game did since the sample before: [busiest] in percent of one core, [name] of that
 * thread, [stuckSyscall] when a thread stayed in an uninterruptible kernel wait (a GPU or storage wait).
 */
data class ThreadLoad(val busiest: Double, val name: String, val stuckSyscall: Boolean)

/** One look at the running game. */
data class HangSample(
    /** Any monotonic clock; [lastInputMs] is on the same one. */
    val nowMs: Long,
    val windowSeen: Boolean,
    /** Time since the picture last changed. */
    val stillMs: Long,
    /** The picture is (mostly) one colour. */
    val blank: Boolean,
    /** Percent of one core used by the game; negative: unknown. */
    val cpu: Double,
    val threads: ThreadLoad?,
    val stage: Stage,
    /** When the player last sent a click or key; negative: never. */
    val lastInputMs: Long,
    /** Names of all programs in the container, Wine's own too. */
    val programs: Set<String>,
    val movie: Boolean,
    /** [CrashFacts.lockWait]. */
    val lockedIn: String? = null,
    /** Frames the game presents per second; -1: unknown. A dead game presents none. */
    val fps: Float = -1f,
    /** The last input was a key, not a click. */
    val lastInputKey: Boolean = false
)

/** Why a start is over although the program may still run, with the lines that show it (for the report). */
data class HangVerdict(val why: String, val kind: Kind, val evidence: List<String>) {
    enum class Kind { CRASHED, HUNG, ERROR_BOX, STUCK_BLACK }
}

/**
 * Notices games that stand, long before the time limit of a start. A game that computes gets more time than an
 * idle one (shader compiling and unpacking are slow under emulation), and a still picture alone is no hang: a
 * title screen or a text waits for input. Pauses (samples missing), movies and a new stage start the waiting anew.
 * No Android code; one instance per start.
 */
class HangWatch {
    private var startedAt = -1L
    private var lastAt = -1L
    private var resetAt = 0L
    private var stage: Stage? = null
    private var window = false
    private var debuggerAt = -1L
    private var workedAt = -1L
    private var changedAt = 0L
    private var inputs = 0
    private var countedInput = -1L
    private val kinds = HashSet<Boolean>()
    private var presentedAt = -1L
    private var done: HangVerdict? = null

    fun sample(s: HangSample): HangVerdict? {
        done?.let { return it }
        if (s.stage == Stage.FINISHED) return null
        val now = s.nowMs
        if (startedAt < 0) { startedAt = now; resetAt = now }
        val gap = lastAt >= 0 && now - lastAt > GAP_MS
        lastAt = now
        if (gap) {
            // The time the run was paused does not count for the debugger or the missing window either.
            startedAt = now
            debuggerAt = -1
        }
        val programs = s.programs.map { it.substringAfterLast('\\').substringAfterLast('/').lowercase(java.util.Locale.ROOT) }.toSet()

        if (DEBUGGER in programs) {
            if (debuggerAt < 0) debuggerAt = now
            if (now - debuggerAt > DEBUGGER_MS) return end("the game crashed: Wine's debugger opened", HangVerdict.Kind.CRASHED,
                "$DEBUGGER runs for ${seconds(now - debuggerAt)}")
        } else debuggerAt = -1

        if (gap || s.stage != stage || s.windowSeen != window || s.movie && s.stillMs < MOVIE_STILL_MS ||
            programs.any { it in INSTALLERS }) {
            stage = s.stage
            window = s.windowSeen
            resetAt = now
            inputs = 0
            kinds.clear()
        }
        val load = s.threads?.busiest ?: s.cpu
        // Unknown load counts as work: nothing is called idle without having been measured.
        if (load < 0 || load >= QUIET) workedAt = now

        // The picture as it is now came at this time; inputs sent after it had no effect so far.
        val changed = now - s.stillMs
        if (changed > changedAt + SAME_MS) { inputs = 0; kinds.clear() }
        changedAt = changed
        if (s.lastInputMs >= 0 && s.lastInputMs > maxOf(changed, resetAt)) {
            kinds.add(s.lastInputKey)
            if (inputs == 0 || s.lastInputMs - countedInput >= INPUT_GAP_MS) {
                inputs++
                countedInput = s.lastInputMs
            }
        }
        if (s.fps > PRESENTING_FPS) presentedAt = now
        // An engine that goes on rendering lives, whatever its picture does: the player cannot get on, no more.
        val presenting = presentedAt >= 0 && now - presentedAt <= PRESENTING_MS

        val busy = load >= BUSY
        val quiet = load >= 0 && load < QUIET
        if (!s.windowSeen) {
            val waited = now - maxOf(startedAt, resetAt)
            val idleFor = now - maxOf(resetAt, workedAt)
            return when {
                waited > NO_WINDOW_BUSY_MS -> end("no window after ${seconds(waited)}", HangVerdict.Kind.HUNG, *facts(s))
                waited > NO_WINDOW_MS && quiet && idleFor >= SETTLED_MS ->
                    end("no window after ${seconds(waited)} and nothing is working", HangVerdict.Kind.HUNG, *facts(s))
                else -> null
            }
        }
        val still = minOf(s.stillMs, now - resetAt)
        // A lock that does not come free, and all signs of standing: said with where it is.
        if (!presenting && s.lockedIn != null && still >= LOCKED_MS && s.cpu >= 0 && s.cpu < LOCKED_CPU && inputs >= INPUTS) return end(
            if (s.lockedIn.isEmpty()) "the game is deadlocked: it did not react to $inputs inputs for ${seconds(still)}"
            else "the emulator is deadlocked (${s.lockedIn})", HangVerdict.Kind.HUNG, *facts(s))
        if (s.blank) {
            val limit = when { busy -> BLANK_BUSY_MS; quiet -> BLANK_MS; else -> BLANK_WORKING_MS }
            return if (still > limit)
                end("the picture stayed empty for ${seconds(still)}", HangVerdict.Kind.STUCK_BLACK, *facts(s)) else null
        }
        // In the story a still picture that eats clicks may only want a key, or the other way round: both, and longer.
        val story = s.stage == Stage.STORY
        val limit = if (busy) IGNORING_BUSY_MS else if (story) IGNORING_STORY_MS else IGNORING_MS
        return if (!presenting && still > limit && inputs >= INPUTS && (!story || kinds.size > 1) && s.cpu >= 0)
            end("the game did not react to $inputs inputs for ${seconds(still)}", HangVerdict.Kind.HUNG, *facts(s)) else null
    }

    private fun facts(s: HangSample): Array<String> = listOfNotNull(
        "stage ${s.stage.name.lowercase()}, picture " + (if (!s.windowSeen) "none" else if (s.blank) "one colour" else "unchanged"),
        if (s.cpu >= 0) "CPU ${s.cpu.toInt()} % of one core" else null,
        s.threads?.let { "busiest thread ${it.name} ${it.busiest.toInt()} %" + if (it.stuckSyscall) ", a thread waits in the kernel" else "" }
    ).toTypedArray()

    private fun end(why: String, kind: HangVerdict.Kind, vararg evidence: String) =
        HangVerdict(why, kind, evidence.toList()).also { done = it }

    private fun seconds(ms: Long) = "${ms / 1000} s"

    private companion object {
        const val DEBUGGER = "winedbg.exe"
        /** A runtime being set up before the game shows anything. */
        val INSTALLERS = setOf("wineboot.exe", "msiexec.exe")
        const val DEBUGGER_MS = 3_000L
        /** Longer without a sample: the run was paused or covered. */
        const val GAP_MS = 15_000L
        /** A movie that shows the same picture this long does not play any more. */
        const val MOVIE_STILL_MS = 60_000L
        const val QUIET = 50.0
        const val BUSY = 90.0
        const val BLANK_MS = 30_000L
        const val BLANK_WORKING_MS = 60_000L
        const val BLANK_BUSY_MS = 100_000L
        const val NO_WINDOW_MS = 40_000L
        const val NO_WINDOW_BUSY_MS = 120_000L
        /** How long nothing must have worked before a missing window counts as idle. */
        const val SETTLED_MS = 10_000L
        const val IGNORING_MS = 60_000L
        const val IGNORING_BUSY_MS = 120_000L
        const val IGNORING_STORY_MS = 90_000L
        const val PRESENTING_FPS = 5f
        const val PRESENTING_MS = 5_000L
        const val INPUTS = 3
        const val LOCKED_MS = 60_000L
        const val LOCKED_CPU = 15.0
        /** Inputs closer than this are one attempt (a click and its key). */
        const val INPUT_GAP_MS = 3_000L
        /** Jitter of the time of the last picture change. */
        const val SAME_MS = 500L
    }
}

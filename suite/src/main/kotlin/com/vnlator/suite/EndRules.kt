package com.vnlator.suite

/** What the watchdog does, from how long the run's heartbeat has not moved. */
object Watch {
    enum class Action { NOTHING, START, END_AND_START }
    const val GONE_MS = 90_000L
    const val SILENT_MS = 5 * 60_000L

    fun decide(silentMs: Long, appAlive: Boolean) = when {
        !appAlive && silentMs > GONE_MS -> Action.START
        appAlive && silentMs > SILENT_MS -> Action.END_AND_START
        else -> Action.NOTHING
    }
}

/** When one start of a game is over. All times are of the game being watched, without pauses. */
object EndRules {
    // HangWatch ends most of these earlier; what is here holds when it cannot tell (load unknown), and must not
    // come before HangWatch's patience with a busy game.
    const val NO_WINDOW_MS = 130_000L
    const val NO_PICTURE_MS = 120_000L
    const val STILL_IDLE_MS = 90_000L
    const val STILL_MS = 240_000L
    const val DDRAW_MS = 30_000L
    private const val IDLE_CPU = 2.0

    data class Now(
        val activeMs: Long,
        /** Negative: not seen yet. */
        val windowAtMs: Long,
        val gone: Boolean,
        val finished: Boolean,
        /** Time since the picture last changed. */
        val stillMs: Long,
        /** Percent of one core; negative: unknown. */
        val cpu: Double,
        val limitMs: Long,
        val pictureSeen: Boolean,
        /** When a picture that was not one-coloured was last there; negative: never. */
        val pictureAtMs: Long,
        /** When DirectDraw was reported broken; negative: it was not. */
        val ddrawAtMs: Long,
        /** What CrashFacts, or else HangWatch, found. */
        val verdict: HangVerdict? = null,
        /** The game still presents frames. */
        val presenting: Boolean = false
    )

    /**
     * [hung]: the game itself stands. [stuck]: the game lives, the player found no way on. [crashed]: it crashed
     * or shows a fatal error, though its process may still be there.
     */
    data class End(val why: String, val hung: Boolean = false, val stuck: Boolean = false, val crashed: Boolean = false)

    fun decide(n: Now): End? {
        val window = n.windowAtMs >= 0
        n.verdict?.let {
            val crashed = it.kind == HangVerdict.Kind.CRASHED || it.kind == HangVerdict.Kind.ERROR_BOX
            // A finished test stays finished: only a crash says more than that.
            if (crashed || !n.finished) return End(it.why, hung = !crashed, crashed = crashed)
        }
        return when {
            n.gone -> End("the program ended")
            n.finished -> End("finished")
            !window && n.activeMs > NO_WINDOW_MS -> End("no window")
            n.ddrawAtMs >= 0 && n.pictureAtMs <= n.ddrawAtMs && n.activeMs - n.ddrawAtMs > DDRAW_MS ->
                End("DirectDraw does not work and no picture came")
            window && !n.presenting && n.stillMs > STILL_IDLE_MS && n.cpu >= 0 && n.cpu <= IDLE_CPU -> End("hung", hung = true)
            window && !n.pictureSeen && n.activeMs - n.windowAtMs > NO_PICTURE_MS -> End("no picture")
            window && n.stillMs > STILL_MS -> End("the test player did not get any further", stuck = true)
            window && n.activeMs - n.windowAtMs > n.limitMs -> End("time limit of ${n.limitMs / 60_000} minutes")
            else -> null
        }
    }
}

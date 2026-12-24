package com.vnlator.suite

/** What [HangWatch] looks at once per round. All times are of the game being watched: they stand still while paused. */
data class HangSample(val nowMs: Long, val windowSeen: Boolean, val stillMs: Long, val blank: Boolean, val cpu: Double,
                      val threads: ThreadLoad?, val stage: Stage, val lastInputMs: Long, val programs: Set<String>, val movie: Boolean)

/** [busiest]: percent of one core of the busiest thread. */
data class ThreadLoad(val busiest: Double, val name: String, val stuckSyscall: Boolean)

/** The start is over: [why] and [evidence] go into the report. */
data class HangVerdict(val why: String, val kind: Kind, val evidence: List<String>) {
    enum class Kind { CRASHED, HUNG, ERROR_BOX, STUCK_BLACK }
}

/** Stand-in without rules; [EndRules] still ends a start. */
class HangWatch {
    fun sample(s: HangSample): HangVerdict? = null
}

package com.vnlator.suite

/** Stand-in: finds nothing in the log. */
class CrashFacts {
    fun onLine(line: String) {}
    fun verdict(nowMs: Long): HangVerdict? = null
}

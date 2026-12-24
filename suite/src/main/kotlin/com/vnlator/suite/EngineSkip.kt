package com.vnlator.suite

/**
 * What is known to work in an engine (ids of core/VnEngine.kt). Only entries with a source or a lab run; an engine
 * that is not here gets the general behaviour (hold Ctrl, else click and Enter), which finds out by itself.
 */
data class EngineSkip(
    /** Holding Ctrl skips text (also unread text, as far as tested). */
    val ctrl: Boolean = true,
    /** Menu entries react to the pointer, so the hover probe finds them. */
    val hover: Boolean = true,
    /** A right click opens or closes the game's menu (never used to advance). */
    val rightClickMenu: Boolean = true
) {
    companion object {
        private val DEFAULT = EngineSkip()
        private val TABLE = mapOf<String, EngineSkip>()

        fun of(engine: String?) = TABLE[engine] ?: DEFAULT
    }
}

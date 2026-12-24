package com.vnlator.suite

import com.winlator.cmod.suite.HostButton
import com.winlator.cmod.suite.HostKey
import kotlin.math.ceil
import kotlin.math.hypot

/**
 * The owner's hand on the mouse while a test stands still: fingers on the game work like a touchpad, on-screen keys press
 * buttons and keys. No views and no clock of its own, so the rules are unit tested. Finger positions are screen pixels,
 * pointer positions fractions of the game picture. Everything held is released by [releaseAll] and [end].
 */
class ManualControl(
    private val clock: () -> Long,
    private val out: Out,
    /** A finger that moves less than this (pixels) is still a tap or a long press. */
    private val slop: Float = 24f
) {
    interface Out {
        /** Where the pointer is now, or null. */
        fun pointer(): Pair<Float, Float>?
        /** Width and height of the game picture on the screen in pixels, or null without a picture. */
        fun pictureSize(): Pair<Float, Float>?
        fun move(x: Float, y: Float)
        fun button(button: HostButton, down: Boolean)
        fun key(key: HostKey, down: Boolean)
    }

    /** Something that can be held down. */
    sealed interface Control {
        data class Keyboard(val key: HostKey) : Control
        data class Mouse(val button: HostButton) : Control
    }

    private class Finger(val startX: Float, val startY: Float) {
        var x = startX
        var y = startY
    }

    var active = false
        private set

    private val fingers = HashMap<Int, Finger>()
    private val holders = LinkedHashMap<Control, Int>()
    private val pressedAt = HashMap<Control, Long>()
    /** Released by the finger but kept down until this time, so that engines which poll once per frame see it. */
    private val releasing = LinkedHashMap<Control, Long>()
    private var lastTouch = 0L

    /** The finger that moves the pointer; -1 once it was lifted, so that another one does not make it jump. */
    private var primary = -1
    private var gestureStart = 0L
    private var mostFingers = 0
    private var moved = false
    private var dragging = false
    private var movedFromX = 0f
    private var movedFromY = 0f
    private var cursorX = .5f
    private var cursorY = .5f

    fun begin() {
        active = true
        lastTouch = clock()
        out.pointer()?.let { (x, y) -> cursorX = x; cursorY = y }
    }

    fun end() {
        releaseAll()
        active = false
    }

    /** Lifts every button and key and forgets the fingers; the hand stays on the mouse. */
    fun releaseAll() {
        fingers.clear()
        primary = -1
        dragging = false
        val down = holders.keys + releasing.keys
        holders.clear()
        releasing.clear()
        pressedAt.clear()
        down.forEach { send(it, false) }
    }

    /** The left button is held by a long press. */
    val isDragging get() = dragging

    fun isHeld(control: Control) = control in holders

    fun down(id: Int, x: Float, y: Float) {
        if (!active) return
        lastTouch = clock()
        if (fingers.isEmpty()) {
            primary = id
            gestureStart = lastTouch
            mostFingers = 0
            moved = false
            dragging = false
            movedFromX = x
            movedFromY = y
            // The game may have moved the pointer itself since the last gesture.
            out.pointer()?.let { (px, py) -> cursorX = px; cursorY = py }
        }
        fingers[id] = Finger(x, y)
        mostFingers = maxOf(mostFingers, fingers.size)
    }

    fun move(id: Int, x: Float, y: Float) {
        val finger = fingers[id] ?: return
        longPress()
        if (finger.x == x && finger.y == y) return
        lastTouch = clock()
        finger.x = x
        finger.y = y
        if (hypot(x - finger.startX, y - finger.startY) > slop) moved = true
        if (id != primary || !moved || (mostFingers > 1 && !dragging)) return
        val (width, height) = out.pictureSize() ?: return
        if (width <= 0 || height <= 0) return
        cursorX = (cursorX + (x - movedFromX) * SPEED / width).coerceIn(0f, 1f)
        cursorY = (cursorY + (y - movedFromY) * SPEED / height).coerceIn(0f, 1f)
        movedFromX = x
        movedFromY = y
        out.move(cursorX, cursorY)
    }

    fun up(id: Int) {
        if (!fingers.containsKey(id)) return
        longPress()
        fingers.remove(id)
        lastTouch = clock()
        if (id == primary) {
            primary = -1
            if (dragging) {
                dragging = false
                release(LEFT)
                return
            }
        }
        if (fingers.isNotEmpty() || moved || lastTouch - gestureStart >= LONG_PRESS_MS) return
        if (mostFingers == 1) click(LEFT) else if (mostFingers == 2) click(Control.Mouse(HostButton.RIGHT))
    }

    /** Android took the gesture away: nothing is clicked. */
    fun cancel() {
        fingers.clear()
        primary = -1
        lastTouch = clock()
        if (dragging) {
            dragging = false
            release(LEFT)
        }
    }

    fun press(control: Control) {
        if (!active) return
        lastTouch = clock()
        val count = holders[control] ?: 0
        if (count == 0) {
            if (releasing.remove(control) != null) send(control, false)
            pressedAt[control] = lastTouch
            send(control, true)
        }
        holders[control] = count + 1
    }

    fun release(control: Control) {
        val count = holders[control] ?: return
        lastTouch = clock()
        if (count > 1) {
            holders[control] = count - 1
            return
        }
        holders.remove(control)
        val due = (pressedAt.remove(control) ?: 0L) + MIN_HOLD_MS
        if (lastTouch >= due) send(control, false) else releasing[control] = due
    }

    private fun click(control: Control) {
        press(control)
        release(control)
    }

    /** Call every few tens of milliseconds: long presses and releases that wait. */
    fun tick() {
        if (!active) return
        longPress()
        val now = clock()
        val due = releasing.filterValues { now >= it }.keys.toList()
        due.forEach { releasing.remove(it); send(it, false) }
    }

    private fun longPress() {
        if (dragging || moved || mostFingers != 1 || primary !in fingers || clock() - gestureStart < LONG_PRESS_MS) return
        dragging = true
        press(LEFT)
    }

    private val touching get() = fingers.isNotEmpty() || holders.isNotEmpty()

    /** Seconds until control goes back to the test; it does not run down while something is touched. */
    fun secondsLeft(): Int =
        if (touching) (TIMEOUT_MS / 1000).toInt()
        else ceil((TIMEOUT_MS - (clock() - lastTouch)).coerceIn(0L, TIMEOUT_MS) / 1000.0).toInt()

    fun expired() = active && !touching && clock() - lastTouch >= TIMEOUT_MS

    private fun send(control: Control, down: Boolean) = when (control) {
        is Control.Keyboard -> out.key(control.key, down)
        is Control.Mouse -> out.button(control.button, down)
    }

    companion object {
        const val TIMEOUT_MS = 60_000L
        const val LONG_PRESS_MS = 450L
        const val MIN_HOLD_MS = 100L
        /** Picture pixels per finger pixel: a little faster than the finger, so one swipe crosses most of the picture. */
        const val SPEED = 1.25f
        private val LEFT = Control.Mouse(HostButton.LEFT)
    }
}

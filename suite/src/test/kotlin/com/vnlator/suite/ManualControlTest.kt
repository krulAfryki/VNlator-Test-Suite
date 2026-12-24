package com.vnlator.suite

import com.winlator.cmod.suite.HostButton
import com.winlator.cmod.suite.HostKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualControlTest {
    private var now = 1000L
    private val log = ArrayList<String>()
    private var at: Pair<Float, Float>? = .5f to .5f
    private var size: Pair<Float, Float>? = 1000f to 500f
    private var moved: Pair<Float, Float>? = null

    private val manual = ManualControl({ now }, object : ManualControl.Out {
        override fun pointer() = at
        override fun pictureSize() = size
        override fun move(x: Float, y: Float) { moved = x to y; at = x to y; log.add("move") }
        override fun button(button: HostButton, down: Boolean) { log.add("${button.name.lowercase()} ${if (down) "down" else "up"}") }
        override fun key(key: HostKey, down: Boolean) { log.add("${key.name.lowercase()} ${if (down) "down" else "up"}") }
    }, slop = 20f).apply { begin() }

    private fun pass(ms: Long) { now += ms; manual.tick() }

    @Test fun aTapIsALeftClickThatIsHeldLongEnoughToBeSeen() {
        manual.down(0, 300f, 300f)
        pass(60)
        manual.move(0, 305f, 303f) // a finger is never quite still
        manual.up(0)
        assertEquals(listOf("left down"), log)
        pass(ManualControl.MIN_HOLD_MS - 1)
        assertEquals(listOf("left down"), log)
        pass(1)
        assertEquals(listOf("left down", "left up"), log)
    }

    @Test fun aDragMovesThePointerRelativelyAndDoesNotClick() {
        at = .2f to .4f
        manual.down(0, 800f, 400f) // far from the pointer: it must not jump there
        manual.move(0, 810f, 400f)
        assertTrue(log.isEmpty())
        manual.move(0, 880f, 440f)
        manual.up(0)
        pass(500)
        assertEquals(listOf("move"), log)
        assertEquals(.2f + 80 * ManualControl.SPEED / 1000, moved!!.first, 1e-4f)
        assertEquals(.4f + 40 * ManualControl.SPEED / 500, moved!!.second, 1e-4f)
    }

    @Test fun thePointerStaysInThePicture() {
        manual.down(0, 0f, 0f)
        manual.move(0, 5000f, -5000f)
        assertEquals(1f to 0f, moved)
    }

    @Test fun aGestureStartsWhereTheGameHasThePointerNow() {
        manual.down(0, 100f, 100f); manual.move(0, 200f, 100f); manual.up(0)
        at = .1f to .1f // the game warped it
        manual.down(1, 100f, 100f); manual.move(1, 140f, 100f)
        assertEquals(.15f, moved!!.first, 1e-4f)
    }

    @Test fun twoFingersTapIsARightClick() {
        manual.down(0, 300f, 300f)
        pass(30)
        manual.down(1, 500f, 300f)
        pass(40)
        manual.up(1)
        manual.up(0)
        pass(200)
        assertEquals(listOf("right down", "right up"), log)
    }

    @Test fun twoFingersThatMoveDoNothing() {
        manual.down(0, 300f, 300f)
        manual.down(1, 500f, 300f)
        manual.move(0, 300f, 400f)
        manual.move(1, 500f, 400f)
        manual.up(0); manual.up(1)
        pass(200)
        assertTrue(log.isEmpty())
    }

    @Test fun threeFingersDoNothing() {
        repeat(3) { manual.down(it, 100f * it, 0f) }
        repeat(3) { manual.up(it) }
        pass(200)
        assertTrue(log.isEmpty())
    }

    @Test fun aLongPressDragsWithTheButtonHeld() {
        manual.down(0, 300f, 300f)
        pass(ManualControl.LONG_PRESS_MS)
        assertEquals(listOf("left down"), log)
        assertTrue(manual.isDragging)
        manual.move(0, 400f, 300f)
        pass(2000)
        manual.up(0)
        pass(200)
        assertEquals(listOf("left down", "move", "left up"), log)
    }

    @Test fun aLongPressIsSeenEvenWithoutATick() {
        manual.down(0, 300f, 300f)
        now += ManualControl.LONG_PRESS_MS + 50
        manual.up(0)
        pass(200)
        assertEquals(listOf("left down", "left up"), log)
    }

    @Test fun aSlowDragIsNoLongPress() {
        manual.down(0, 300f, 300f)
        pass(50)
        manual.move(0, 340f, 300f)
        pass(1000)
        manual.up(0)
        assertEquals(listOf("move"), log)
    }

    @Test fun liftingTheFirstFingerDoesNotLetTheSecondOneMakeThePointerJump() {
        manual.down(0, 100f, 100f)
        manual.move(0, 200f, 100f)
        manual.down(1, 900f, 100f)
        manual.up(0)
        manual.move(1, 600f, 100f)
        manual.up(1)
        pass(200)
        assertEquals(listOf("move"), log)
    }

    @Test fun aCancelledGestureReleasesAndClicksNothing() {
        manual.down(0, 300f, 300f)
        manual.cancel()
        pass(200)
        assertTrue(log.isEmpty())
        manual.down(0, 300f, 300f)
        pass(600)
        manual.cancel()
        pass(200)
        assertEquals(listOf("left down", "left up"), log)
    }

    @Test fun aHeldKeyStaysDownWhileTheFingerIsOnIt() {
        val ctrl = ManualControl.Control.Keyboard(HostKey.CTRL)
        manual.press(ctrl)
        pass(5000)
        assertTrue(manual.isHeld(ctrl))
        assertEquals(listOf("ctrl down"), log)
        manual.release(ctrl)
        assertEquals(listOf("ctrl down", "ctrl up"), log)
    }

    @Test fun twoQuickPressesAreTwoPresses() {
        val enter = ManualControl.Control.Keyboard(HostKey.ENTER)
        manual.press(enter); manual.release(enter)
        pass(20)
        manual.press(enter); manual.release(enter)
        pass(200)
        assertEquals(listOf("enter down", "enter up", "enter down", "enter up"), log)
    }

    @Test fun endReleasesEverythingAndIgnoresWhatComesAfter() {
        manual.press(ManualControl.Control.Keyboard(HostKey.CTRL))
        manual.press(ManualControl.Control.Mouse(HostButton.RIGHT))
        manual.down(0, 0f, 0f)
        pass(600) // drag: left held
        manual.down(1, 0f, 0f)
        manual.end()
        assertEquals(3, log.count { it.endsWith("down") })
        assertEquals(3, log.count { it.endsWith("up") })
        val before = log.size
        manual.down(0, 0f, 0f); manual.move(0, 500f, 0f); manual.up(0)
        manual.press(ManualControl.Control.Keyboard(HostKey.ENTER))
        manual.release(ManualControl.Control.Keyboard(HostKey.CTRL))
        manual.end()
        pass(1000)
        assertEquals(before, log.size)
        assertFalse(manual.expired())
    }

    @Test fun aClickThatIsStillHeldIsReleasedByEnd() {
        manual.down(0, 0f, 0f); manual.up(0)
        manual.end()
        assertEquals(listOf("left down", "left up"), log)
    }

    @Test fun controlGoesBackAMinuteAfterTheLastTouch() {
        assertEquals(60, manual.secondsLeft())
        pass(30_000)
        assertEquals(30, manual.secondsLeft())
        manual.down(0, 0f, 0f); manual.up(0)
        assertEquals(60, manual.secondsLeft())
        pass(59_999)
        assertFalse(manual.expired())
        assertEquals(1, manual.secondsLeft())
        pass(1)
        assertTrue(manual.expired())
    }

    @Test fun theClockDoesNotRunWhileSomethingIsHeld() {
        manual.press(ManualControl.Control.Keyboard(HostKey.CTRL))
        pass(120_000)
        assertFalse(manual.expired())
        assertEquals(60, manual.secondsLeft())
        manual.release(ManualControl.Control.Keyboard(HostKey.CTRL))
        pass(60_000)
        assertTrue(manual.expired())
    }

    @Test fun withoutAPictureADragDoesNothing() {
        size = null
        manual.down(0, 0f, 0f); manual.move(0, 300f, 0f); manual.up(0)
        pass(200)
        assertTrue(log.isEmpty())
    }
}

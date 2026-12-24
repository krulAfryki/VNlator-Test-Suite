package com.vnlator.suite

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.winlator.cmod.suite.HostButton
import com.winlator.cmod.suite.HostGame
import com.winlator.cmod.suite.HostKey
import com.winlator.cmod.suite.HostProcess
import com.winlator.cmod.suite.RunningGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/** With VN_SHOTS=<dir> the HUD is also drawn to PNG files over a made-up game picture. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class, qualifiers = "w800dp-h360dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SessionHudTest {
    class Host : AppCompatActivity() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_NoActionBar)
            super.onCreate(savedInstanceState)
            setContentView(GamePicture(this))
        }
    }

    /** A title screen as a visual novel might have it. */
    class GamePicture(context: android.content.Context) : View(context) {
        override fun onDraw(canvas: Canvas) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            canvas.drawColor(0xFF9FC4E8.toInt())
            paint.color = 0xFF4E7A55.toInt()
            canvas.drawRect(0f, height * .72f, width.toFloat(), height.toFloat(), paint)
            paint.color = 0xFFE8B4C4.toInt()
            canvas.drawCircle(width * .32f, height * .5f, height * .28f, paint)
            paint.color = Color.WHITE
            paint.textSize = height * .1f
            canvas.drawText("Sample Story", width * .52f, height * .3f, paint)
            paint.textSize = height * .06f
            listOf("New game", "Load", "Config", "Exit").forEachIndexed { i, name ->
                canvas.drawText(name, width * .66f, height * (.5f + .11f * i), paint)
            }
        }
    }

    private val calls = ArrayList<String>()
    private val input = ArrayList<String>()
    private var pointerAt: Pair<Float, Float>? = .74f to .66f
    private lateinit var activity: Host
    private lateinit var hud: SessionHud

    private val game = object : RunningGame {
        override val activity: AppCompatActivity get() = this@SessionHudTest.activity
        override val game: HostGame get() = error("not used")
        override val windowSeen = true
        override val watchable = true
        override val exitCode: Int? = null
        override fun picture(width: Int): Bitmap? = null
        override fun movePointer(x: Float, y: Float): Boolean { pointerAt = x to y; input.add("move"); return true }
        override fun pointer() = pointerAt
        // The picture fills the screen.
        override fun toScreen(x: Float, y: Float) = x * 1600 to y * 720
        override fun fromScreen(rawX: Float, rawY: Float) = rawX / 1600 to rawY / 720
        override fun button(button: HostButton, down: Boolean) { input.add("${button.name} $down") }
        override fun key(key: HostKey, down: Boolean) { input.add("${key.name} $down") }
        override fun programs() = emptyList<HostProcess>()
        override fun allPrograms() = emptyList<HostProcess>()
        override fun runHelper(exe: File, args: List<String>) {}
        override fun onLog(listener: (String) -> Unit) {}
        override fun log(line: String) {}
        override fun fps() = -1f
        override fun end() {}
    }

    private val state = HudState(2, 5, "Sample Story ~a very long subtitle for the panel~", 94, Stage.TITLE,
        "clicking \"New game\" to start the story", 37.4, 59.6f, 12, "", "op.wmv (WMV3 1280x720)", .72f to .50f,
        listOf(HudBox(.515f, .21f, .80f, .32f, "Sample Story", false), HudBox(.655f, .455f, .79f, .515f, "New game", true),
            HudBox(.655f, .565f, .72f, .625f, "Load", false), HudBox(.655f, .675f, .74f, .735f, "Config", false),
            HudBox(.655f, .785f, .71f, .845f, "Exit", false)),
        "0154:fixme:quartz:FilterGraph2_AddSourceFilter a long line of the log that does not fit in one row of the panel at all",
        HudState.Mode.AUTO)

    @Before fun open() {
        activity = Robolectric.buildActivity(Host::class.java).setup().visible().get()
        activity.getSharedPreferences("suite_hud", 0).edit().clear().commit()
        hud = SessionHud(activity, game, object : HudActions {
            override fun stop() { calls.add("stop") }
            override fun skipGame() { calls.add("skip") }
            override fun pause(on: Boolean) { calls.add("pause $on") }
            override fun manual(on: Boolean) { calls.add("manual $on") }
        })
        activity.addContentView(hud.view, hud.view.layoutParams)
        hud.update(state)
        idle(100)
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun texts(view: View = hud.view): List<TextView> =
        if (view is ViewGroup) (0 until view.childCount).flatMap { texts(view.getChildAt(it)) } else listOfNotNull(view as? TextView)

    private fun find(label: String) = texts().first { it.text.toString().startsWith(label) && it.isShown }
    private fun shown(label: String) = texts().any { it.text.toString().contains(label) && it.isShown }

    private fun center(view: View): Pair<Float, Float> {
        val at = IntArray(2).also { view.getLocationOnScreen(it) }
        return at[0] + view.width / 2f to at[1] + view.height / 2f
    }

    /** As the activity does it: the suite first, then the views. */
    private fun send(action: Int, vararg at: Pair<Float, Float>, ids: IntArray = IntArray(at.size) { it }, index: Int = 0): Boolean {
        val properties = Array(at.size) { MotionEvent.PointerProperties().apply { id = ids[it] } }
        val coords = Array(at.size) { MotionEvent.PointerCoords().apply { x = at[it].first; y = at[it].second } }
        val event = MotionEvent.obtain(0, 0, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), at.size, properties,
            coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        val taken = hud.handleTouch(event)
        if (!taken) activity.window.decorView.dispatchTouchEvent(event)
        event.recycle()
        return taken
    }

    private fun tap(view: View) {
        val at = center(view)
        assertFalse("a button of the HUD was taken from the views", send(MotionEvent.ACTION_DOWN, at))
        send(MotionEvent.ACTION_UP, at)
        idle(50)
    }

    private fun shot(name: String) {
        val dir = System.getProperty("vn.shots") ?: System.getenv("VN_SHOTS") ?: return
        idle(50)
        val view = activity.window.decorView
        val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        File(dir, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun aTouchOnTheGameOfARunningTestIsSwallowedAndExplained() {
        shot("folded")
        assertTrue(send(MotionEvent.ACTION_DOWN, 800f to 400f))
        assertTrue(send(MotionEvent.ACTION_UP, 800f to 400f))
        idle(200)
        assertTrue(shown("Tap Mouse to take over"))
        shot("hint")
        assertTrue(input.isEmpty())
        assertTrue(calls.isEmpty())
        idle(3000)
        assertFalse(shown("Tap Mouse to take over"))
    }

    @Test fun theBarTextFoldsThePanelOut() {
        assertFalse(shown("Stage:"))
        tap(find("Game 2/5"))
        assertTrue(shown("Stage: Title menu"))
        assertTrue(shown("Texts read: 5"))
        assertTrue(shown("No change for 12 s"))
        shot("unfolded")
        tap(find("Show what it sees"))
        assertTrue(shown("Show what it sees: off"))
        shot("unfolded-overlay-off")
        tap(find("Game 2/5"))
        assertFalse(shown("Stage:"))
    }

    @Test fun stopAndNextNeedASecondTap() {
        tap(find("Stop"))
        assertTrue(calls.isEmpty())
        shot("confirm")
        idle(3300)
        assertTrue(shown("Stop"))
        tap(find("Stop"))
        assertTrue(calls.isEmpty())
        tap(find("Stop all?"))
        assertEquals(listOf("stop"), calls)
        tap(find("Next game"))
        tap(find("Skip it?"))
        assertEquals(listOf("stop", "skip"), calls)
    }

    @Test fun manualControlMovesClicksAndHoldsAndReleases() {
        tap(find("Mouse"))
        assertEquals(listOf("manual true"), calls)
        assertTrue(shown("You have the mouse"))
        shot("manual")
        val ctrl = center(find("Ctrl"))
        // Ctrl held by one finger while another one drags.
        assertTrue(send(MotionEvent.ACTION_DOWN, ctrl))
        send(MotionEvent.ACTION_POINTER_DOWN, ctrl, 500f to 400f, index = 1)
        send(MotionEvent.ACTION_MOVE, ctrl, 600f to 400f)
        shot("manual-held")
        assertEquals(listOf("CTRL true", "move"), input)
        send(MotionEvent.ACTION_POINTER_UP, ctrl, 600f to 400f, index = 1)
        send(MotionEvent.ACTION_UP, ctrl)
        idle(200)
        assertEquals("CTRL false", input.last())
        input.clear()
        // A tap on the game is a click.
        send(MotionEvent.ACTION_DOWN, 800f to 400f)
        send(MotionEvent.ACTION_UP, 800f to 400f)
        idle(200)
        assertEquals(listOf("LEFT true", "LEFT false"), input)
        tap(find("Go on"))
        assertEquals(listOf("manual true", "manual false"), calls)
        assertFalse(shown("Ctrl"))
    }

    @Test fun controlGoesBackAfterAMinute() {
        tap(find("Mouse"))
        idle(30_000)
        assertTrue(shown("test goes on in 30 s"))
        idle(31_000)
        assertEquals(listOf("manual true", "manual false"), calls)
        assertTrue(shown("Game 2/5"))
    }

    @Test fun pauseAndDisposeReleaseWhatIsHeld() {
        tap(find("Mouse"))
        val ctrl = center(find("Ctrl"))
        send(MotionEvent.ACTION_DOWN, ctrl)
        idle(2000)
        hud.update(state.copy(mode = HudState.Mode.PAUSED)) // Back was pressed
        idle(50)
        assertEquals(listOf("CTRL true", "CTRL false"), input)
        assertTrue(shown("Paused"))
        send(MotionEvent.ACTION_UP, ctrl)
        input.clear()
        tap(find("Mouse"))
        send(MotionEvent.ACTION_DOWN, center(find("Enter")))
        hud.dispose()
        assertEquals(listOf("ENTER true", "ENTER false"), input)
        assertEquals(null, hud.view.parent)
    }

    @Test fun anUpdateThatWasOnItsWayDoesNotTakeTheMouseBack() {
        tap(find("Mouse"))
        hud.update(state)
        idle(50)
        assertTrue(shown("You have the mouse"))
        tap(find("Pause"))
        assertEquals(listOf("manual true", "manual false", "pause true"), calls)
        hud.update(state)
        idle(50)
        assertTrue(shown("Resume"))
        tap(find("Resume"))
        assertEquals("pause false", calls.last())
    }
}

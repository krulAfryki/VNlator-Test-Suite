package com.vnlator.suite

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.winlator.cmod.suite.HostButton
import com.winlator.cmod.suite.HostKey
import com.winlator.cmod.suite.RunningGame
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

/** What the buttons of the HUD ask of the session. Called on the UI thread. */
interface HudActions {
    fun stop()
    fun skipGame()
    fun pause(on: Boolean)
    /** On: the player and all clocks stand still until it is off again. */
    fun manual(on: Boolean)
}

/** What the suite is doing now. [target] and [boxes] are fractions of the game picture; [cpu], [fps]: -1 when unknown. */
data class HudState(val game: Int, val games: Int, val name: String, val seconds: Int, val stage: Stage, val doing: String,
                    val cpu: Double, val fps: Float, val stillSeconds: Int, val hang: String, val movie: String,
                    val target: Pair<Float, Float>?, val boxes: List<HudBox>, val lastLog: String, val mode: Mode) {
    enum class Mode { AUTO, PAUSED, MANUAL }
}

/** A piece of text the reader saw. */
data class HudBox(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String, val chosen: Boolean)

private object HudTexts {
    const val PAUSE = "Pause"
    const val RESUME = "Resume"
    const val MOUSE = "Mouse"
    const val GO_ON = "Go on"
    const val NEXT = "Next game"
    const val STOP = "Stop"
    const val NEXT_SURE = "Skip it?"
    const val STOP_SURE = "Stop all?"
    const val PAUSED = "Paused"
    const val TAKE_OVER = "The test is playing. Tap Mouse to take over."
    const val TAKE_OVER_PAUSED = "The test is paused. Tap Mouse to take over."
    const val SHOW_SEEN = "Show what it sees"
    const val ON = "on"
    const val OFF = "off"
    const val AIM = "aim"
    const val POINTER = "pointer"
    const val LEFT_CLICK = "L click"
    const val RIGHT_CLICK = "R click"
    fun game(n: Int, of: Int) = "Game $n/$of"
    fun yours(seconds: Int) = "You have the mouse · test goes on in $seconds s"
    fun stage(stage: Stage) = when (stage) {
        Stage.STARTING -> "Starting"
        Stage.INTRO -> "Intro"
        Stage.TITLE -> "Title menu"
        Stage.STORY -> "Story"
        Stage.FINISHED -> "Finished"
    }
}

/**
 * The diagnostic overlay of a running test: a bar at the top, a panel that folds out of it, outlines around the texts the
 * reader saw with the point the suite aims at and the pointer as the X server has it, and manual mouse control.
 * Add [view] over the whole activity; give every touch to [handleTouch] first. Plain views drawn in code: the suite has
 * no resources.
 */
class SessionHud(private val activity: AppCompatActivity, private val game: RunningGame, private val actions: HudActions) {
    private val density = activity.resources.displayMetrics.density
    private fun px(dp: Int) = (dp * density).roundToInt()
    private val main = Handler(Looper.getMainLooper())
    private val prefs = activity.getSharedPreferences("suite_hud", Context.MODE_PRIVATE)

    @Volatile private var pending: HudState? = null
    @Volatile private var disposed = false
    private var state: HudState? = null
    private var mode = HudState.Mode.AUTO
    private var modeBeforeManual = HudState.Mode.AUTO
    /** Updates that were on their way when a button was tapped still carry the old mode. */
    private var modeSetAt = -MODE_GRACE_MS
    private var pointer: Pair<Float, Float>? = null
    private var pointerReadAt = -1000L
    private var panelOpen = false
    private var showSeen = prefs.getBoolean(SHOW_SEEN_PREF, true)
    private var hintUntil = 0L
    private var shownSeconds = -1

    private val manual = ManualControl({ SystemClock.elapsedRealtime() }, object : ManualControl.Out {
        override fun pointer() = game.pointer()
        override fun pictureSize(): Pair<Float, Float>? {
            val a = game.toScreen(0f, 0f) ?: return null
            val b = game.toScreen(1f, 1f) ?: return null
            return b.first - a.first to b.second - a.second
        }
        override fun move(x: Float, y: Float) {
            if (game.movePointer(x, y)) pointer = x to y
            overlay.invalidate()
        }
        override fun button(button: HostButton, down: Boolean) = game.button(button, down)
        override fun key(key: HostKey, down: Boolean) = game.key(key, down)
    }, 8 * density)

    private val overlay = Overlay(activity)
    private val summary = label(12f).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(px(10), 0, px(8), 0)
        gravity = Gravity.CENTER_VERTICAL
        minHeight = px(32)
        setOnClickListener { panelOpen = !panelOpen; render() }
    }
    private val pauseButton = button(HudTexts.PAUSE) { togglePause() }
    private val mouseButton = button(HudTexts.MOUSE) { if (mode == HudState.Mode.MANUAL) endManual() else startManual() }
    private val nextButton = ConfirmButton(HudTexts.NEXT, HudTexts.NEXT_SURE, Color.WHITE) { actions.skipGame() }
    private val stopButton = ConfirmButton(HudTexts.STOP, HudTexts.STOP_SURE, STOP_COLOR) { actions.stop() }
    private val bar = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = panelBackground()
        setPadding(px(2), px(2), px(2), px(2))
        isClickable = true
        addView(summary)
        for (button in listOf(pauseButton, mouseButton, nextButton.view, stopButton.view))
            addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(32)).apply { leftMargin = px(4) })
    }

    private val details = label(11f).apply { setLineSpacing(0f, 1.05f) }
    private val logLine = label(10f).apply {
        setTextColor(0xFFB0BEC5.toInt())
        typeface = Typeface.MONOSPACE
        maxLines = 3
        ellipsize = TextUtils.TruncateAt.END
    }
    private val seenToggle = button("") {
        showSeen = !showSeen
        prefs.edit().putBoolean(SHOW_SEEN_PREF, showSeen).apply()
        render()
    }
    private val panel = ScrollView(activity).apply {
        background = panelBackground()
        isClickable = true
        visibility = View.GONE
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(8), px(6), px(8), px(6))
            addView(details)
            addView(logLine)
            addView(seenToggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(30)).apply { topMargin = px(6) })
        })
    }

    private val hint = label(12f).apply {
        background = panelBackground()
        setPadding(px(12), px(6), px(12), px(6))
        visibility = View.GONE
    }

    private val keys = LinkedHashMap<ManualControl.Control, TextView>()
    /** Keys a finger is on, by pointer id. */
    private val keyFingers = HashMap<Int, ManualControl.Control>()
    private val keyPad = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        val rows = listOf(
            listOf(HudTexts.LEFT_CLICK to ManualControl.Control.Mouse(HostButton.LEFT),
                HudTexts.RIGHT_CLICK to ManualControl.Control.Mouse(HostButton.RIGHT)),
            listOf("Ctrl" to ManualControl.Control.Keyboard(HostKey.CTRL), "Space" to ManualControl.Control.Keyboard(HostKey.SPACE)),
            listOf("Esc" to ManualControl.Control.Keyboard(HostKey.ESCAPE), "Enter" to ManualControl.Control.Keyboard(HostKey.ENTER)))
        for (row in rows) addView(LinearLayout(activity).apply {
            for ((name, control) in row) {
                val key = label(12f).apply { text = name; gravity = Gravity.CENTER; background = keyBackground(false) }
                keys[control] = key
                addView(key, LinearLayout.LayoutParams(px(64), px(42)).apply { setMargins(px(3), px(3), px(3), px(3)) })
            }
        })
    }

    /** Takes every touch that reaches it, so that a second finger on the HUD never falls through to the game. */
    private val root = object : FrameLayout(activity) {
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent) = true

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            main.removeCallbacks(ticker)
            main.post(ticker)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            releaseHeld()
            main.removeCallbacks(ticker)
        }

        // The app went to the background or something covers it: no key stays down in the game.
        override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
            super.onWindowFocusChanged(hasWindowFocus)
            if (!hasWindowFocus) releaseHeld()
        }
    }

    val view: View = root

    private enum class Gesture { VIEWS, SWALLOWED, MANUAL }
    private var gesture = Gesture.SWALLOWED

    private val ticker = object : Runnable {
        override fun run() {
            if (disposed) return
            tick()
            main.postDelayed(this, if (mode == HudState.Mode.MANUAL) 30L else 200L)
        }
    }

    init {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        root.layoutParams = ViewGroup.LayoutParams(match, match)
        root.addView(keyPad, FrameLayout.LayoutParams(wrap, wrap, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(0, 0, px(8), px(8))
        })
        // Over the keys, so that the pointer stays visible there; it takes no touches.
        root.addView(overlay, FrameLayout.LayoutParams(match, match))
        root.addView(panel, FrameLayout.LayoutParams(px(PANEL_DP), wrap, Gravity.TOP or Gravity.START).apply {
            setMargins(px(6), px(44), 0, px(6))
        })
        root.addView(bar, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(4) })
        root.addView(hint, FrameLayout.LayoutParams(wrap, wrap, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(46) })
        // What the text may take: the screen less the four buttons. A fixed width, so that the buttons do not move
        // every time the text changes.
        summary.layoutParams = summary.layoutParams.apply {
            width = (activity.resources.displayMetrics.widthPixels - px(BUTTONS_DP)).coerceIn(px(160), px(440))
        }
        render()
    }

    /** Any thread. */
    fun update(s: HudState) {
        pending = s
        main.post {
            val next = pending ?: return@post
            pending = null
            if (disposed) return@post
            state = next
            follow(next.mode)
            render()
        }
    }

    /** True when the game must not get the touch. Touches for the HUD's own buttons are left to the views. */
    fun handleTouch(e: MotionEvent): Boolean {
        if (disposed || !root.isAttachedToWindow) return false
        val index = e.actionIndex
        // Raw positions of the other pointers: their offset to the first one is the same in both systems.
        val dx = e.rawX - e.getX(0)
        val dy = e.rawY - e.getY(0)
        fun x(i: Int) = e.getX(i) + dx
        fun y(i: Int) = e.getY(i) + dy
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture = when {
                    onHud(x(0), y(0)) -> Gesture.VIEWS
                    mode == HudState.Mode.MANUAL -> Gesture.MANUAL
                    else -> Gesture.SWALLOWED
                }
                if (gesture == Gesture.SWALLOWED) {
                    hintUntil = SystemClock.elapsedRealtime() + HINT_MS
                    render()
                }
                if (gesture == Gesture.MANUAL) fingerDown(e.getPointerId(0), x(0), y(0))
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (gesture == Gesture.MANUAL && !onHud(x(index), y(index)))
                fingerDown(e.getPointerId(index), x(index), y(index))
            MotionEvent.ACTION_MOVE -> if (gesture == Gesture.MANUAL) for (i in 0 until e.pointerCount) {
                if (e.getPointerId(i) !in keyFingers) manual.move(e.getPointerId(i), x(i), y(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (gesture == Gesture.MANUAL) {
                val id = e.getPointerId(index)
                val key = keyFingers.remove(id)
                if (key != null) manual.release(key) else manual.up(id)
                showKeys()
            }
            MotionEvent.ACTION_CANCEL -> if (gesture == Gesture.MANUAL) {
                keyFingers.values.forEach { manual.release(it) }
                keyFingers.clear()
                manual.cancel()
                showKeys()
            }
        }
        return gesture != Gesture.VIEWS
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        releaseHeld()
        manual.end()
        main.removeCallbacksAndMessages(null)
        (root.parent as? ViewGroup)?.removeView(root)
    }

    private fun fingerDown(id: Int, x: Float, y: Float) {
        val key = keys.entries.firstOrNull { contains(it.value, x, y) }?.key
        if (key != null) {
            keyFingers[id] = key
            manual.press(key)
            showKeys()
        } else manual.down(id, x, y)
    }

    private fun onHud(x: Float, y: Float) = contains(bar, x, y) || contains(panel, x, y)

    private fun contains(view: View, x: Float, y: Float): Boolean {
        if (!view.isShown) return false
        val at = IntArray(2).also { view.getLocationOnScreen(it) }
        return x >= at[0] && x < at[0] + view.width && y >= at[1] && y < at[1] + view.height
    }

    private fun releaseHeld() {
        keyFingers.clear()
        manual.releaseAll()
        showKeys()
    }

    private fun togglePause() {
        val pause = mode != HudState.Mode.PAUSED
        if (mode == HudState.Mode.MANUAL) endManual()
        setMode(if (pause) HudState.Mode.PAUSED else HudState.Mode.AUTO)
        actions.pause(pause)
        render()
    }

    private fun startManual() {
        modeBeforeManual = mode
        // First stop the player, then take the mouse.
        actions.manual(true)
        setMode(HudState.Mode.MANUAL)
        manual.begin()
        pointer = game.pointer()
        hintUntil = 0
        main.removeCallbacks(ticker)
        main.post(ticker)
        render()
    }

    /** [tell]: false when the session ended it itself. */
    private fun endManual(tell: Boolean = true) {
        keyFingers.clear()
        manual.end()
        showKeys()
        setMode(modeBeforeManual)
        if (tell) actions.manual(false)
        render()
    }

    private fun setMode(next: HudState.Mode) {
        mode = next
        modeSetAt = SystemClock.elapsedRealtime()
    }

    private fun follow(wanted: HudState.Mode) {
        if (wanted == mode || SystemClock.elapsedRealtime() - modeSetAt < MODE_GRACE_MS) return
        if (mode == HudState.Mode.MANUAL) {
            endManual(tell = false)
            mode = wanted
        } else if (wanted != HudState.Mode.MANUAL) mode = wanted // only the button hands over the mouse
    }

    private fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (mode == HudState.Mode.MANUAL) {
            manual.tick()
            if (manual.expired()) endManual()
            else if (manual.secondsLeft() != shownSeconds) render()
        }
        if (hint.visibility == View.VISIBLE && now >= hintUntil) hint.visibility = View.GONE
        nextButton.tick(now)
        stopButton.tick(now)
        if ((showSeen || panelOpen) && now - pointerReadAt >= 200) {
            pointerReadAt = now
            val next = game.pointer()
            if (next != pointer) {
                pointer = next
                overlay.invalidate()
                if (panel.visibility == View.VISIBLE) render()
            }
        }
    }

    private fun render() {
        val s = state
        val yours = mode == HudState.Mode.MANUAL
        shownSeconds = if (yours) manual.secondsLeft() else -1
        summary.text = when {
            yours -> HudTexts.yours(shownSeconds)
            s == null -> ""
            else -> listOfNotNull(HudTexts.PAUSED.takeIf { mode == HudState.Mode.PAUSED }, HudTexts.game(s.game, s.games),
                clock(s.seconds), HudTexts.stage(s.stage), s.doing.takeIf { it.isNotBlank() }).joinToString(" · ")
        }
        summary.setTextColor(if (yours) MANUAL_COLOR else Color.WHITE)
        pauseButton.text = if (mode == HudState.Mode.PAUSED) HudTexts.RESUME else HudTexts.PAUSE
        mouseButton.text = if (yours) HudTexts.GO_ON else HudTexts.MOUSE
        mouseButton.setTextColor(if (yours) MANUAL_COLOR else Color.WHITE)
        keyPad.visibility = if (yours) View.VISIBLE else View.GONE
        hint.text = if (mode == HudState.Mode.PAUSED) HudTexts.TAKE_OVER_PAUSED else HudTexts.TAKE_OVER
        hint.visibility = if (!yours && SystemClock.elapsedRealtime() < hintUntil) View.VISIBLE else View.GONE
        panel.visibility = if (panelOpen && s != null) View.VISIBLE else View.GONE
        if (s != null && panelOpen) {
            details.text = listOf(
                s.name,
                "Stage: ${HudTexts.stage(s.stage)}",
                "Doing: ${s.doing.ifBlank { "—" }}",
                "Aim: ${place(s.target)}",
                "Pointer: ${place(pointer)}",
                "CPU: ${if (s.cpu < 0) "—" else "${s.cpu.roundToInt()} %"}  ·  FPS: ${if (s.fps < 0) "—" else String.format(Locale.ROOT, "%.0f", s.fps)}",
                "No change for ${s.stillSeconds} s",
                "Hang: ${s.hang.ifBlank { "no sign" }}",
                "Movie: ${s.movie.ifBlank { "none" }}",
                "Texts read: ${s.boxes.size}").joinToString("\n")
            logLine.text = s.lastLog
            logLine.visibility = if (s.lastLog.isBlank()) View.GONE else View.VISIBLE
        }
        seenToggle.text = "${HudTexts.SHOW_SEEN}: ${if (showSeen) HudTexts.ON else HudTexts.OFF}"
        overlay.invalidate()
    }

    private fun showKeys() {
        for ((control, key) in keys) key.background = keyBackground(manual.isHeld(control))
    }

    private fun clock(seconds: Int) = String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)

    private fun place(at: Pair<Float, Float>?) =
        if (at == null) "—" else "${(at.first * 100).roundToInt()} %, ${(at.second * 100).roundToInt()} %"

    private fun label(size: Float) = TextView(activity).apply {
        textSize = size
        setTextColor(Color.WHITE)
        includeFontPadding = false
    }

    private fun button(name: String, click: () -> Unit) = label(12f).apply {
        text = name
        gravity = Gravity.CENTER
        minWidth = px(56)
        setPadding(px(10), 0, px(10), 0)
        maxLines = 1
        background = GradientDrawable().apply { setColor(0x30FFFFFF); cornerRadius = px(6).toFloat() }
        setOnClickListener { click() }
    }

    private fun panelBackground() = GradientDrawable().apply { setColor(0xC8101418.toInt()); cornerRadius = px(8).toFloat() }

    private fun keyBackground(held: Boolean) = GradientDrawable().apply {
        setColor(if (held) 0xD0FFB300.toInt() else 0x99101418.toInt())
        setStroke(px(1), 0x80FFFFFF.toInt())
        cornerRadius = px(8).toFloat()
    }

    /** A button that does its thing on a second tap within [CONFIRM_MS]: one stray tap must not end a night's run. */
    private inner class ConfirmButton(private val name: String, private val sure: String, private val color: Int, private val act: () -> Unit) {
        private var armedUntil = 0L
        val view: TextView = button(name) { tap() }.apply { setTextColor(color) }

        private fun tap() {
            val now = SystemClock.elapsedRealtime()
            if (now < armedUntil) {
                disarm()
                if (mode == HudState.Mode.MANUAL) endManual()
                act()
                return
            }
            armedUntil = now + CONFIRM_MS
            // The width stays, so that the second tap finds the button where the first one was.
            view.minWidth = view.width
            view.text = sure
            view.setTextColor(STOP_COLOR)
        }

        fun tick(now: Long) { if (armedUntil != 0L && now >= armedUntil) disarm() }

        private fun disarm() {
            armedUntil = 0
            view.minWidth = px(56)
            view.text = name
            view.setTextColor(color)
        }
    }

    /** Over the game, but not in the picture the reader gets: what it saw, where the suite aims and where the pointer is. */
    private inner class Overlay(context: Context) : View(context) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10f, resources.displayMetrics) }
        private val origin = IntArray(2)

        private fun local(x: Float, y: Float): Pair<Float, Float>? =
            game.toScreen(x, y)?.let { it.first - origin[0] to it.second - origin[1] }

        override fun onDraw(canvas: Canvas) {
            if (!showSeen) return
            getLocationOnScreen(origin)
            val s = state
            val labels = ArrayList<RectF>()
            // While the player stands still the boxes are of an old picture.
            if (s != null && mode != HudState.Mode.MANUAL) for (box in s.boxes.sortedByDescending { it.chosen }) {
                val a = local(box.left, box.top) ?: continue
                val b = local(box.right, box.bottom) ?: continue
                val color = if (box.chosen) CHOSEN_COLOR else BOX_COLOR
                line.color = color
                line.strokeWidth = density * if (box.chosen) 3 else 1
                canvas.drawRect(a.first, a.second, b.first, b.second, line)
                tag(canvas, box.text.replace('\n', ' ').let { if (it.length > 28) it.take(27) + "…" else it }, a.first, a.second, b.second, color, labels)
            }
            val aim = s?.target?.let { local(it.first, it.second) }
            val at = pointer?.let { local(it.first, it.second) }
            if (aim != null && at != null && mode != HudState.Mode.MANUAL && hypot(aim.first - at.first, aim.second - at.second) > 6 * density) {
                line.color = POINTER_COLOR
                line.strokeWidth = density
                line.pathEffect = DashPathEffect(floatArrayOf(4 * density, 4 * density), 0f)
                canvas.drawLine(aim.first, aim.second, at.first, at.second, line)
                line.pathEffect = null
            }
            if (aim != null) {
                val r = 9 * density
                for ((color, width) in listOf(Color.BLACK to 4f, AIM_COLOR to 2f)) {
                    line.color = color
                    line.strokeWidth = width * density
                    canvas.drawCircle(aim.first, aim.second, r, line)
                    canvas.drawLine(aim.first - 2 * r, aim.second, aim.first - r / 2, aim.second, line)
                    canvas.drawLine(aim.first + r / 2, aim.second, aim.first + 2 * r, aim.second, line)
                    canvas.drawLine(aim.first, aim.second - 2 * r, aim.first, aim.second - r / 2, line)
                    canvas.drawLine(aim.first, aim.second + r / 2, aim.first, aim.second + 2 * r, line)
                }
                tag(canvas, HudTexts.AIM, aim.first - 26 * density, aim.second - 8 * density, aim.second + 14 * density, AIM_COLOR, labels)
            }
            if (at != null) {
                val (x, y) = at
                val u = density
                // An arrow with its tip at the pointer.
                val arrow = Path().apply {
                    moveTo(x, y); lineTo(x, y + 18 * u); lineTo(x + 4.5f * u, y + 14 * u); lineTo(x + 8 * u, y + 21 * u)
                    lineTo(x + 11 * u, y + 19.5f * u); lineTo(x + 8 * u, y + 13 * u); lineTo(x + 13 * u, y + 13 * u); close()
                }
                fill.color = POINTER_COLOR
                canvas.drawPath(arrow, fill)
                line.color = Color.BLACK
                line.strokeWidth = u
                canvas.drawPath(arrow, line)
                tag(canvas, HudTexts.POINTER, x + 14 * u, y + 30 * u, y + 30 * u, POINTER_COLOR, labels)
            }
        }

        /** A name above [top], or below [bottom] without room; left out when it would cover another one. */
        private fun tag(canvas: Canvas, name: String, left: Float, top: Float, bottom: Float, color: Int, taken: MutableList<RectF>) {
            if (name.isBlank()) return
            val pad = 3 * density
            val height = text.textSize + pad
            val w = text.measureText(name) + 2 * pad
            val x = left.coerceIn(0f, maxOf(0f, width - w))
            val y = if (top - height >= 0) top - height else bottom
            val area = RectF(x, y, x + w, y + height)
            if (taken.any { RectF.intersects(it, area) }) return
            taken.add(area)
            fill.color = 0xC0000000.toInt()
            canvas.drawRect(area, fill)
            text.color = color
            canvas.drawText(name, x + pad, y + height - pad, text)
        }
    }

    private companion object {
        const val SHOW_SEEN_PREF = "show_seen"
        const val CONFIRM_MS = 3000L
        const val HINT_MS = 2500L
        const val MODE_GRACE_MS = 1500L
        const val PANEL_DP = 200
        const val BUTTONS_DP = 330
        const val STOP_COLOR = 0xFFFF8A80.toInt()
        const val MANUAL_COLOR = 0xFFFFD54F.toInt()
        const val BOX_COLOR = 0xFF4FC3F7.toInt()
        const val CHOSEN_COLOR = 0xFF76FF03.toInt()
        const val AIM_COLOR = 0xFFFFEB3B.toInt()
        const val POINTER_COLOR = 0xFFFF4081.toInt()
    }
}

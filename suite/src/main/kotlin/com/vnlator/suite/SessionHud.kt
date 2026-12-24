package com.vnlator.suite

import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.winlator.cmod.suite.RunningGame

interface HudActions {
    fun stop()
    fun skipGame()
    fun pause(on: Boolean)
    fun manual(on: Boolean)
}

/** A box of read text, edges as fractions of the picture. */
data class HudBox(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String, val chosen: Boolean)

data class HudState(val game: Int, val games: Int, val name: String, val seconds: Int, val stage: Stage, val doing: String,
                    val cpu: Double, val fps: Float, val stillSeconds: Int, val hang: String, val movie: String,
                    val target: Pair<Float, Float>?, val boxes: List<HudBox>, val lastLog: String, val mode: Mode) {
    enum class Mode { AUTO, PAUSED, MANUAL }
}

/**
 * Stand-in: a status line with the four actions. The app asks [handleTouch] before any view gets a touch, so the HUD
 * works its own buttons there; true means the touch was for the HUD.
 */
class SessionHud(activity: AppCompatActivity, game: RunningGame, private val actions: HudActions) {
    private var mode = HudState.Mode.AUTO
    private val density = activity.resources.displayMetrics.density
    private fun px(v: Int) = (v * density).toInt()
    private val status = text(activity, Color.WHITE)
    private val buttons = listOf(
        text(activity, Color.WHITE) to { actions.pause(mode != HudState.Mode.PAUSED) },
        text(activity, Color.WHITE) to { actions.manual(mode != HudState.Mode.MANUAL) },
        text(activity, Color.WHITE) to { actions.skipGame() },
        text(activity, Color.parseColor("#FF8A80")) to { actions.stop() })
    private val bar = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        background = GradientDrawable().apply { setColor(0xB0000000.toInt()); cornerRadius = px(8).toFloat() }
        addView(status)
        for ((view, _) in buttons) addView(view)
    }
    private var pressed: View? = null

    val view: View = FrameLayout(activity).apply {
        addView(bar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL))
    }

    private fun text(activity: AppCompatActivity, color: Int) =
        TextView(activity).apply { setTextColor(color); textSize = 12f; setPadding(px(10), px(4), px(10), px(4)) }

    fun update(s: HudState) {
        mode = s.mode
        status.text = when (s.mode) {
            HudState.Mode.PAUSED -> Texts.paused
            HudState.Mode.MANUAL -> Texts.manualOn
            HudState.Mode.AUTO -> Texts.status(s.game, s.games, s.seconds, Texts.stage(s.stage))
        }
        val labels = listOf(if (s.mode == HudState.Mode.PAUSED) Texts.goOn else Texts.pause,
            if (s.mode == HudState.Mode.MANUAL) Texts.auto else Texts.manual, Texts.skip, Texts.stop)
        for ((i, button) in buttons.withIndex()) button.first.text = labels[i]
    }

    fun handleTouch(e: MotionEvent): Boolean {
        fun inside(v: View): Boolean {
            val at = IntArray(2).also { v.getLocationOnScreen(it) }
            return Rect(at[0], at[1], at[0] + v.width, at[1] + v.height).contains(e.rawX.toInt(), e.rawY.toInt())
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) pressed = if (inside(bar)) bar else null
        if (pressed == null) return false
        if (e.actionMasked == MotionEvent.ACTION_UP) buttons.firstOrNull { inside(it.first) }?.second?.invoke()
        return true
    }

    fun dispose() {
        (view.parent as? android.view.ViewGroup)?.removeView(view)
    }
}

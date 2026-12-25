package com.vnlator.suite

/** Draws pictures and plays a tiny visual novel for the tests of the player. */
class Canvas(val width: Int = 320, val height: Int = 180) {
    val pixels = IntArray(width * height) { 0xFF000000.toInt() }

    fun fill(left: Float, top: Float, right: Float, bottom: Float, color: Int): Canvas {
        for (y in (top * height).toInt() until (bottom * height).toInt().coerceAtMost(height)) {
            for (x in (left * width).toInt() until (right * width).toInt().coerceAtMost(width)) pixels[y * width + x] = color or 0xFF000000.toInt()
        }
        return this
    }

    /** A picture with some structure, different for every [seed]. */
    fun scenery(seed: Int): Canvas {
        for (y in 0 until height) for (x in 0 until width) {
            val block = (x / 20) * 31 + (y / 20) * 17 + seed * 101
            val v = 60 + ((block * 2654435761L.toInt()) ushr 24) / 2
            pixels[y * width + x] = 0xFF000000.toInt() or (v shl 16) or ((v * 3 / 4) shl 8) or (255 - v)
        }
        return this
    }

    fun frame() = Frame(width, height, pixels.copyOf())
}

/**
 * Logo, title with three entries that light up under the pointer, a movie, story lines, one choice, a movie.
 * [darkStart]: the first entry does not light up and the second does nothing.
 */
class SyntheticGame(private val movieBeforeStory: Boolean = false, private val darkStart: Boolean = false,
                    /** [ctrlDead]: skipping unread text is off. [twoClicks]: a click completes the line, the next goes on. */
                    private val ctrlDead: Boolean = false, private val twoClicks: Boolean = false) {
    private var complete = false
    var screen = "logo"
    private var since = 0L
    private var now = 0L
    private var pointerX = 0f
    private var pointerY = 0f
    private var ctrl = false
    var line = 0
    var choice = -1
    val clickedTitle = ArrayList<Int>()
    var saved = false
    private var lastLine = 0L

    private val entries = listOf(0.45f, 0.60f, 0.75f)

    fun apply(acts: List<Act>) {
        for (a in acts) when (a) {
            is Act.Move -> { pointerX = a.x; pointerY = a.y }
            is Act.Click -> { pointerX = a.x; pointerY = a.y; click() }
            is Act.Press -> if (a.key == Key.CTRL) ctrl = true
            is Act.Release -> if (a.key == Key.CTRL) ctrl = false
            is Act.Tap -> if (a.key == Key.ENTER) enter()
            else -> {}
        }
    }

    private fun to(next: String) {
        screen = next
        since = now
    }

    private fun entryAt(x: Float, y: Float) = entries.indexOfFirst { x in 0.38f..0.62f && y >= it && y < it + 0.08f }

    private fun click() {
        when (screen) {
            "logo" -> to("title")
            "title" -> entryAt(pointerX, pointerY).let {
                if (it >= 0) clickedTitle.add(it)
                if (it == 0) to(if (movieBeforeStory) "prologue" else "story")
                if (it == 1 && !darkStart) to("load")
                if (it == 2) to("quit")
            }
            "story" -> next()
            "choice" -> {
                if (pointerX in 0.3f..0.7f && pointerY in 0.25f..0.33f) { choice = 0; to("movie") }
                if (pointerX in 0.3f..0.7f && pointerY in 0.42f..0.50f) { choice = 1; to("movie") }
            }
            "load" -> saved = true
        }
    }

    private fun enter() {
        if (screen == "story") next()
    }

    private fun next() {
        if (twoClicks && !complete) {
            complete = true
            return
        }
        complete = false
        line++
        lastLine = now
        if (line >= 30) to("choice")
    }

    fun at(time: Long): Frame {
        now = time
        if (screen == "story" && ctrl && !ctrlDead && now - lastLine > 80) next()
        if (screen == "logo" && now - since > 3000) to("title")
        if (screen == "prologue" && now - since > 9000) to("story")
        val c = Canvas()
        when (screen) {
            "logo" -> c.fill(0f, 0f, 1f, 1f, 0x202060).fill(0.3f, 0.4f, 0.7f, 0.6f, 0xE0E0E0)
            "title" -> {
                c.scenery(1)
                for ((i, top) in entries.withIndex()) {
                    val hover = entryAt(pointerX, pointerY) == i && !(darkStart && i == 0)
                    c.fill(0.38f, top, 0.62f, top + 0.08f, if (hover) 0xFFF080 else 0x303030)
                }
            }
            "story" -> {
                c.scenery(2 + line / 10)
                c.fill(0.05f, 0.72f, 0.95f, 0.96f, 0x101030)
                // A line of text: a different pattern for every line.
                if (complete) c.fill(0.08f, 0.86f, 0.6f, 0.92f, 0xF0F0F0)
                for (i in 0 until 30) if ((line * 7 + i * 3) % 5 < 3) c.fill(0.08f + i * 0.028f, 0.76f, 0.1f + i * 0.028f, 0.82f, 0xF0F0F0)
            }
            "choice" -> {
                c.scenery(7)
                for (top in listOf(0.25f, 0.42f)) {
                    val hover = pointerX in 0.3f..0.7f && pointerY >= top && pointerY < top + 0.08f
                    c.fill(0.3f, top, 0.7f, top + 0.08f, if (hover) 0xFFC0C0 else 0x204020)
                }
            }
            "movie", "prologue" -> c.scenery((now / 100).toInt())
            "load" -> c.fill(0f, 0f, 1f, 1f, 0x808080)
        }
        return c.frame()
    }

    fun signals(time: Long): Signals {
        val movie = if (screen == "movie" || screen == "prologue") MovieSignal("wine", "$screen.mpg", "mpeg1") else null
        return Signals(time, windowSeen = true, alive = true, movie = movie)
    }

    /** Runs [player] until it says it is done or [limit] ms passed; returns the time used. */
    fun play(player: Player, limit: Long = 240_000): Long {
        var t = 1000L
        while (t < limit) {
            val frame = at(t)
            val step = player.step(frame, signals(t))
            apply(step.acts)
            if (step.stage == Stage.FINISHED) break
            t += step.waitMs + step.acts.sumOf { if (it is Act.Wait) it.ms else 0L }
        }
        return t
    }
}

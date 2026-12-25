package com.vnlator.suite

/**
 * Says whether a movie really plays, from the pictures taken while it runs. A movie is known from [Signals.movie]
 * (Wine or an open file) or, without one, from the picture ([MoviePicture]): the game's picture moving on and on
 * while no input is sent. Feed every frame; hands off while [running] (a movie is being judged) or [looking] (maybe
 * one begins).
 */
class MovieJudge {
    private class Sample(val t: Long, val thumb: Thumb)

    private class Watch(var name: String, var format: String, val source: String, val stage: Stage, val start: Long) {
        var last: Sample? = null
        var samples = 0
        var black = 0
        var white = 0
        var changes = 0
        var movingMs = 0L
        var lastChange = start
        var longestStill = 0L
        var frameMs = 0L
        var intervals = 0
        val gaps = ArrayList<Long>()
        var lastSignal = start
        var decided = false
        var bigChanges = 0

        /** The file was only open for a moment: the engine may have read all of it into memory and still play it. */
        val loaded get() = source == "file" && lastSignal - start < 4000
    }

    private var watch: Watch? = null
    private val judged = HashSet<String>()

    private val picture = MoviePicture()
    private var pictureMovies = 0
    /** When a movie that only the picture showed was last gone: what moves right after it is still the same one. */
    private var pictureGoneAt = -100_000L
    private var signalled = false

    val results = ArrayList<MovieResult>()

    /** A movie runs that has no verdict yet: send no input. */
    val running: Boolean get() = watch?.let { !it.decided } == true

    /** Source of the movie that is being watched, or null. */
    val watching: String? get() = watch?.takeIf { !it.decided }?.let { "${it.source} ${it.name}" }

    /** Source of the movie that is being watched is the picture: its name, or null. */
    val pictureMovie: String? get() = watch?.takeIf { !it.decided && it.source == "picture" }?.name

    /** The picture moves by itself and may be a movie: send no input until it is clear. */
    fun looking(now: Long) = watch == null && !signalled && picture.looking(now)

    /** A movie known by the picture has its verdict and still runs. */
    fun playing(now: Long) = watch?.let { it.decided && it.source == "picture" } == true && picture.moving(now)

    /** The player moved, clicked or let go of a key: the hands are off from now on. */
    fun inputSent(now: Long) = picture.inputSent(now)

    /** One picture. Returns a verdict when this picture settled one. */
    fun observe(thumb: Thumb?, signals: Signals, stage: Stage): MovieResult? {
        val now = signals.nowMs
        signalled = signals.movie != null
        if (thumb != null) picture.observe(thumb, now, stage == Stage.STORY)
        // A movie of the log or a file is not one the picture alone shows: it starts counting after it.
        if (signalled && signals.movie?.source != "animation") picture.inputSent(now)

        var signal = signals.movie
        var w = watch
        val looping = signal?.source == "animation"
        if (signal != null && looping) {
            // A background that starts over is no movie of the story: nothing is kept of it.
            val name = signal.name
            if (w != null && (w.name == name || w.source == "picture")) {
                watch = null
                w = null
            }
            results.removeAll { it.name == name }
            signal = null
        }
        // What the log or a file says is surer than the picture.
        if (w != null && signal != null && w.source == "picture" && signal.name !in judged) {
            watch = null
            w = null
        }
        if (w != null && signal != null && w.source != "picture" && signal.name != w.name) {
            val result = close(now)
            start(signal, stage, now)
            return result
        }
        if (w == null) {
            if (signal != null) {
                if (signal.name !in judged) w = start(signal, stage, now)
            } else if (!looping) {
                val since = picture.movie(now)
                if (since >= 0) {
                    w = Watch("picture ${pictureMovies + 1}", "", "picture", stage, since)
                    // Right after one: the same movie after a quiet moment, counted once.
                    if (now - pictureGoneAt < 15_000) w.decided = true else pictureMovies++
                    w.lastChange = now
                    watch = w
                }
            }
        }
        // A movie that stopped may be played again later.
        if (signal == null) judged.clear()
        if (w == null) return null

        if (!signals.alive) return finish(now, crashed = true)
        if (signal != null) {
            w.lastSignal = now
            if (signal.name == w.name && signal.format.isNotEmpty()) w.format = signal.format
        }
        val ended = if (w.source != "picture")
            now - w.lastSignal > (if (w.loaded) 6000 else 1200) && !(w.loaded && now - w.lastChange < 2500)
        // Judged: only the movement of the picture itself counts, or the text of the story would keep it for ever.
        else if (w.decided) now - maxOf(picture.movedAt, w.start) > 4000
        else now - w.lastChange > 3000
        if (thumb != null && !ended) sample(w, thumb, now)
        if (w.decided) {
            if (ended) {
                if (w.source == "picture") pictureGoneAt = now
                watch = null
            }
            return null
        }
        if (ended) {
            val result = decide(w, now, true)
            watch = null
            return result
        }
        val result = decide(w, now, false) ?: return null
        w.decided = true
        if (w.source != "picture") judged.add(w.name)
        return result
    }

    /** The game is over (time limit, stop, crash): a movie still being watched gets its verdict now. */
    fun finish(now: Long, crashed: Boolean = false): MovieResult? {
        val w = watch ?: return null
        watch = null
        if (w.decided) return null
        if (crashed) return record(w, now, MovieVerdict.CRASHED)
        return decide(w, now, true)
    }

    private fun close(now: Long): MovieResult? {
        val w = watch ?: return null
        watch = null
        return if (w.decided) null else decide(w, now, true)
    }

    private fun start(signal: MovieSignal, stage: Stage, now: Long): Watch {
        val w = Watch(signal.name, signal.format, signal.source, stage, now)
        watch = w
        return w
    }

    private fun sample(w: Watch, thumb: Thumb, now: Long) {
        val last = w.last
        w.last = Sample(now, thumb)
        w.samples++
        if (thumb.mostlyBlack) w.black++
        if (thumb.mostlyWhite) w.white++
        if (last == null) {
            w.lastChange = now
            return
        }
        val dt = now - last.t
        w.frameMs += dt
        w.intervals++
        if (w.source == "file" && ScreenAnalysis.changed(last.thumb, thumb, 10) > 0.25) w.bigChanges++
        val moved = ScreenAnalysis.changed(last.thumb, thumb, 8) > 0.004 || ScreenAnalysis.meanDifference(last.thumb, thumb) > 0.8
        if (moved) {
            val gap = now - w.lastChange
            if (gap < 3000) {
                w.movingMs += maxOf(dt, gap.coerceAtMost(500))
                if (w.changes > 0) w.gaps.add(gap)
            }
            w.changes++
            w.lastChange = now
        } else {
            w.longestStill = maxOf(w.longestStill, now - w.lastChange)
        }
    }

    /** A verdict, or null while more pictures are needed ([ended]: there are no more). */
    private fun decide(w: Watch, now: Long, ended: Boolean): MovieResult? {
        val age = now - w.start
        // Only the picture: it was a movie when it was taken up, so it played if it went on long enough. Never a
        // failure: the picture alone cannot tell a broken movie from a still screen.
        if (w.source == "picture") {
            if (ended) return if (w.lastChange - w.start >= 6000) record(w, w.lastChange, MovieVerdict.PLAYED) else null
            return if (age >= 15_000) record(w, now, MovieVerdict.PLAYED) else null
        }
        // Its end is not known, only the picture is left: again never a failure.
        if (w.loaded && now - w.lastSignal > 1200) {
            val full = w.intervals > 0 && w.bigChanges >= 5
            if (full && w.movingMs >= 5000) return record(w, now, MovieVerdict.PLAYED)
            if (!ended && age < 20_000) return null
            return record(w, now, if (full && w.movingMs >= 1500) MovieVerdict.PLAYED else MovieVerdict.UNCLEAR)
        }
        if (w.samples == 0) return if (ended) record(w, now, MovieVerdict.UNCLEAR) else null
        val blank = w.black + w.white
        val mostlyBlack = w.black >= w.samples * 0.95
        val mostlyWhite = w.white >= w.samples * 0.95
        // Stutter: it keeps changing, but hardly three times a second, and the samples are close enough to tell.
        val median = if (w.gaps.size >= 8) w.gaps.sorted()[w.gaps.size / 2] else 0L
        val sampleMs = if (w.intervals > 0) w.frameMs / w.intervals else 1000L
        val stutter = median >= 350 && sampleMs <= 200
        if (w.movingMs >= 5000 && blank < w.samples * 0.9) return record(w, now, if (stutter) MovieVerdict.STUTTER else MovieVerdict.PLAYED)
        if (ended) {
            return record(w, now, when {
                // A failure is only said of a movie that was there for a while.
                mostlyBlack && age >= 5000 -> MovieVerdict.BLACK
                mostlyWhite && age >= 5000 -> MovieVerdict.WHITE
                w.movingMs >= 1500 && w.movingMs >= (w.lastChange - w.start) / 2 -> if (stutter) MovieVerdict.STUTTER else MovieVerdict.PLAYED
                age >= 5000 && w.changes <= 2 -> MovieVerdict.FROZEN
                else -> MovieVerdict.UNCLEAR
            })
        }
        // Opening movies may start with a few seconds of black or a still logo: give them time.
        if (age < 12_000) return null
        if (mostlyBlack) return record(w, now, MovieVerdict.BLACK)
        if (mostlyWhite) return record(w, now, MovieVerdict.WHITE)
        if (w.movingMs < 1000) return record(w, now, MovieVerdict.FROZEN)
        if (age < 20_000) return null
        // Still parts now and then are normal; standing still most of the time is not.
        return record(w, now, when {
            stutter -> MovieVerdict.STUTTER
            w.movingMs >= age / 4 -> MovieVerdict.PLAYED
            now - w.lastChange > 8000 -> MovieVerdict.FROZEN
            else -> MovieVerdict.UNCLEAR
        })
    }

    private fun record(w: Watch, now: Long, verdict: MovieVerdict): MovieResult {
        val seconds = (now - w.start) / 1000.0
        val perSecond = if (w.frameMs > 0) w.changes * 1000.0 / w.frameMs else 0.0
        val result = MovieResult(w.name, w.format, w.source, verdict, seconds, perSecond, w.stage, w.start)
        results.add(result)
        return result
    }
}

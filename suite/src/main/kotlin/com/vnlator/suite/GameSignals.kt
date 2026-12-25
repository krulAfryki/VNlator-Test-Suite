package com.vnlator.suite

import java.io.File

/** What Wine's output and the app's own log lines say while a game runs. Called from many threads. No Android code. */
class LogFacts(private val clock: () -> Long = System::currentTimeMillis) {
    private val boxes = LinkedHashSet<String>()
    private var boxText: String? = null
    private var boxAt = 0L
    private var movieName = ""
    private var movieAt = 0L
    private var frames = 0L
    private var frameSeconds = 0.0
    private var lowest = 0.0

    /** Texts of the message boxes and dialogs seen. */
    val messageBoxes: List<String> get() = synchronized(this) { boxes.toList() }

    val fpsAvg get() = synchronized(this) { if (frameSeconds > 0) frames / frameSeconds else 0.0 }
    val fpsMin get() = synchronized(this) { lowest }

    /** A message box that appeared a moment ago and may still be open. */
    fun openDialog(): String? = synchronized(this) { boxText?.takeIf { clock() - boxAt < BOX_MS } }

    /** The movie file named last by one of Wine's media parts, or "". */
    fun movieName(withinMs: Long): String = synchronized(this) { if (clock() - movieAt <= withinMs) movieName else "" }

    fun onLine(line: String) {
        if (line.startsWith("[vnperf] x11 X11Metrics ")) return perf(line)
        val parsed = VnLogText.parse(line)
        val channel = parsed.channel
        if (parsed.level == null) return
        if (channel == "msgbox") box(VnLogText.wideString(line) ?: return)
        else if (channel == "dialog") {
            if (parsed.message.trimStart().startsWith("CAPTION ")) box(VnLogText.wideString(parsed.message) ?: return)
        } else if (channel in MEDIA && line.contains("L\"")) {
            var at = 0
            while (true) {
                val start = parsed.message.indexOf("L\"", at)
                if (start < 0) break
                at = start + 2
                val text = VnLogText.wideString(parsed.message, start) ?: break
                val path = MOVIE.find(text)?.value ?: continue
                synchronized(this) {
                    movieName = path.substringAfterLast('\\').substringAfterLast('/').takeLast(80)
                    movieAt = clock()
                }
            }
        }
    }

    private fun box(text: String) = synchronized(this) {
        if (text.isBlank()) return
        boxText = text.take(300)
        boxAt = clock()
        if (boxes.size < 20) boxes.add(boxText!!)
    }

    private fun perf(line: String) {
        val seconds = SECONDS.find(line)?.groupValues?.get(1)?.toDoubleOrNull() ?: return
        val presents = PRESENT.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: return
        if (seconds <= 0 || presents == 0L) return
        synchronized(this) {
            frames += presents
            frameSeconds += seconds
            val fps = presents / seconds
            if (fps > 0.5 && (lowest == 0.0 || fps < lowest)) lowest = fps
        }
    }

    private companion object {
        const val BOX_MS = 20_000L
        val MEDIA = setOf("quartz", "wmvcore", "mfplat", "mf", "mfreadwrite", "mfmediaengine", "mci", "mciavi", "mciqtz", "avifile",
            "msvideo", "amstream", "qasf")
        val MOVIE = Regex("""[^"*?<>|]*\.(mpg|mpeg|m1v|m2v|wmv|avi|mp4|m4v|mov|webm|ogv|mkv|asf)\b""", RegexOption.IGNORE_CASE)
        val SECONDS = Regex("""seconds=([0-9.]+)""")
        val PRESENT = Regex(""" present=(\d+)""")
    }
}

/**
 * The frame rate from the app's meter, which also counts GDI and DirectDraw pictures; X11 presents (the log) do not.
 * A still screen (under half a frame a second) is left out. No Android code.
 */
class FrameRates {
    private var sum = 0.0
    private var count = 0
    private var last = -1000L
    var min = 0.0
        private set
    val avg get() = if (count > 0) sum / count else 0.0

    fun sample(fps: Float, nowMs: Long) {
        if (fps <= 0.5f || nowMs - last < 1000) return
        last = nowMs
        sum += fps
        count++
        if (min == 0.0 || fps < min) min = fps.toDouble()
    }
}

/** CPU use and load per thread and decoder threads of the game's processes, from /proc. No Android code. */
class ProcessFacts(private val root: File = File("/proc"), private val ticksPerSecond: Long = 100) {
    /** [threads] is null until there is a sample to compare with. */
    class Sample(val cpu: Double, val movie: MovieSignal?, val running: Boolean, val threads: ThreadLoad? = null)

    private val proc = ProcThreads(root)
    private var before = emptyMap<Int, Long>()
    private var beforeAt = 0L
    private var waiting = emptySet<Int>()

    /** [logName]: the movie Wine's log named lately, used when no file is open. */
    fun sample(pids: Collection<Int>, nowMs: Long, logName: String): Sample {
        val threads = pids.flatMap { proc.threads(it) }
        val ticks = threads.associate { it.tid to it.ticks }
        val used = ticks.entries.sumOf { (tid, t) -> maxOf(0, t - (before[tid] ?: t)) }
        val measured = before.isNotEmpty() && nowMs > beforeAt
        fun percent(t: Long) = t * 1000.0 / (nowMs - beforeAt) * 100 / ticksPerSecond
        val cpu = if (measured) percent(used) else -1.0
        // D: waiting in the kernel without being interruptible; twice in a row it is more than a short read.
        val blocked = threads.filter { it.state == 'D' }.mapTo(HashSet()) { it.tid }
        val load = if (!measured || threads.isEmpty()) null else {
            val busiest = threads.maxByOrNull { it.ticks - (before[it.tid] ?: it.ticks) }!!
            ThreadLoad(percent(maxOf(0, busiest.ticks - (before[busiest.tid] ?: busiest.ticks))), busiest.name, blocked.any { it in waiting })
        }
        waiting = blocked
        before = ticks
        beforeAt = nowMs
        val format = MovieThreads.format(threads.map { it.name })
        val movie = if (format != null) MovieSignal("wine", logName, format) else null
        return Sample(cpu, movie, pids.isNotEmpty(), load)
    }
}

package com.vnlator.suite

/**
 * The movies Wine's media parts report in the game's log (DirectShow, MCI, WM reader, Media Foundation), per graph or
 * alias, live. Sound played through the same parts is left out, and a movie that starts over is an animation. Fed from
 * many threads with thousands of lines a second, so a line is dropped as early as possible. No Android code.
 */
class MovieLog(private val clock: () -> Long = System::currentTimeMillis) {
    private class Stream(val key: String, var file: String, val api: String) {
        var video = VIDEO.any { file.endsWith(".$it", ignoreCase = true) }
        var running = false
        var completed = false
        var loops = 0
        var frames = 0
        var firstFrame = 0L
        var lastFrame = 0L
        var startedAt = 0L
    }

    private val streams = LinkedHashMap<String, Stream>()
    private var last: Stream? = null
    private val opened = HashMap<String, Int>()
    private val failed = ArrayList<String>()

    /** Movies that would not open, each told once. */
    fun failures(): List<String> = synchronized(this) { failed.toList().also { failed.clear() } }

    /** The movie that runs now; source "animation" for one that starts over and over. */
    fun signal(): MovieSignal? = synchronized(this) {
        val now = clock()
        val s = streams.values.lastOrNull { it.video && it.running && now - maxOf(it.startedAt, it.lastFrame) < STALE_MS }
            ?: return null
        val rate = if (s.frames > 10 && s.lastFrame > s.firstFrame) ", ${Math.round((s.frames - 1) * 1000.0 / (s.lastFrame - s.firstFrame))} fps" else ""
        MovieSignal(if (s.loops > 0 || (opened[s.file] ?: 0) >= 3 && s.file.isNotEmpty()) "animation" else "wine",
            s.file.ifEmpty { s.api + " movie" }, s.api + rate)
    }

    fun onLine(line: String) {
        val at = line.indexOf("trace:")
        if (at < 0) {
            // GStreamer: a video decoder was made for what is open.
            if (line.contains("creating element \"") && DECODERS.any { line.contains(it) }) synchronized(this) { last?.video = true }
            return
        }
        val from = at + 6
        val end = line.indexOf(':', from)
        if (end < 0) return
        val quartz = line.startsWith("quartz:", from)
        if (!quartz && !(line.startsWith("m", from) || line.startsWith("wmvcore:", from))) return
        val channel = line.substring(from, end)
        if (!quartz && channel !in CHANNELS) return
        val space = line.indexOf(' ', end + 1)
        if (space < 0) return
        val function = line.substring(end + 1, space)
        val args = line.substring(space + 1)
        synchronized(this) {
            when {
                quartz -> quartz(function, args)
                channel == "mci" -> if (function.startsWith("mciSendString")) mci(args)
                channel == "wmvcore" -> wmReader(function, args)
                else -> foundation(function, args)
            }
        }
    }

    private fun quartz(function: String, args: String) {
        when {
            function == "vmr_render" || function == "video_renderer_render" -> {
                val s = last?.takeIf { it.running } ?: streams.values.lastOrNull { it.running } ?: return
                s.video = true
                s.lastFrame = clock()
                if (s.frames++ == 0) s.firstFrame = s.lastFrame
            }
            function.endsWith("RenderFile") -> when {
                args.startsWith("- L\"") -> {
                    val filter = VnLogText.wideString(args) ?: return
                    if (filter.contains("Video") || filter.contains("VMR")) last?.video = true
                }
                args.startsWith("Returning 0x8") -> last?.let { if (it.video) failed.add("${it.file}: ${args.drop(10).take(10)}") }
                args.startsWith("(") -> open(args.substring(1, args.indexOfAny(charArrayOf('/', ')')).coerceAtLeast(1)), args, "DirectShow")
            }
            function.endsWith("AddSourceFilter") && args.startsWith("graph ") -> open(pointer(args), args, "DirectShow")
            function == "MediaControl_Run" || function == "MediaFilter_Run" -> run(pointer(args))
            function == "MediaControl_Pause" -> streams[pointer(args)]?.running = false
            function == "MediaControl_Stop" || function == "MediaFilter_Stop" -> streams[pointer(args)]?.running = false
            function == "MediaEventSink_Notify" && args.contains("code 0x1,") -> streams[pointer(args)]?.let {
                it.running = false
                it.completed = true
            }
            function == "MediaSeeking_SetPositions" -> streams[pointer(args)]?.let { if (it.completed) run(it.key) }
        }
    }

    private fun mci(args: String) {
        val command = VnLogText.wideString(args)?.trim() ?: return
        val verb = command.substringBefore(' ').lowercase()
        val rest = command.substringAfter(' ', "").trim()
        if (rest.isEmpty()) return
        fun word(text: String) = if (text.startsWith('"')) text.drop(1).substringBefore('"') else text.substringBefore(' ')
        if (verb == "open") {
            val file = word(rest)
            val alias = rest.lowercase().indexOf(" alias ").let { if (it < 0) file else word(rest.substring(it + 7)) }
            open("mci:" + alias.lowercase(), file, "MCI", path = true)
            return
        }
        val key = "mci:" + word(rest).lowercase()
        when (verb) {
            "play", "resume" -> run(key)
            "stop", "pause" -> streams[key]?.running = false
            "close" -> streams.remove(key)
            "window", "put" -> streams[key]?.video = true
        }
    }

    private fun wmReader(function: String, args: String) {
        when {
            function.endsWith("_Open") -> open("wm:" + pointer(args), args, "WM reader")
            function.endsWith("_Start") -> run("wm:" + pointer(args))
            function.endsWith("_Stop") || function.endsWith("_Close") -> streams["wm:" + pointer(args)]?.running = false
        }
    }

    private fun foundation(function: String, args: String) {
        when {
            function.endsWith("FromURL") && args.contains("L\"") -> {
                open("mf", args, "Media Foundation")
                // A source reader has no start of its own.
                if (function == "MFCreateSourceReaderFromURL") run("mf")
            }
            function == "mfsession_Start" -> run("mf")
            function == "mfsession_Stop" || function == "mfsession_Close" -> streams["mf"]?.running = false
        }
    }

    /** "graph 0x1234." and "reader 0x1234, ..." */
    private fun pointer(args: String): String {
        val from = args.indexOf(' ') + 1
        var end = from
        while (end < args.length && args[end] != ',' && args[end] != '.' && args[end] != ' ') end++
        return args.substring(from, end)
    }

    private fun open(key: String, args: String, api: String, path: Boolean = false) {
        val full = if (path) args else VnLogText.wideString(args) ?: return
        val file = full.substringAfterLast('\\').substringAfterLast('/').take(80)
        if (SOUND.any { file.endsWith(".$it", ignoreCase = true) }) {
            streams.remove(key)
            last = null
            return
        }
        // A graph named by its file twice (RenderFile adds the source itself) is opened once.
        if (streams[key]?.file == file) return
        val s = Stream(key, file, api)
        streams.remove(key)
        streams[key] = s
        last = s
        opened[file] = (opened[file] ?: 0) + 1
        while (streams.size > 16) streams.remove(streams.keys.first())
    }

    private fun run(key: String) {
        val s = streams[key] ?: return
        if (s.completed) s.loops++
        s.completed = false
        if (!s.running) s.startedAt = clock()
        s.running = true
        last = s
    }

    private companion object {
        const val STALE_MS = 10 * 60_000L
        val CHANNELS = setOf("mci", "wmvcore", "mf", "mfplat", "mfreadwrite", "mfplay")
        val VIDEO = listOf("mpg", "mpeg", "m1v", "m2v", "avi", "wmv", "mp4", "m4v", "mov", "webm", "mkv", "ogv", "asf")
        val SOUND = listOf("ogg", "mp3", "wav", "wma", "mid", "midi", "opus", "m4a", "flac")
        val DECODERS = listOf("theoradec", "mpeg2dec", "vp8dec", "vp9dec", "avdec_h26", "avdec_wmv", "avdec_vc1", "avdec_mpeg",
            "avdec_msmpeg4", "avdec_mjpeg", "avdec_msvideo", "avdec_indeo", "avdec_vp")
    }
}

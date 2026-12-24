package com.vnlator.suite

import java.io.File
import java.util.Locale

/* Small copies of what the app's code reads from /proc and from a picture: the suite cannot use the app's classes. */

/** The threads of a process (only our own are visible). No Android code. */
class ProcThreads(private val root: File = File("/proc")) {
    data class Task(val tid: Int, val name: String, val state: Char, val ticks: Long)

    fun threads(pid: Int): List<Task> = File(root, "$pid/task").listFiles().orEmpty().mapNotNull { task ->
        val stat = try { File(task, "stat").readText() } catch (e: java.io.IOException) { return@mapNotNull null }
        parseStat(stat)
    }

    companion object {
        fun parseStat(stat: String): Task? {
            val open = stat.indexOf('(')
            val close = stat.lastIndexOf(')')
            if (open < 0 || close < open || close + 2 >= stat.length) return null
            val tid = stat.substring(0, open).trim().toIntOrNull() ?: return null
            val fields = stat.substring(close + 2).trim().split(' ')
            if (fields.size < 13) return null
            val ticks = (fields[11].toLongOrNull() ?: return null) + (fields[12].toLongOrNull() ?: return null)
            return Task(tid, stat.substring(open + 1, close), fields[0].first(), ticks)
        }
    }
}

/** The movie Wine plays, from the names of GStreamer's and FFmpeg's threads (as the app's HUD finds it). */
object MovieThreads {
    private val CODECS = mapOf("h264" to "H.264", "hevc" to "H.265", "mpeg4" to "MPEG-4", "msmpeg4" to "MPEG-4", "wmv1" to "WMV7",
        "wmv2" to "WMV8", "wmv3" to "WMV9", "vc1" to "VC-1", "vp8" to "VP8", "vp9" to "VP9", "theora" to "Theora", "mjpeg" to "MJPEG")
    private val FILES = listOf("mpegpsdemux" to "MPEG", "asfdemux" to "WMV", "avidemux" to "AVI", "qtdemux" to "MP4",
        "oggdemux" to "Ogg", "matroskademux" to "MKV/WebM", "flvdemux" to "FLV")
    private val QUEUE = Regex("""multiqueue(\d+):src""")
    private val DECODER = Regex("""av:([a-z0-9]+):df\d+""")

    /**
     * The format of the movie, or null. Two streams of one file (picture and sound) or a video decoder are a movie; one
     * stream alone is most likely music. Movies that the game decodes itself cannot be seen here.
     */
    fun format(threads: List<String>): String? {
        val codec = threads.firstNotNullOfOrNull { DECODER.matchEntire(it)?.groupValues?.get(1) }
        val streams = threads.mapNotNull { QUEUE.matchEntire(it)?.groupValues?.get(1) }.groupingBy { it }.eachCount()
        if (codec == null && streams.values.none { it >= 2 }) return null
        val format = codec?.let { CODECS[it] ?: it.uppercase(Locale.ROOT) }
        val file = FILES.firstOrNull { (name, _) -> threads.any { it.startsWith(name) } }?.second?.takeUnless { format.orEmpty().startsWith(it) }
        return listOfNotNull(file, format).joinToString(" ").ifEmpty { "playing" }
    }
}

/** Whether a picture is mostly one black or white rectangle (the app's DDrawWatch uses the same rule). */
object Blank {
    enum class Color { BLACK, WHITE }

    /** The colour of a rectangle that covers at least half of the picture, or null. */
    fun of(pixels: IntArray, width: Int, height: Int): Color? =
        Color.entries.firstOrNull { largestRectangle(pixels, width, height, it) * 2 >= width * height }

    private fun matches(pixel: Int, color: Color): Boolean {
        val r = pixel shr 16 and 255; val g = pixel shr 8 and 255; val b = pixel and 255
        return if (color == Color.BLACK) maxOf(r, g, b) <= 6 else minOf(r, g, b) >= 249
    }

    private fun largestRectangle(pixels: IntArray, width: Int, height: Int, color: Color): Int {
        val heights = IntArray(width + 1)
        val stack = IntArray(width + 1)
        var best = 0
        for (y in 0 until height) {
            for (x in 0 until width) heights[x] = if (matches(pixels[y * width + x], color)) heights[x] + 1 else 0
            var top = 0
            for (x in 0..width) { // heights[width] is always 0 and empties the stack
                while (top > 0 && heights[stack[top - 1]] >= heights[x]) {
                    val h = heights[stack[--top]]
                    best = maxOf(best, h * (x - if (top > 0) stack[top - 1] + 1 else 0))
                }
                stack[top++] = x
            }
        }
        return best
    }
}

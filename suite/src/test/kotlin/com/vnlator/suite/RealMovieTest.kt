package com.vnlator.suite

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import kotlin.random.Random

/**
 * A manual tool, skipped without its material: plays real movies and real screenshots to the player and prints what it
 * made of them. VN_MOVIES: movie files, VN_STILLS: folders of screenshots (both separated by ':'). Needs ffmpeg.
 */
class RealMovieTest {
    private val movies = System.getenv("VN_MOVIES")?.split(':')?.map(::File).orEmpty()
    private val stills = System.getenv("VN_STILLS")?.split(':')?.map(::File).orEmpty()

    private class Picture(val rgb: ByteArray) {
        fun frame() = Frame(W, H, IntArray(W * H) {
            -0x1000000 or (rgb[it * 3].toInt() and 255 shl 16) or (rgb[it * 3 + 1].toInt() and 255 shl 8) or (rgb[it * 3 + 2].toInt() and 255)
        })
    }

    /** Frames of [file] placed in the box (letterboxed or cropped to fill it) on a black screen, [RATE] a second. */
    private fun decode(file: File, start: Double, seconds: Int, window: Boolean, fill: Boolean): List<Picture> {
        val box = if (window) intArrayOf(60, 18, 200, 150) else intArrayOf(0, 0, W, H)
        val (x, y, w, h) = box
        val scale = if (fill) "scale=$w:$h:force_original_aspect_ratio=increase,crop=$w:$h"
            else "scale=$w:$h:force_original_aspect_ratio=decrease"
        // The window's title bar.
        val bar = if (window) ",drawbox=x=$x:y=${y - 6}:w=$w:h=6:color=0x282828:t=fill" else ""
        val process = ProcessBuilder(listOf("ffmpeg", "-v", "error") + (if (start > 0) listOf("-ss", start.toString()) else emptyList()) +
            listOf("-i", file.path, "-t", seconds.toString(), "-an", "-vf", (if (file.extension in IMAGES) "" else "fps=$RATE,") + "$scale,pad=$W:$H:$x+($w-iw)/2:$y+($h-ih)/2:black$bar", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"))
            .redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val out = ArrayList<Picture>()
        DataInputStream(process.inputStream.buffered()).use { input ->
            try {
                while (true) out.add(Picture(ByteArray(W * H * 3).also(input::readFully)))
            } catch (e: EOFException) {
            }
        }
        process.waitFor()
        return out
    }

    private fun duration(file: File) = ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0",
        file.path).start().inputStream.reader().readText().trim().toDouble()

    /** A story screen: a still of [ground] with a text window that types line [line]. */
    private fun story(ground: Frame, line: Int, chars: Int): Frame {
        val p = ground.pixels.copyOf()
        for (y in 118 until 160) for (x in 66 until 254) {
            val i = (x - 70) / 5 + (y - 126) / 10 * 34
            val letter = x >= 70 && x < 240 && y >= 126 && y < 154 && (y - 126) % 10 < 6 && (x - 70) % 5 < 3
            p[y * W + x] = if (letter && i < chars && (i * 7 + line * 5) % 11 < 7) 0xFFE8E8E8.toInt() else 0xFF141420.toInt()
        }
        return Frame(W, H, p)
    }

    private class Played(val results: List<MovieResult>, val verdictAt: Long, val inputs: List<Long>)

    /** The player in the story: [at] gives the picture, [clicks] so far counts the lines; pictures 150 to 250 ms apart. */
    private fun play(until: Long, at: (t: Long, clicks: Int) -> Frame): Played {
        val player = AutoPlayer(options = PlayerOptions(stopAfterStoryMovie = false))
        player.startInStory()
        val random = Random(9)
        var t = 0L
        var clicks = 0
        var verdictAt = -1L
        val inputs = ArrayList<Long>()
        while (t < until) {
            val step = player.step(at(t, clicks), Signals(1000 + t, true, true))
            if (verdictAt < 0 && player.movies.isNotEmpty()) verdictAt = t
            for (a in step.acts) if (a is Act.Click || a is Act.Tap || a is Act.Press) {
                inputs.add(t)
                clicks++
            }
            t += maxOf(random.nextLong(150, 251), step.waitMs.coerceAtMost(1500))
        }
        player.finish(1000 + t)
        return Played(player.movies, verdictAt, inputs)
    }

    @Test fun movies() {
        assumeTrue(movies.isNotEmpty() && movies.all { it.isFile })
        println("| movie | start | where | verdict | after | inputs before hands off |")
        for (file in movies) {
            val length = duration(file)
            val starts = if (length < 40) listOf(0.0) else listOf(0.0, 20.0, 60.0, length - 22)
            val ground = decode(file, length / 2, 1, window = true, fill = true).first().frame()
            for (start in starts) for ((where, window, fill) in listOf(Triple("window", true, false), Triple("window, filled", true, true),
                    Triple("full", false, false))) {
                val frames = decode(file, start, 40, window, fill)
                // Three seconds of story, the movie, then story again.
                val end = FROM + frames.size * 1000L / RATE
                val played = play(end + 8_000) { t, clicks ->
                    if (t in FROM until end) frames[((t - FROM) * RATE / 1000).toInt()].frame() else story(ground, clicks, 40)
                }
                val during = played.inputs.filter { it in FROM until minOf(end, FROM + 15_000) }
                // What was sent before the hands came off for good.
                val late = during.filter { it - FROM > 3_000 }
                println("| ${file.name} | ${start.toInt()} s | $where | ${played.results.joinToString { it.verdict.name }.ifEmpty { "NONE" }} | " +
                    (if (played.verdictAt < 0) "-" else "${(played.verdictAt - FROM) / 1000} s") +
                    " | ${during.size - late.size}" + (if (late.isEmpty()) "" else " (+${late.size} later, first ${(late[0] - FROM) / 1000} s)") + " |")
            }
        }
    }

    /** Screenshots as a story: each one stands a few seconds, some with a slow 2 s move, text typing over it. */
    @Test fun stillsAreNoMovie() {
        assumeTrue(stills.isNotEmpty())
        for (folder in stills) {
            val pictures = folder.listFiles().orEmpty().filter { it.extension in IMAGES && it.length() > 0 }.sorted().take(20)
            if (pictures.isEmpty()) continue
            val shown = pictures.map { decode(it, 0.0, 1, window = true, fill = false).first().frame() }
            fun zoomed(f: Frame, by: Double) = Frame(W, H, IntArray(W * H) {
                val x = it % W
                val y = it / W
                if (x !in 60 until 260 || y !in 18 until 168) f.pixels[it]
                else f.pixels[(93 + (y - 93) * (1 - by)).toInt() * W + (160 + (x - 160) * (1 - by)).toInt()]
            })
            for (text in listOf(false, true)) {
                val played = play(shown.size * 6_000L) { t, clicks ->
                    val i = (t / 6_000).toInt().coerceAtMost(shown.size - 1)
                    val into = t % 6_000
                    val moved = if (i % 3 == 0) zoomed(shown[i], minOf(into, 2_000) / 2_000.0 * 0.12) else shown[i]
                    if (text) story(moved, clicks, (into / 60).toInt()) else moved
                }
                println("stills ${folder.parentFile.name}, ${pictures.size} shots${if (text) " with typing text" else ""}: " +
                    "${played.results.size} movies, ${played.inputs.size} inputs in ${pictures.size * 6} s")
            }
        }
    }

    private companion object {
        const val W = 320
        const val H = 180
        const val RATE = 10
        const val FROM = 3_000L
        val IMAGES = listOf("png", "jpg")
    }
}

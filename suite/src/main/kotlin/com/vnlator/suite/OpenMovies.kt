package com.vnlator.suite

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale

/**
 * Movie files the game has open, for engines with a player of their own (no line in any log). The file is being played
 * while its read position moves; one read from the start again and again, or opened again and again, is an animation.
 * [poll] on one thread, [signal] from any. No Android code.
 */
class OpenMovies(private val movieFiles: Set<String> = emptySet(), private val root: File = File("/proc")) {
    private class Open(val path: String, val since: Long) {
        var position = 0L
        var movedAt = -1L
        var rewinds = 0
    }

    private var open = HashMap<String, Open>()
    private val opened = HashMap<String, Int>()

    /** When a movie was read last, from [read]; more than two at once are looked through, not played. */
    private val reads = LinkedHashMap<String, Long>()

    /** The movie [path] was read just now. Any thread. */
    fun read(path: String, nowMs: Long) = synchronized(reads) {
        val last = reads.put(path, nowMs)
        if (last == null || nowMs - last > IDLE_MS) starts[path] = (starts[path] ?: 0) + 1
    }
    private val starts = HashMap<String, Int>()

    private fun justRead(nowMs: Long): MovieSignal? = synchronized(reads) {
        val lately = reads.filterValues { nowMs - it < READ_MS }.keys
        if (lately.size !in 1..2) return null
        val path = lately.maxByOrNull { reads.getValue(it) }!!
        MovieSignal(if ((starts[path] ?: 0) >= 4) "animation" else "file", path.substringAfterLast('/'), OWN_PLAYER)
    }

    @Volatile var signal: MovieSignal? = null
        private set

    fun poll(pids: Collection<Int>, nowMs: Long) {
        val next = HashMap<String, Open>()
        for (pid in pids) for (link in File(root, "$pid/fd").listFiles().orEmpty().take(MAX_FDS)) {
            val path = try { Files.readSymbolicLink(link.toPath()).toString() } catch (e: IOException) { continue }
                catch (e: UnsupportedOperationException) { continue }
            if (!isMovie(path)) continue
            val key = "$pid/${link.name}/$path"
            val file = open[key] ?: Open(path, nowMs).also { opened[path] = (opened[path] ?: 0) + 1 }
            val position = position(pid, link.name)
            if (position != null && position != file.position) {
                if (position < file.position - 65536) file.rewinds++
                file.position = position
                file.movedAt = nowMs
            }
            next[key] = file
        }
        open = next
        // Read lately, or just opened: an engine may read without moving the position.
        val playing = next.values.filter { if (it.movedAt < 0) nowMs - it.since < NEW_MS else nowMs - it.movedAt < IDLE_MS }
            .maxByOrNull { it.since }
        signal = playing?.let {
            val again = it.rewinds >= 2 || (opened[it.path] ?: 0) >= 4
            MovieSignal(if (again) "animation" else "file", it.path.substringAfterLast('/'), OWN_PLAYER)
        } ?: justRead(nowMs)
    }

    private fun isMovie(path: String) =
        path in movieFiles || path.substringAfterLast('.', "").lowercase(Locale.ROOT) in EXTENSIONS

    private fun position(pid: Int, fd: String): Long? = try {
        File(root, "$pid/fdinfo/$fd").useLines { lines -> lines.firstOrNull { it.startsWith("pos:") }?.substring(4)?.trim()?.toLongOrNull() }
    } catch (e: IOException) {
        null
    }

    companion object {
        const val OWN_PLAYER = "engine's own player"
        private const val MAX_FDS = 512
        private const val NEW_MS = 6_000L
        private const val IDLE_MS = 4_000L
        private const val READ_MS = 2_000L
        private val EXTENSIONS = setOf("ogv", "mpg", "mpeg", "m1v", "m2v", "wmv", "avi", "mp4", "m4v", "mov", "webm", "mkv", "asf")
    }
}

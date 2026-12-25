package com.vnlator.suite

import android.os.FileObserver
import android.os.SystemClock
import java.io.File

/**
 * Tells [OpenMovies] of every read of a movie file. An engine that reads the whole file at once has it open for a
 * moment only, which looking twice a second misses.
 */
class MovieReads(movieFiles: Set<String>, private val files: OpenMovies) {
    private val observers = movieFiles.groupBy { File(it).parent.orEmpty() }.entries
        .filter { it.key.isNotEmpty() }.take(MAX_FOLDERS).map { (folder, inside) ->
            val names = inside.mapTo(HashSet()) { it.substringAfterLast('/') }
            @Suppress("DEPRECATION") // The constructor for files needs Android 10.
            object : FileObserver(folder, ACCESS) {
                override fun onEvent(event: Int, path: String?) {
                    if (path in names) files.read("$folder/$path", SystemClock.elapsedRealtime())
                }
            }
        }

    fun start() = observers.forEach { it.startWatching() }

    fun stop() = observers.forEach { it.stopWatching() }

    private companion object {
        const val MAX_FOLDERS = 32
    }
}

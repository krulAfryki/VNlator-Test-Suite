package com.vnlator.suite

import java.io.File
import java.io.FileOutputStream

/**
 * The files of the test mode: `run.json` (the current run, replaced atomically), a heartbeat the watchdog reads, a
 * stop request from the notification, and one folder per run with pictures, logs and the report. No Android code.
 */
class RunStore(val root: File) {
    private val file = File(root, "run.json")
    private val heartbeat = File(root, "heartbeat")
    private val stopRequest = File(root, "stop")

    fun runDir(id: String) = File(root, "runs/$id")

    fun load(): RunState? = synchronized(LOCK) {
        if (!file.isFile) return null
        try {
            TestRun.fromJson(file.readText())
        } catch (e: org.json.JSONException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Never leaves a half written file behind. */
    fun save(state: RunState): Unit = synchronized(LOCK) {
        root.mkdirs()
        val tmp = File(root, "run.json.tmp")
        FileOutputStream(tmp).use {
            it.write(TestRun.toJson(state).toByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) throw java.io.IOException("cannot replace $file")
    }

    /** Loads, changes and saves in one step. */
    fun <T> update(change: (RunState) -> T): T? = synchronized(LOCK) {
        val state = load() ?: return null
        val result = change(state)
        save(state)
        result
    }

    fun delete() = synchronized(LOCK) { file.delete(); heartbeat.delete(); stopRequest.delete(); Unit }

    fun beat(now: Long = System.currentTimeMillis()) {
        root.mkdirs()
        if (!heartbeat.isFile) heartbeat.createNewFile()
        heartbeat.setLastModified(now)
    }

    fun lastBeat() = heartbeat.lastModified()

    /** Written by the watchdog before it ends an app that no longer answers. */
    fun markStalled() { root.mkdirs(); File(root, "stalled").writeText("1") }

    fun takeStalled(): Boolean = File(root, "stalled").delete()

    fun requestStop() { root.mkdirs(); stopRequest.createNewFile() }
    fun stopRequested() = stopRequest.isFile
    fun clearStop() { stopRequest.delete() }

    /** Past runs, newest first. */
    fun runs(): List<File> = File(root, "runs").listFiles { f -> f.isDirectory }.orEmpty().sortedByDescending { it.name }

    /** Keeps the newest [keep] runs and at most [limit] bytes; [current] is never removed. */
    fun prune(current: String?, keep: Int = 5, limit: Long = 300L shl 20) {
        var size = 0L
        var count = 0
        for (dir in runs()) {
            val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            count++
            size += bytes
            if (dir.name != current && (count > keep || size > limit)) {
                dir.deleteRecursively()
                size -= bytes
            }
        }
    }

    private companion object { val LOCK = Any() }
}

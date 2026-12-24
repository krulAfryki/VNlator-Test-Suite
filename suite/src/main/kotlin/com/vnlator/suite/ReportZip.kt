package com.vnlator.suite

import com.winlator.cmod.core.VnLogText
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What the run kept of one game: [logs] (game log, Winlator log, summary...), [screenshots] and [texts]
 * (name to content, for example settings/shortcut.desktop). [title] matches [GameReport.title].
 */
data class GameFiles(val title: String, val logs: List<File> = emptyList(), val screenshots: List<File> = emptyList(),
                     val texts: Map<String, String> = emptyMap())

/** The pack of a run: report.json, report.txt and a folder per game. Text is redacted, size is limited. */
object ReportZip {
    class Limits(val total: Long = 60L shl 20, val logMax: Long = 12L shl 20, val logMin: Long = 1L shl 20,
                 val screenshot: Long = 4L shl 20)

    private class Counting(out: OutputStream) : FilterOutputStream(out) {
        var count = 0L
        override fun write(b: Int) { out.write(b); count++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); count += len }
    }

    fun fileName(report: TestReport): String {
        val date = report.started.take(16).replace(':', '-').replace('T', '_').filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        return "VNlator-test-$date.zip"
    }

    fun folderName(index: Int, title: String): String = String.format(Locale.ROOT, "%02d_", index + 1) +
        title.map { if (it.isLetterOrDigit() || it in "-.") it else '_' }.joinToString("").take(40).trim('.', '_')

    @Throws(IOException::class)
    fun write(zip: File, report: TestReport, files: List<GameFiles>, limits: Limits = Limits()) {
        zip.parentFile?.mkdirs()
        val counter = Counting(zip.outputStream().buffered())
        val skipped = ArrayList<String>()
        ZipOutputStream(counter).use { out ->
            fun entry(name: String, bytes: ByteArray) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
                out.flush()
            }
            entry("report.json", VnLogText.redact(report.toJson()).toByteArray())
            entry("report.txt", report.text().toByteArray())
            // The broken games first: if something has to be left out, it is from games that work.
            val order = report.sorted().map { it.title }
            val games = files.sortedBy { f -> order.indexOf(f.title).let { if (it < 0) Int.MAX_VALUE else it } }
            fun folder(f: GameFiles) = "games/" + folderName(files.indexOf(f), f.title)
            val logs = games.sumOf { it.logs.size }.coerceAtLeast(1)
            // Logs shrink about ten times in a zip.
            val perLog = (limits.total * 5 / logs).coerceIn(limits.logMin, limits.logMax)
            // Small things of every game before the big ones of any.
            for (f in games) for ((name, text) in f.texts) {
                if (counter.count < limits.total) entry("${folder(f)}/$name", VnLogText.redact(text.take(1 shl 20)).toByteArray())
                else skipped.add("${f.title}: $name")
            }
            for (f in games) for (shot in f.screenshots) {
                if (!shot.isFile) continue
                if (shot.length() <= limits.screenshot && counter.count + shot.length() < limits.total)
                    entry("${folder(f)}/screenshots/${shot.name}", shot.readBytes())
                else skipped.add("${f.title}: ${shot.name}")
            }
            for (f in games) for (log in f.logs.distinct()) {
                if (!log.isFile) continue
                val left = limits.total - counter.count
                if (left < 64 * 1024) { skipped.add("${f.title}: ${log.name}"); continue }
                out.putNextEntry(ZipEntry("${folder(f)}/${log.name}"))
                copyText(out, log, minOf(perLog, left * 4))
                out.closeEntry()
                out.flush()
            }
            if (skipped.isNotEmpty()) entry("left-out.txt", skipped.joinToString("\n").toByteArray())
        }
    }

    /** [file] redacted, line by line; a longer one keeps its first third and last two thirds of [max] bytes. */
    private fun copyText(out: OutputStream, file: File, max: Long) {
        RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            fun part(from: Long, bytes: Long) {
                input.seek(from)
                var left = bytes
                val buffer = ByteArray(64 * 1024)
                val line = java.io.ByteArrayOutputStream()
                fun flush() {
                    if (line.size() > 0) out.write(VnLogText.redact(line.toString("UTF-8")).toByteArray())
                    line.reset()
                }
                while (left > 0) {
                    val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (n <= 0) break
                    left -= n
                    var start = 0
                    for (i in 0 until n) if (buffer[i] == '\n'.code.toByte() || (i - start) + line.size() >= 16384) {
                        line.write(buffer, start, i + 1 - start)
                        start = i + 1
                        flush()
                    }
                    line.write(buffer, start, n - start)
                }
                flush()
            }
            if (length <= max) part(0, length)
            else {
                part(0, max / 3)
                out.write("\n\n[... ${length - max} bytes left out ...]\n\n".toByteArray())
                part(length - max * 2 / 3, max * 2 / 3)
            }
        }
    }
}

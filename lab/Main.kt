/*
 * Lab harness of the auto player: plays the game that runs on $DISPLAY (a virtual desktop on Xvfb, started by
 * play.sh) with the app's AutoPlayer and MovieJudge, and writes a timeline and screenshots.
 *
 *   java -cp testlab.jar:stdlib MainKt --out DIR [--minutes 5] [--prefix DIR] [--engine ID]
 *        [--movie-log FILE] [--all]     (--all: do not stop after the first story movie)
 */
@file:JvmName("MainKt")

import com.winlator.cmod.testlab.*
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.io.RandomAccessFile
import javax.imageio.ImageIO

private class Screen {
    val robot = Robot()
    val size = Toolkit.getDefaultToolkit().screenSize
    fun grab(): BufferedImage = robot.createScreenCapture(Rectangle(size))

    /** Area average, much quicker than Image.SCALE_AREA_AVERAGING. */
    fun frame(image: BufferedImage, width: Int): Frame {
        val w = minOf(width, image.width)
        val h = image.height * w / image.width
        val src = (image.raster.dataBuffer as? java.awt.image.DataBufferInt)?.data
            ?: image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
        if (w == image.width) return Frame(w, h, src.copyOf())
        val out = IntArray(w * h)
        for (y in 0 until h) {
            val y0 = y * image.height / h
            val y1 = maxOf(y0 + 1, (y + 1) * image.height / h)
            for (x in 0 until w) {
                val x0 = x * image.width / w
                val x1 = maxOf(x0 + 1, (x + 1) * image.width / w)
                var r = 0; var g = 0; var b = 0
                for (sy in y0 until y1) for (sx in x0 until x1) {
                    val p = src[sy * image.width + sx]
                    r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255
                }
                val n = (y1 - y0) * (x1 - x0)
                out[y * w + x] = -0x1000000 or (r / n shl 16) or (g / n shl 8) or (b / n)
            }
        }
        return Frame(w, h, out)
    }

    private fun move(x: Float, y: Float) =
        robot.mouseMove((x * size.width).toInt().coerceIn(0, size.width - 1), (y * size.height).toInt().coerceIn(0, size.height - 1))

    private fun code(key: Key) = when (key) {
        Key.ENTER -> KeyEvent.VK_ENTER; Key.SPACE -> KeyEvent.VK_SPACE; Key.ESCAPE -> KeyEvent.VK_ESCAPE
        Key.CTRL -> KeyEvent.VK_CONTROL; Key.UP -> KeyEvent.VK_UP; Key.DOWN -> KeyEvent.VK_DOWN
        Key.LEFT -> KeyEvent.VK_LEFT; Key.RIGHT -> KeyEvent.VK_RIGHT; Key.TAB -> KeyEvent.VK_TAB
        Key.Y -> KeyEvent.VK_Y; Key.F4 -> KeyEvent.VK_F4
    }

    private fun click(x: Float, y: Float, button: Int, holdMs: Long) {
        move(x, y)
        // Engines that look at the pointer once per frame must see it arrive first, then the held button.
        Thread.sleep(120)
        robot.mousePress(button)
        Thread.sleep(holdMs)
        robot.mouseRelease(button)
    }

    fun act(a: Act) {
        when (a) {
            is Act.Move -> move(a.x, a.y)
            is Act.Click -> click(a.x, a.y, InputEvent.BUTTON1_DOWN_MASK, a.holdMs)
            is Act.RightClick -> click(a.x, a.y, InputEvent.BUTTON3_DOWN_MASK, 120)
            is Act.Tap -> { robot.keyPress(code(a.key)); Thread.sleep(a.holdMs); robot.keyRelease(code(a.key)) }
            is Act.Press -> robot.keyPress(code(a.key))
            is Act.Release -> robot.keyRelease(code(a.key))
            is Act.Wait -> Thread.sleep(a.ms)
        }
    }
}

/** The processes of the game: programs of the prefix that are not Wine's own. */
private class Processes(private val prefix: String) {
    private val own = listOf("services.exe", "winedevice.exe", "plugplay.exe", "explorer.exe", "rpcss.exe", "svchost.exe",
        "wineboot.exe", "start.exe", "conhost.exe", "winemenubuilder.exe", "tabtip.exe")

    fun games(): List<Int> = File("/proc").list().orEmpty().mapNotNull { it.toIntOrNull() }.filter { pid ->
        try {
            val cmd = File("/proc/$pid/cmdline").readText().split('\u0000')
            val exe = cmd.firstOrNull { it.lowercase().endsWith(".exe") }?.substringAfterLast('\\')?.substringAfterLast('/')?.lowercase()
            exe != null && exe !in own && cmd[0].lowercase().let { !it.endsWith("wineserver") && !it.endsWith("java") && !it.endsWith("bash") } &&
                File("/proc/$pid/environ").readText().split('\u0000').contains("WINEPREFIX=$prefix")
        } catch (e: Exception) {
            false
        }
    }

    private val movie = Regex("(?i).*\\.(mpg|mpeg|wmv|avi|mp4|m4v|mov|mkv|webm|ogv|m2v|m1v|usm|bik|mtv|omv|amv|flv)$")

    fun openMovie(pids: List<Int>): MovieSignal? {
        for (pid in pids) {
            val fds = File("/proc/$pid/fd").listFiles() ?: continue
            for (fd in fds) {
                val target = try { java.nio.file.Files.readSymbolicLink(fd.toPath()).toString() } catch (e: Exception) { continue }
                if (movie.matches(target)) return MovieSignal("file", File(target).name, target.substringAfterLast('.').lowercase())
            }
        }
        return null
    }

    fun cpu(pids: List<Int>): Long = pids.sumOf { pid ->
        try {
            val stat = File("/proc/$pid/stat").readText().substringAfterLast(") ").split(' ')
            stat[11].toLong() + stat[12].toLong()
        } catch (e: Exception) {
            0L
        }
    }
}

/** Movies Wine says it plays: DirectShow graph and MCI start/stop lines of the game's log. */
private class MovieLog(private val file: File) {
    private var offset = 0L
    private var graphs = HashSet<String>()
    private var name = ""
    private val run = Regex("(?:MediaControl_Run|filter_graph_Run)\\W+\\(?(0x)?([0-9A-Fa-f]{6,})")
    private val stop = Regex("(?:MediaControl_Stop|filter_graph_Stop|FilterGraph2_Release|filter_graph_destroy)\\W+\\(?(0x)?([0-9A-Fa-f]{6,})")
    private val render = Regex("(?:RenderFile|AddSourceFilter|SourceFilter_Load|FileSource_Load)\\b.*?L\"([^\"]+\\.\\w{2,4})\"")

    fun signal(): MovieSignal? {
        if (file.length() > offset) {
            RandomAccessFile(file, "r").use { f ->
                f.seek(offset)
                val bytes = ByteArray(minOf(f.length() - offset, 4_000_000L).toInt())
                f.readFully(bytes)
                offset += bytes.size
                for (line in String(bytes, Charsets.ISO_8859_1).lineSequence()) {
                    render.find(line)?.let { name = it.groupValues[1].substringAfterLast('\\').substringAfterLast('/') }
                    run.find(line)?.let { graphs.add(it.groupValues[2]) }
                    stop.find(line)?.let { graphs.remove(it.groupValues[2]) }
                }
            }
        }
        return if (graphs.isNotEmpty() && name.isNotEmpty()) MovieSignal("wine", name, name.substringAfterLast('.').lowercase()) else null
    }
}

fun main(args: Array<String>) {
    fun option(name: String): String? = args.indexOf(name).let { if (it >= 0) args.getOrNull(it + 1) else null }
    val out = File(option("--out") ?: "testlab-out").apply { mkdirs() }
    val minutes = option("--minutes")?.toDouble() ?: 5.0
    val prefix = option("--prefix") ?: System.getenv("WINEPREFIX").orEmpty()
    val screen = Screen()
    val processes = Processes(prefix)
    val movieLog = option("--movie-log")?.let { MovieLog(File(it)) }
    var full: BufferedImage? = null
    val reader: TextReader? = LabReader.create()
    val player = AutoPlayer(reader, PlayerOptions(stopAfterStoryMovie = "--all" !in args, engine = option("--engine")),
        ocrFrame = { full?.let { screen.frame(it, 1280) } })

    val timeline = File(out, "timeline.txt").printWriter()
    val start = System.currentTimeMillis()
    fun log(text: String) {
        val line = "%7.1f %s".format((System.currentTimeMillis() - start) / 1000.0, text)
        println(line)
        timeline.println(line)
        timeline.flush()
    }
    var shots = 0
    val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    fun shot(tag: String) {
        val image = full ?: return
        val file = File(out, "%04d-%s.png".format((System.currentTimeMillis() - start) / 1000, tag))
        if (shots < 150) writer.execute { ImageIO.write(image, "png", file) }
        shots++
    }

    var stage = Stage.STARTING
    var seen = false
    var lastShot = 0L
    var pids = emptyList<Int>()
    var lastScan = 0L
    var gone = 0
    var storyAt = -1.0
    var steps = 0
    var previousCpu = 0L
    var cpuAt = 0L
    var cpu = -1.0
    log("player started, reader: ${reader != null}")
    while (System.currentTimeMillis() - start < minutes * 60_000) {
        val now = System.currentTimeMillis()
        if (now - lastScan > 1000) {
            pids = processes.games()
            lastScan = now
            gone = if (pids.isEmpty()) gone + 1 else 0
            val ticks = processes.cpu(pids)
            if (cpuAt > 0) cpu = (ticks - previousCpu) * 10.0 * 100 / (now - cpuAt)
            previousCpu = ticks
            cpuAt = now
        }
        val alive = gone < 4 || now - start < 20_000
        full = screen.grab()
        val frame = screen.frame(full!!, 320)
        if (!seen && pids.isNotEmpty() && !Thumb.of(frame).isBlank) seen = true
        val movie = movieLog?.signal() ?: processes.openMovie(pids)
        val step = player.step(frame, Signals(now - start, seen, alive, movie, cpu = cpu))
        steps++
        if (step.stage != stage) {
            stage = step.stage
            log("stage $stage")
            shot("stage-$stage")
            if (stage == Stage.STORY && storyAt < 0) storyAt = (now - start) / 1000.0
        }
        step.note?.let {
            log(it)
            shot("note")
        }
        if (now - lastShot > 10_000) {
            shot("t")
            lastShot = now
        }
        if (!alive) {
            log("the game is gone")
            break
        }
        if (step.stage == Stage.FINISHED) break
        for (act in step.acts) screen.act(act)
        Thread.sleep(step.waitMs)
    }
    for (key in listOf(KeyEvent.VK_CONTROL)) screen.robot.keyRelease(key)
    player.finish(System.currentTimeMillis() - start)
    shot("end")
    writer.shutdown()
    writer.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)
    val movies = player.movies.joinToString { "${it.name}[${it.source}/${it.stage}]=${it.verdict}" }
    val summary = "RESULT stage=$stage storyAt=$storyAt seconds=${(System.currentTimeMillis() - start) / 1000} " +
        "choices=${player.choices} textScreens=${player.textScreens} steps=$steps movies=[$movies]"
    log(summary)
    File(out, "result.txt").writeText(summary + "\n")
    player.close()
    reader?.close()
    timeline.close()
    System.exit(0)
}

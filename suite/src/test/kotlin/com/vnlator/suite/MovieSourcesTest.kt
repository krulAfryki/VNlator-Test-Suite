package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class MovieSourcesTest {
    @get:Rule val folder = TemporaryFolder()

    private var now = 1000L
    private val log = MovieLog { now }
    private fun quartz(function: String, args: String) = log.onLine("100.000:00e8:00ec:trace:quartz:$function $args")

    @Test fun directShowMovieFromOpenToEnd() {
        quartz("FilterGraph2_RenderFile", """(0001/0002)->(L"C:\\game\\opening.mpg", (null))""")
        assertNull("not running yet", log.signal())
        quartz("MediaControl_Run", "graph 0001.")
        repeat(31) { now += 33; quartz("vmr_render", "filter 0005, sample 0006.") }
        val movie = log.signal()!!
        assertEquals("wine", movie.source)
        assertEquals("opening.mpg", movie.name)
        assertEquals("DirectShow, 30 fps", movie.format)
        quartz("MediaEventSink_Notify", "graph 0001, code 0x1, param1 0, param2 0.")
        assertNull(log.signal())
        // Started over: an animation.
        quartz("MediaControl_Run", "graph 0001.")
        assertEquals("animation", log.signal()!!.source)
    }

    @Test fun soundAndRegistrationAreNoMovies() {
        log.onLine("100.000:00e8:00ec:trace:reg:NtOpenKeyEx (0x0,L\"movie.mpg\")")
        log.onLine("INFO GST_PLUGIN_LOADING registering element \"theoradec\"")
        quartz("FilterGraph2_RenderFile", """(0003/0004)->(L"C:\\game\\bgm01.ogg", (null))""")
        quartz("MediaControl_Run", "graph 0003.")
        log.onLine("100.000:00e8:00ec:trace:mci:mciSendStringW (L\"open \\\"C:\\\\game\\\\voice.wav\\\" alias v\", 0000, 0, 0000)")
        log.onLine("100.000:00e8:00ec:trace:mci:mciSendStringW (L\"play v\", 0000, 0, 0000)")
        assertNull(log.signal())
    }

    @Test fun otherApis() {
        log.onLine("100.000:00e8:00ec:trace:mci:mciSendStringW (L\"open \\\"C:\\\\game\\\\op.avi\\\" type avivideo alias mov\", 0000, 0, 0000)")
        log.onLine("100.000:00e8:00ec:trace:mci:mciSendStringW (L\"play mov notify\", 0000, 0, 0000)")
        assertEquals(MovieSignal("wine", "op.avi", "MCI"), log.signal())
        log.onLine("100.000:00e8:00ec:trace:mci:mciSendStringW (L\"close mov\", 0000, 0, 0000)")
        assertNull(log.signal())
        log.onLine("100.000:00e8:00ec:trace:wmvcore:reader_Open reader 0009, url L\"ed.wmv\", callback 0001.")
        log.onLine("100.000:00e8:00ec:trace:wmvcore:reader_Start reader 0009, start 0, duration 0.")
        assertEquals("ed.wmv", log.signal()!!.name)
        log.onLine("100.000:00e8:00ec:trace:wmvcore:reader_Stop reader 0009.")
        log.onLine("100.000:00e8:00ec:trace:mfplat:source_resolver_CreateObjectFromURL 0007, L\"logo.mp4\", 0x1, 0, 0, 0.")
        log.onLine("100.000:00e8:00ec:trace:mf:mfsession_Start 0008, (null), <empty>.")
        assertEquals("Media Foundation", log.signal()!!.format)
        log.onLine("100.000:00e8:00ec:trace:mf:mfsession_Close 0008.")
        assertNull(log.signal())
    }

    private fun fd(pid: Int, number: Int, target: String, position: Long) {
        val fds = File(folder.root, "$pid/fd").apply { mkdirs() }
        val link = File(fds, "$number").toPath()
        if (!Files.isSymbolicLink(link)) Files.createSymbolicLink(link, File(target).toPath())
        File(folder.root, "$pid/fdinfo").apply { mkdirs() }.resolve("$number").writeText("pos:\t$position\nflags:\t0100000\n")
    }

    @Test fun anOpenFileThatIsReadIsAMovie() {
        val files = OpenMovies(root = folder.root)
        fd(7, 3, "/game/data.arc", 5)
        fd(7, 4, "/game/Movie/op.ogv", 0)
        files.poll(listOf(7, 99), 0)
        for (i in 1..20) {
            fd(7, 4, "/game/Movie/op.ogv", i * 100_000L)
            files.poll(listOf(7), i * 500L)
        }
        assertEquals(MovieSignal("file", "op.ogv", OpenMovies.OWN_PLAYER), files.signal)
        files.poll(listOf(7), 20_000)
        assertNull("held open and not read", files.signal)
        // Read from the start over and over: a background.
        for ((i, position) in listOf(900_000L, 100L, 900_000L, 100L).withIndex()) {
            fd(7, 4, "/game/Movie/op.ogv", position)
            files.poll(listOf(7), 21_000 + i * 500L)
        }
        assertEquals("animation", files.signal!!.source)
        File(folder.root, "7/fd/4").delete()
        files.poll(listOf(7), 30_000)
        assertNull(files.signal)
    }

    @Test fun aFileReadAtOnceIsSeen() {
        val files = OpenMovies(root = folder.root)
        files.read("/game/Movie/op.ogv", 1000)
        files.poll(listOf(7), 1400)
        assertEquals(MovieSignal("file", "op.ogv", OpenMovies.OWN_PLAYER), files.signal)
        files.poll(listOf(7), 3500)
        assertNull(files.signal)
        // Looking through the folder is not playing.
        for (name in listOf("a", "b", "c")) files.read("/game/Movie/$name.ogv", 10_000)
        files.poll(listOf(7), 10_100)
        assertNull(files.signal)
        for (i in 0..3) files.read("/game/Movie/bg.ogv", 20_000 + i * 6000L)
        files.poll(listOf(7), 38_100)
        assertEquals("animation", files.signal!!.source)
    }

    @Test fun theJudgeForgetsAnAnimation() {
        val judge = MovieJudge()
        var t = 0L
        fun see(source: String) {
            t += 200
            val picture = Canvas().scenery((t / 200).toInt()).frame()
            judge.observe(Thumb.of(picture), Signals(t, true, true, MovieSignal(source, "sky.mpg", "DirectShow")), Stage.STORY)
        }
        repeat(60) { see("wine") }
        assertTrue(judge.results.isNotEmpty())
        repeat(3) { see("animation") }
        assertTrue(judge.results.isEmpty())
        assertTrue(!judge.running)
    }
}

package com.vnlator.suite

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

/** The report of a run and the zip it is packed into. */
class ReportTest {
    @get:Rule val folder = TemporaryFolder()

    private fun game(title: String, outcome: Outcome = Outcome.PLAYS, vndb: String = "", movies: List<MovieResult> = emptyList()) =
        GameReport(title, vndb, "KiriKiri", "D:\\Users\\Maria\\Games\\$title\\game.exe", "box", outcome,
            if (outcome == Outcome.PLAYS) "" else "crash in C:\\Users\\Maria\\My Games\\x\\plugin.dll, mail maria@example.com",
            "FEXCore", 2, 600, Stage.STORY, 3, 40, MoviesInFiles.YES, movies, 58.4, 30.0, listOf("err: /storage/emulated/0/Maria Games/a.wmv"),
            listOf(TimelineEvent(1.5, "start")))

    private val movie = MovieResult("movie/op.wmv", "WMV", "wine", MovieVerdict.PLAYED, 90.0, 29.9, Stage.INTRO, 5000)

    private fun report(vararg games: GameReport, date: String = "2026-12-24T13:00:00Z") =
        TestReport(DeviceInfo("Phone X", "SM8550", "Adreno 740", "14"), AppBuild("90", "abcdef123", "set 70"), date, date, games.toList())

    @Test fun reportKeepsEverythingThroughJson() {
        val report = report(game("Muv \"Luv\"\nΩ", movies = listOf(movie)), game("B", Outcome.CRASHED))
        val back = TestReport.fromJson(report.toJson())!!
        assertEquals("Muv \"Luv\" Ω", back.games[0].title)
        assertEquals(report.games[1], back.games[1])
        assertEquals(report.device, back.device)
        assertEquals(report.games[0].movies, back.games[0].movies)
        assertNull(TestReport.fromJson("{\"schema\":2,\"games\":[]}"))
        assertNull(TestReport.fromJson("[1,2"))
        assertNull(GameReport.fromJson("{}"))
        assertNull(TestReport.fromJson("[".repeat(100_000)))
    }

    @Test fun textAndSummaryNameTheBrokenFirst() {
        val report = report(game("Works", movies = listOf(movie)), game("Dies", Outcome.CRASHED),
            game("Black", movies = listOf(movie.copy(verdict = MovieVerdict.BLACK))))
        val text = report.text()
        assertTrue(text.indexOf("BROKEN     Dies") in 0 until text.indexOf("PROBLEM    Black"))
        assertTrue(text.indexOf("PROBLEM    Black") < text.indexOf("OK         Works"))
        assertFalse(text.contains("maria@example.com"))
        assertTrue(report.summary().startsWith("3 games: 1 work, 1 with problems, 1 broken"))
    }

    @Test fun zipIsRedactedAndLimited() {
        val log = folder.newFile("game.txt")
        log.bufferedWriter().use { out -> repeat(200_000) { out.write("line $it TOKEN=abc123 someone@example.com\n") } }
        val shot = folder.newFile("title.png").apply { writeBytes(ByteArray(3000)) }
        val report = report(game("Works"), game("Dies", Outcome.CRASHED))
        val zip = File(folder.root, "out/" + ReportZip.fileName(report))
        assertEquals("VNlator-test-2026-12-24_13-00.zip", zip.name)
        ReportZip.write(zip, report, listOf(GameFiles("Works", listOf(log), listOf(shot)),
            GameFiles("Dies", listOf(log), emptyList(), mapOf("settings/shortcut.desktop" to "PASSWORD=hunter2"))),
            ReportZip.Limits(total = 3L shl 20, logMax = 1L shl 20, logMin = 1L shl 20))
        ZipFile(zip).use { z ->
            val names = z.entries().toList().map { it.name }
            assertEquals(listOf("report.json", "report.txt", "games/02_Dies/settings/shortcut.desktop", "games/01_Works/screenshots/title.png",
                "games/02_Dies/game.txt", "games/01_Works/game.txt"), names)
            fun read(name: String) = String(z.getInputStream(z.getEntry(name)).readBytes())
            val text = read("games/01_Works/game.txt")
            assertTrue(text.startsWith("line 0 TOKEN=<hidden> <email>\n"))
            assertTrue(text.contains("bytes left out"))
            assertTrue(text.endsWith("line 199999 TOKEN=<hidden> <email>\n"))
            assertTrue(text.length < 1_300_000)
            assertFalse(read("games/02_Dies/settings/shortcut.desktop").contains("hunter2"))
            assertFalse(read("report.json").contains("maria@"))
        }
        ReportZip.write(zip, report, listOf(GameFiles("Works", listOf(log))), ReportZip.Limits(total = 1000))
        ZipFile(zip).use { assertNotNull(it.getEntry("left-out.txt")) }
    }
}

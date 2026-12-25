package com.vnlator.suite

import java.util.Locale

/** One line of a game's timeline, [seconds] after its first start. */
data class TimelineEvent(val seconds: Double, val text: String)

data class DeviceInfo(val model: String = "", val soc: String = "", val gpu: String = "", val android: String = "")

data class AppBuild(val build: String = "", val commit: String = "", val patches: String = "")

/** How one game did; [title] is the shortcut's name, [vndb] "v123" or empty, [setup] the setting that was used last. */
data class GameReport(
    val title: String,
    val vndb: String = "",
    val engine: String = "",
    val exe: String = "",
    val container: String = "",
    val outcome: Outcome = Outcome.NOT_TESTED,
    val reason: String = "",
    val setup: String = "",
    val starts: Int = 1,
    val seconds: Int = 0,
    val stage: Stage = Stage.STARTING,
    val choices: Int = 0,
    val textScreens: Int = 0,
    val moviesInFiles: MoviesInFiles = MoviesInFiles.UNKNOWN,
    val movies: List<MovieResult> = emptyList(),
    val fpsAvg: Double = 0.0,
    val fpsMin: Double = 0.0,
    val problems: List<String> = emptyList(),
    val timeline: List<TimelineEvent> = emptyList()
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "title" to title, "vndb" to vndb, "engine" to engine, "exe" to exe, "container" to container,
        "outcome" to outcome.name, "reason" to reason, "setup" to setup, "starts" to starts, "seconds" to seconds,
        "stage" to stage.name, "choices" to choices, "textScreens" to textScreens, "moviesInFiles" to moviesInFiles.name,
        "movies" to movies.map {
            linkedMapOf("name" to it.name, "format" to it.format, "source" to it.source, "verdict" to it.verdict.name,
                "seconds" to round(it.seconds), "changesPerSecond" to round(it.changesPerSecond), "stage" to it.stage.name, "atMs" to it.atMs)
        },
        "fps" to linkedMapOf("avg" to round(fpsAvg), "min" to round(fpsMin)),
        "problems" to problems,
        "timeline" to timeline.map { linkedMapOf("t" to round(it.seconds), "text" to it.text) })

    fun toJson(): String = Json.write(toMap())

    companion object {
        private fun round(v: Double) = Math.round(v * 100) / 100.0

        /** Tolerant of missing fields; texts are cut and cleaned, lists limited. Null without a title. */
        fun fromMap(map: Map<*, *>): GameReport? {
            val title = map.str("title").ifEmpty { return null }
            val fps = map["fps"] as? Map<*, *> ?: emptyMap<Any, Any>()
            return GameReport(
                title, map.str("vndb", 12), map.str("engine", 80), map.str("exe", 200), map.str("container", 80),
                enumOr(map["outcome"], Outcome.NOT_TESTED), map.str("reason", 500), map.str("setup", 300),
                map.int("starts"), map.int("seconds"), enumOr(map["stage"], Stage.STARTING), map.int("choices"), map.int("textScreens"),
                enumOr(map["moviesInFiles"], MoviesInFiles.UNKNOWN),
                map.maps("movies", 100).map {
                    MovieResult(it.str("name"), it.str("format", 40), it.str("source", 40), enumOr(it["verdict"], MovieVerdict.UNCLEAR),
                        it.num("seconds"), it.num("changesPerSecond"), enumOr(it["stage"], Stage.STARTING), it.long("atMs"))
                },
                fps.num("avg"), fps.num("min"), map.strings("problems", 40, 300),
                map.maps("timeline", 2000).map { TimelineEvent(it.num("t"), it.str("text", 500)) })
        }

        fun fromJson(json: String): GameReport? = try {
            (Json.parse(json) as? Map<*, *>)?.let(::fromMap)
        } catch (e: Json.Error) {
            null
        }
    }
}

/** A whole run; [started] and [ended] are ISO 8601 (UTC). */
data class TestReport(val device: DeviceInfo, val app: AppBuild, val started: String, val ended: String, val games: List<GameReport>) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "schema" to SCHEMA,
        "device" to linkedMapOf("model" to device.model, "soc" to device.soc, "gpu" to device.gpu, "android" to device.android),
        "app" to linkedMapOf("build" to app.build, "commit" to app.commit, "patches" to app.patches),
        "started" to started, "ended" to ended, "games" to games.map { it.toMap() })

    fun toJson(): String = Json.write(toMap(), indent = true)

    /** Broken games first, then the ones with smaller problems, then what works. */
    fun sorted(): List<GameReport> = games.sortedWith(compareBy({ rank(it) }, { it.title.lowercase(Locale.ROOT) }))

    /** A table for reading in a chat (report.txt). */
    fun text(): String {
        val out = StringBuilder()
        out.append("VNlator test run ${started} - ${ended}\n")
        out.append("Phone: ${device.model}, ${device.soc}, GPU ${device.gpu}, Android ${device.android}\n")
        out.append("App: build ${app.build} ${app.commit}, patches ${app.patches}\n")
        out.append(summary()).append("\n\n")
        out.append(row("Result", "Game", "Movies", "Stage", "Min", "FPS")).append('\n')
        for (game in sorted()) out.append(row(word(game), game.title, movieWord(game), game.stage.name.lowercase(Locale.ROOT),
            String.format(Locale.ROOT, "%.1f", game.seconds / 60.0),
            if (game.fpsAvg > 0) String.format(Locale.ROOT, "%.0f", game.fpsAvg) else "-")).append('\n')
        for (game in sorted()) {
            out.append("\n== ${game.title} [${word(game)}]\n")
            val facts = listOf(game.engine, game.vndb, game.exe, game.setup).filter { it.isNotEmpty() }
            if (facts.isNotEmpty()) out.append(facts.joinToString(", ")).append('\n')
            if (game.reason.isNotEmpty()) out.append("Why: ${game.reason}\n")
            out.append("Starts ${game.starts}, choices ${game.choices}, text screens ${game.textScreens}, movies in files: ${filesWord(game)}\n")
            for (m in game.movies) out.append("  movie ${m.name} (${m.format}, ${m.source}): ${m.verdict.name}" +
                String.format(Locale.ROOT, ", %.0f s, %.0f pictures/s", m.seconds, m.changesPerSecond) + "\n")
            for (p in game.problems) out.append("  ! $p\n")
        }
        return VnLogText.redact(out.toString())
    }

    /** Short lines for the popup at the end of a run. */
    fun summary(): String {
        val works = games.count { testStatus(it) == TestStatus.WORKS }
        val minor = games.filter { testStatus(it) == TestStatus.MINOR }
        val broken = games.filter { testStatus(it) == TestStatus.BROKEN }
        val untested = games.size - works - minor.size - broken.size
        val out = StringBuilder("${games.size} games: $works work, ${minor.size} with problems, ${broken.size} broken")
        if (untested > 0) out.append(", $untested not tested")
        for (game in broken + minor) out.append("\n${word(game)}: ${game.title}").append(game.reason.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty())
        return out.toString()
    }

    companion object {
        const val SCHEMA = 1

        fun fromMap(map: Map<*, *>): TestReport? {
            if (map.int("schema") != SCHEMA) return null
            val d = map["device"] as? Map<*, *> ?: emptyMap<Any, Any>()
            val a = map["app"] as? Map<*, *> ?: emptyMap<Any, Any>()
            return TestReport(DeviceInfo(d.str("model", 80), d.str("soc", 80), d.str("gpu", 80), d.str("android", 40)),
                AppBuild(a.str("build", 40), a.str("commit", 60), a.str("patches", 80)),
                map.str("started", 40), map.str("ended", 40), map.maps("games", 500).mapNotNull(GameReport::fromMap))
        }

        fun fromJson(json: String): TestReport? = try {
            (Json.parse(json) as? Map<*, *>)?.let(::fromMap)
        } catch (e: Json.Error) {
            null
        }

        private fun rank(game: GameReport) = when (testStatus(game)) {
            TestStatus.BROKEN -> 0
            TestStatus.MINOR -> 1
            TestStatus.NOT_TESTED -> 2
            TestStatus.WORKS -> 3
        }

        private fun word(game: GameReport) = when (testStatus(game)) {
            TestStatus.WORKS -> "OK"
            TestStatus.MINOR -> "PROBLEM"
            TestStatus.BROKEN -> "BROKEN"
            TestStatus.NOT_TESTED -> "NOT TESTED"
        }

        /** A movie that was seen counts for more than a search of the folder that found none. */
        private fun filesWord(game: GameReport) =
            if (game.moviesInFiles == MoviesInFiles.NONE_FOUND && game.movies.isNotEmpty()) "none found, ${game.movies.size} seen"
            else game.moviesInFiles.name

        private fun movieWord(game: GameReport) = when (movieState(game)) {
            MovieState.WORKS -> "play"
            MovieState.BROKEN -> "BROKEN"
            MovieState.NONE -> "none"
            MovieState.UNKNOWN -> "not seen"
        }

        private fun row(vararg cells: String): String {
            val widths = intArrayOf(10, 34, 8, 8, 5, 4)
            return cells.withIndex().joinToString(" ") { (i, c) -> c.take(widths[i]).padEnd(widths[i]) }.trimEnd()
        }
    }
}

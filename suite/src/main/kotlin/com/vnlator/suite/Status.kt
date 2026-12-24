package com.vnlator.suite

/** What the library shows about a game. */
enum class TestStatus { WORKS, MINOR, BROKEN, NOT_TESTED }

/** Whether the game's movies play; NONE: it has none. */
enum class MovieState { WORKS, BROKEN, NONE, UNKNOWN }

private val BAD_MOVIES = setOf(MovieVerdict.BLACK, MovieVerdict.WHITE, MovieVerdict.FROZEN, MovieVerdict.CRASHED)

fun movieState(game: GameReport): MovieState = when {
    game.movies.any { it.verdict in BAD_MOVIES } -> MovieState.BROKEN
    game.movies.any { it.verdict == MovieVerdict.PLAYED || it.verdict == MovieVerdict.STUTTER } -> MovieState.WORKS
    game.movies.isEmpty() && game.moviesInFiles == MoviesInFiles.NONE_FOUND -> MovieState.NONE
    else -> MovieState.UNKNOWN
}

/** Broken: it does not start, shows nothing, crashes or hangs. Minor: it starts but something is wrong or unfinished. */
fun testStatus(game: GameReport): TestStatus = when (game.outcome) {
    Outcome.NOT_TESTED -> TestStatus.NOT_TESTED
    Outcome.NO_START, Outcome.NO_PICTURE, Outcome.CRASHED, Outcome.HUNG -> TestStatus.BROKEN
    Outcome.STARTS, Outcome.REACHES_TITLE -> TestStatus.MINOR
    Outcome.PLAYS -> if (movieState(game) == MovieState.BROKEN || game.movies.any { it.verdict == MovieVerdict.STUTTER }) TestStatus.MINOR
        else TestStatus.WORKS
}

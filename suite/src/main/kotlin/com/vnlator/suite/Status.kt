package com.vnlator.suite

/** YES: movie files in the game folder. PROBABLY: names or signatures of movies inside archives. UNKNOWN: gave up. */
enum class MoviesInFiles {
    YES, PROBABLY, NONE_FOUND, UNKNOWN;

    companion object {
        /** From [com.winlator.cmod.suite.MovieFacts.state], which names the answer FOUND or MAYBE. */
        fun of(state: String) = when (state) {
            "FOUND", "YES" -> YES
            "MAYBE", "PROBABLY" -> PROBABLY
            "NONE_FOUND" -> NONE_FOUND
            else -> UNKNOWN
        }
    }
}

/** What the library shows about a game. */
enum class TestStatus { WORKS, MINOR, BROKEN, NOT_TESTED }

/** Whether the game's movies play; NONE: it has none. */
enum class MovieState { WORKS, BROKEN, NONE, UNKNOWN }

/** The word of the public list ("works", "minor", "broken"); anything else is not tested. */
fun statusOf(word: String): TestStatus = when (word) {
    "works" -> TestStatus.WORKS
    "minor" -> TestStatus.MINOR
    "broken" -> TestStatus.BROKEN
    else -> TestStatus.NOT_TESTED
}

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

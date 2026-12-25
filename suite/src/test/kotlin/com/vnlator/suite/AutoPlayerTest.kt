package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPlayerTest {
    @Test fun playsToTheStoryMovieWithoutReading() {
        val game = SyntheticGame()
        val player = AutoPlayer()
        val time = game.play(player)
        assertEquals("the first entry of the title", listOf(0), game.clickedTitle)
        assertFalse(game.saved)
        assertTrue("choice taken", game.choice >= 0)
        assertEquals(MovieVerdict.PLAYED, player.movies.single().verdict)
        assertEquals(Stage.STORY, player.movies.single().stage)
        assertTrue("text screens ${player.textScreens}", player.textScreens >= 3)
        assertTrue("took $time ms", time < 120_000)
    }

    @Test fun neverPicksTheLastEntryUnread() {
        val game = SyntheticGame(darkStart = true)
        game.play(AutoPlayer(), 150_000)
        assertFalse("clicked ${game.clickedTitle}", 2 in game.clickedTitle)
        assertTrue("story reached", game.line > 0)
    }

    @Test fun judgesAMovieOnTheWay() {
        val game = SyntheticGame(movieBeforeStory = true)
        val player = AutoPlayer(options = PlayerOptions(stopAfterStoryMovie = false))
        game.play(player, 90_000)
        assertEquals(MovieVerdict.PLAYED, player.movies.first().verdict)
    }

    @Test fun choosesByWords() {
        val game = SyntheticGame()
        val reader = object : TextReader {
            override fun read(frame: Frame): List<TextBox> = when (game.screen) {
                "title" -> listOf(
                    TextBox("つづきから", 0.42f, 0.45f, 0.58f, 0.53f, 1f),
                    TextBox("はじめから", 0.42f, 0.60f, 0.58f, 0.68f, 1f),
                    TextBox("終了", 0.45f, 0.75f, 0.55f, 0.83f, 1f)
                )
                else -> emptyList()
            }
        }
        // The entry in the middle is the new game here: the fake game calls it "load".
        val player = AutoPlayer(reader, ocrExecutor = java.util.concurrent.Executor { it.run() })
        game.play(player, 30_000)
        println("clicked ${game.clickedTitle}")
        assertEquals(1, game.clickedTitle.first())
    }

    @Test fun clicksWhereCtrlDoesNotSkip() {
        for (two in listOf(false, true)) {
            val game = SyntheticGame(ctrlDead = true, twoClicks = two)
            val player = AutoPlayer()
            val time = game.play(player)
            assertTrue("two clicks $two: line ${game.line}, choice ${game.choice}", game.choice >= 0)
            assertTrue("learned ${player.learned}", player.learned.startsWith("skip=click"))
            assertTrue("took $time ms", time < 90_000)
        }
    }

    @Test fun remembersThatClickingWorked() {
        val game = SyntheticGame(ctrlDead = true)
        val time = game.play(AutoPlayer(options = PlayerOptions(learned = "skip=click")))
        assertTrue("took $time ms", game.choice >= 0 && time < 60_000)
    }

    @Test fun words() {
        assertEquals(2, PlayerWords.match("は じ め か ら", PlayerWords.normalize("はじめから")))
        assertEquals(2, PlayerWords.match("ＮＥＷ ＧＡＭＥ", PlayerWords.normalize("NEW GAME")))
        assertTrue(PlayerWords.match("NEW GAHE", PlayerWords.normalize("NEW GAME")) > 0)
        assertEquals(0, PlayerWords.match("Let us start again tomorrow, she said", PlayerWords.normalize("START")))
    }

    /** Umineko: two paragraphs over the whole screen, the last line of one is short. */
    @Test fun fullScreenTextIsNoChoice() {
        fun line(text: String, left: Float, top: Float, right: Float) = TextBox(text, left, top, right, top + 0.045f, 0.95f)
        val player = AutoPlayer()
        val first = line("聴診器を外しながら、年輩の医師は溜め息を漏らす。", 0.22f, 0.09f, 0.80f)
        val second = line("埃と甘ったるい異臭の入り混じった薄暗い書斎に、年", 0.22f, 0.17f, 0.80f)
        assertEquals(emptyList<TextBox>(), player.choiceBoxes(listOf(first, second, line("輩の男たちの姿はあった。", 0.19f, 0.225f, 0.48f))))
        assertEquals("two buttons", 2, player.choiceBoxes(listOf(line("行く", 0.45f, 0.3f, 0.55f), line("行かない", 0.43f, 0.45f, 0.57f))).size)
    }
}

package com.vnlator.suite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

/** What the player makes of the words of a screen: menus in one line, a story, slot and settings screens. */
class PlayerScreensTest {
    private fun box(text: String, x: Float, y: Float, w: Float = 0.08f, h: Float = 0.04f) =
        TextBox(text, x - w / 2, y - h / 2, x + w / 2, y + h / 2, 0.99f)

    /** A game of named screens: [boxes] is what is written on one, [react] the screen after an act. */
    private class Screens(var screen: String, val boxes: (String) -> List<TextBox>, val react: Screens.(Act) -> String = { screen }) {
        val sent = ArrayList<Pair<String, Act>>()
        private val seeds = HashMap<String, Int>()

        /** A part of the picture that is lit up, on top of the screen's own look. */
        var strip = false

        /** Set where the screens look much alike, as the lines of a story do. */
        var alike = false

        fun frame(): Frame {
            if (alike) {
                val n = screen.toInt()
                return Canvas().scenery(1).fill(0.05f + 0.09f * (n % 10), 0.76f, 0.13f + 0.09f * (n % 10), 0.86f, 0xFFFFFF).frame()
            }
            val k = seeds.getOrPut(screen) { seeds.size }
            // Every screen looks clearly unlike the one before it.
            val c = Canvas().scenery(k).fill(0f, 0f, 1f, 0.5f, listOf(0x101010, 0xE0E0E0, 0x903030, 0x309030)[k % 4])
            if (strip) c.fill(0.55f, 0.9f, 0.95f, 0.98f, 0xFFFFFF)
            return c.frame()
        }

        fun play(limit: Long = 60_000, player: AutoPlayer = player(), until: (AutoPlayer) -> Boolean = { false }): AutoPlayer {
            var t = 1000L
            while (t < limit && !until(player)) {
                val step = player.step(frame(), Signals(t, windowSeen = true, alive = true))
                for (act in step.acts) {
                    if (act is Act.Wait) continue
                    sent.add(screen to act)
                    screen = react(act)
                }
                t += step.waitMs.coerceAtLeast(100)
            }
            return player
        }

        fun player() = AutoPlayer(object : TextReader {
            // The whole picture only, not the enlarged bands of a closer look.
            override fun read(frame: Frame) = if (frame.width == 320) boxes(screen) else emptyList()
        }, ocrExecutor = Executor { it.run() })

        fun clicks(on: String) = sent.filter { it.first == on }.mapNotNull { it.second as? Act.Click }
    }

    private fun near(click: Act.Click, box: TextBox) = click.x in box.left..box.right && click.y in box.top..box.bottom

    private val line = TextBox("✽ Start ✽ Load ✽ System ✽ Exit ✽", 0.55f, 0.87f, 0.90f, 0.91f, 0.99f)

    @Test fun aMenuInOneLineIsOneBoxPerWord() {
        val words = WordSplit.split(line)
        assertEquals(listOf("Start", "Load", "System", "Exit"), words.map { it.text })
        assertTrue(words.zipWithNext().all { (a, b) -> a.right <= b.left })
        // Where the reader knows the places of the characters, they count.
        val known = TextBox("Load Exit", 0.1f, 0.5f, 0.9f, 0.55f, 1f)
        known.at = floatArrayOf(0.12f, 0.14f, 0.16f, 0.18f, 0.5f, 0.8f, 0.82f, 0.84f, 0.86f)
        val (load, exit) = WordSplit.split(known)
        assertTrue("$load", load.right < 0.25f)
        assertTrue("$exit", exit.left > 0.7f && exit.right <= 0.9f)

        fun split(text: String) = WordSplit.split(TextBox(text, 0.1f, 0.9f, 0.7f, 0.93f, 1f)).map { it.text }
        assertEquals(listOf("Backward", "Forward", "Close"), split("BackwardForwardClose"))
        assertEquals(listOf("Backward", "Forvard"), split("Backward Forvard"))
        assertEquals(listOf("New Game", "Continue"), split("New Game Continue"))
        assertEquals(listOf("NEWGAME", "CONTINUE"), split("NEWGAMECONTINUE"))
        assertEquals(listOf("START", "LOAD", "EXIT"), split("米START米LOAD米EXIT"))
        assertEquals(listOf("はじめから", "つづきから"), split("はじめから　つづきから"))
    }

    @Test fun sentencesAndSingleEntriesStayWhole() {
        for (text in listOf("Start the system and exit", "Load the old save file", "No data", "Load Data", "System Setting",
            "NEW GAME", "\"Exit. Start.\"", "終了しますか。", "Then we start again")) {
            val box = TextBox(text, 0.1f, 0.8f, 0.8f, 0.84f, 1f)
            assertEquals(listOf(box), WordSplit.split(box))
        }
        val downwards = TextBox("開始終了", 0.5f, 0.4f, 0.53f, 0.7f, 1f)
        assertEquals(listOf(downwards), WordSplit.split(downwards))
    }

    @Test fun startIsClickedInAMenuOfOneLine() {
        val game = Screens("title", { if (it == "title") listOf(line) else emptyList() }) { act -> if (act is Act.Click) "after" else screen }
        game.play(20_000) { game.screen == "after" }
        val click = game.clicks("title").single()
        assertTrue("Start: $click", near(click, WordSplit.split(line)[0]))
    }

    private val speech = listOf("He is finally letting me do the rounds alone.", "Then why don't we celebrate that today?",
        "I never thought that you would say so.", "Nothing is as quiet as this town at night.", "Let us go home before it gets dark.",
        "The last bus has left a while ago.")

    private fun dialogue(n: Int) = TextBox("\"${speech[n % speech.size]}\"", 0.2f, 0.77f, 0.8f, 0.82f, 0.99f)

    private fun talkingGame(toolbar: Boolean) = Screens("0", { s ->
        listOf(dialogue(s.toInt())) + if (toolbar) listOf(box("Skip", 0.6f, 0.93f), box("Auto", 0.68f, 0.93f),
            TextBox("BackwardForwardClose", 0.72f, 0.91f, 0.95f, 0.95f, 0.99f)) else emptyList()
    }) { act -> if (act is Act.Click || act is Act.Tap) "${screen.toInt() + 1}" else screen }

    @Test fun aTextWindowFoundByBlindClicksIsTheStory() {
        val game = talkingGame(toolbar = true)
        val player = game.play(20_000)
        assertEquals(Stage.STORY, player.stage)
        assertTrue("no search for buttons: ${game.sent}", game.sent.none { it.second is Act.Move })
        assertTrue("text screens ${player.textScreens}", player.textScreens >= 3)
    }

    @Test fun scenesThatChangeWithTheClicksAreNotWaitedFor() {
        val game = talkingGame(toolbar = true)
        val player = game.player()
        var waited = 0
        var steps = 0
        game.play(60_000, player) {
            steps++
            if (it.doing == "looking whether this is a movie") {
                waited++
                assertTrue("one new picture is not a movie", game.screen.toInt() >= 3)
            }
            false
        }
        assertTrue("waited $waited of $steps", waited < steps / 3)
        assertTrue("text screens ${player.textScreens}", player.textScreens >= 20)
    }

    @Test fun linesThatChangeWithTheClicksAreTheStory() {
        val game = talkingGame(toolbar = false)
        game.alike = true
        val player = game.play(120_000) { it.stage == Stage.STORY }
        assertEquals(Stage.STORY, player.stage)
    }

    /** The text appears while the pointer is already searching: the search ends. */
    @Test fun textReadWhileProbingEndsTheSearch() {
        var shown = false
        val game = Screens("0", { if (shown) listOf(box("Skip", 0.6f, 0.93f), box("Auto", 0.7f, 0.93f)) else emptyList() })
        val player = game.play(12_000)
        assertEquals("looking for buttons with the pointer", player.doing)
        shown = true
        game.strip = true
        var t = 12_000L
        while (t < 20_000 && player.stage != Stage.STORY) {
            val step = player.step(game.frame(), Signals(t, windowSeen = true, alive = true))
            t += step.waitMs.coerceAtLeast(100)
        }
        assertEquals(Stage.STORY, player.stage)
    }

    @Test fun warningsAndCopyrightAreNoStory() {
        val title = listOf(box("Start", 0.5f, 0.6f), box("Load", 0.5f, 0.68f), box("Exit", 0.5f, 0.76f))
        fun long(text: String) = listOf(TextBox(text, 0.15f, 0.75f, 0.85f, 0.8f, 0.99f))
        val notices = listOf(long("All characters in this game are over 18 years old."),
            long("This work is a fiction, any likeness is chance."), long("© 2005 Example Works. All rights reserved."))
        val game = Screens("0", { s -> s.toIntOrNull()?.let { notices.getOrNull(it) ?: title } ?: emptyList() }) { act ->
            if (act !is Act.Click) screen
            else if (screen == "3") "after"
            else "${screen.toIntOrNull()?.plus(1) ?: screen}"
        }
        val player = game.play(400_000) { game.screen == "after" }
        assertEquals("after", game.screen)
        assertTrue("start clicked: ${game.clicks("3")}", game.clicks("3").all { near(it, title[0]) })
        assertEquals(0, player.textScreens)
    }

    private fun slots(exit: Boolean) = (0..5).flatMap {
        val x = 0.25f + it % 2 * 0.5f
        val y = 0.25f + it / 2 * 0.2f
        listOf(box("NONE", x, y), box("No.${it + 1}", x, y + 0.05f))
    } + if (exit) listOf(box("Exit", 0.9f, 0.95f)) else emptyList()

    @Test fun aSlotScreenIsLeftAndItsEntryNotTakenAgain() {
        fun column(text: String, x: Float) = box(text, x, 0.65f, 0.035f, 0.14f)
        val title = listOf(column("旅立ち", 0.66f), column("覚書", 0.55f), column("設定", 0.44f), column("出口", 0.33f))
        val game = Screens("title", { if (it == "title") title else slots(exit = true) }) { act ->
            if (act !is Act.Click) screen
            else if (screen == "title") "load"
            else "title"
        }
        val player = game.play(60_000)
        assertEquals("no choice among the slots", 0, player.choices)
        assertEquals("the entry that opened it, once: ${game.clicks("title")}", 1, game.clicks("title").count { near(it, title[0]) })
        for (click in game.clicks("load")) assertTrue("closed with exit: $click", near(click, box("Exit", 0.9f, 0.95f)))
        assertTrue(game.clicks("load").isNotEmpty())
    }

    @Test fun aSlotScreenInTheStoryIsNoChoice() {
        val game = Screens("load", { if (it == "load") slots(exit = false) else emptyList() }) { act ->
            if (act is Act.RightClick) "after" else screen
        }
        val player = game.player()
        player.startInStory()
        game.play(10_000, player)
        assertEquals("after", game.screen)
        assertEquals(0, player.choices)
    }

    @Test fun aSettingsScreenIsLeftAndNoChoice() {
        val settings = listOf(box("SYSTEM SETTING", 0.5f, 0.1f, 0.3f), box("SOUND SETTING", 0.5f, 0.3f, 0.3f),
            box("AUTO MODE TEXT COLOR", 0.5f, 0.45f, 0.35f), box("Return", 0.9f, 0.95f))
        val game = Screens("settings", { if (it == "settings") settings else emptyList() }) { act ->
            if (act is Act.Click && near(act, settings.last())) "after" else screen
        }
        val player = game.player()
        player.startInStory()
        game.play(10_000, player)
        assertEquals("after", game.screen)
        assertEquals(0, player.choices)
    }

    @Test fun equalWordsAreNoChoiceAndNoSlotScreen() {
        val words = (0..3).map { box("EVERLIGHT", 0.5f, 0.2f + it * 0.12f, 0.2f) }
        assertTrue(ChoiceFinder().find(words, null, single = true).isEmpty())
        val game = Screens("side", { words })
        val player = game.player()
        player.startInStory()
        game.play(8000, player)
        assertEquals(0, player.choices)
        assertFalse("$player", player.lastBoxes.any { it.chosen })
    }

    /** A click low in the middle opens the save screen: after two times another way is taken. */
    @Test fun theInputThatOpensASaveScreenIsLeftOut() {
        var lines = 0
        var opened = 0
        val game = Screens("0", { if (it == "save") slots(exit = false) else emptyList() }) { act ->
            when {
                screen == "save" -> if (act is Act.RightClick) "${++lines}" else screen
                act is Act.Click && act.y > 0.8f -> "save".also { opened++ }
                act is Act.Click || act is Act.Tap && act.key == Key.ENTER -> "${++lines}"
                else -> screen
            }
        }
        val player = game.player()
        player.startInStory()
        game.play(90_000, player)
        assertTrue("opened $opened times", opened in 1..3)
        assertTrue("story went on: $lines", lines > 10)
    }

    @Test fun aLoadEntryReadWrongIsNotTakenForStart() {
        fun column(text: String, x: Float) = box(text, x, 0.65f, 0.035f, 0.14f)
        val boxes = listOf(column("覚善", 0.55f), column("設定", 0.44f), column("記録集", 0.33f), column("出口", 0.22f))
        val game = Screens("title", { boxes })
        val player = game.player()
        game.play(2000, player)
        assertNotEquals(boxes[0].centerX, player.unreadEntry(boxes)?.first)
    }
}

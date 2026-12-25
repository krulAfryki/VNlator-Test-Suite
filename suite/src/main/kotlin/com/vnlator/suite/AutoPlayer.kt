package com.vnlator.suite

import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

data class PlayerOptions(
    /** Say FINISHED as soon as a movie of the story has a verdict. */
    val stopAfterStoryMovie: Boolean = true,
    /** Engine id of core/VnEngine.kt, for [EngineSkip]. */
    val engine: String? = null,
    /** [AutoPlayer.learned] of an earlier start of this game. */
    val learned: String? = null
)

/** A piece of text the player sees, as fractions of the picture; [chosen] after it was clicked. For the overlay. */
data class SeenBox(val left: Float, val top: Float, val right: Float, val bottom: Float, val text: String, val chosen: Boolean = false)

/** Words of age warnings, copyright lines and the like, which are not the story. */
private val NOTICE = listOf("18", "COPYRIGHT", "RIGHTS RESERVED", "WARNING", "FICTI", "架空", "注意", "歳").map(PlayerWords::normalize)

/**
 * Plays a visual novel without a person. It never closes the game, never uses Alt+F4, never chooses save, load,
 * delete or a web page. [step] is called from one thread; text is read on a thread of its own.
 */
class AutoPlayer(
    private val reader: TextReader? = null,
    private val options: PlayerOptions = PlayerOptions(),
    /** A larger picture than [step] gets, for reading text; asked on the [step] thread. */
    private val ocrFrame: (() -> Frame?)? = null,
    ocrExecutor: Executor? = null
) : Player, AutoCloseable {

    override var stage = Stage.STARTING
        private set
    override var choices = 0
        private set
    override var textScreens = 0
        private set

    /** What is on the screen as far as the player knows; may be read from any thread. */
    @Volatile var lastBoxes: List<SeenBox> = emptyList()
        private set
    /** What the player is about, in a few words; may be read from any thread. */
    @Volatile var doing = "waiting for the picture"
        private set
    @Volatile private var handBack = false

    private val judge = MovieJudge()
    private val engine = EngineSkip.of(options.engine)
    val movies: List<MovieResult> get() = judge.results
    /** A movie is being judged: not the moment to end the game. */
    val judging: Boolean get() = judge.running
    private val animations = HashSet<String>()
    /** Samples in a row in which most of the picture changed. */
    private var sweeping = 0
    private var sweepThumb: Thumb? = null

    /** What worked in this game, for [PlayerOptions.learned] of its next start. */
    val learned: String
        get() = "skip=${if (clickMode || !useCtrl || ctrlFailures >= 2) "click" else "ctrl"}" +
            finder.learned?.let { ";choice=${it.first},${it.second}" }.orEmpty()


    private val ownExecutor: ExecutorService? = if (reader != null && ocrExecutor == null)
        Executors.newSingleThreadExecutor { Thread(it, "testlab-ocr").apply { isDaemon = true } } else null
    private val executor: Executor? = ocrExecutor ?: ownExecutor

    // The picture
    private var thumb: Thumb? = null
    private var lastFrame: Frame? = null
    private var anchor: Thumb? = null
    private var changedAt = 0L
    private var now = 0L
    private var startedAt = -1L
    private var blankSince = -1L

    // Text reading
    /** [era]: what was asked before a click or a hand-over is not about the screen any more. */
    private class Read(val key: Thumb, val boxes: List<TextBox>, val era: Int) { var seenAt = -1L }
    @Volatile private var era = 0
    @Volatile private var readResult: Read? = null
    @Volatile private var readBusy = false
    private var readSince = 0L
    private var readFailures = 0
    private var reads = 0
    /** Read before probing: asked for, and the count of readings at that moment (-1: not asked). */
    private var readWanted = false
    private var readsBeforeProbe = -1

    // What was done
    private var ctrlHeld = false
    private var useCtrl = true
    private var movieCutByCtrl = false
    private var notes = ArrayDeque<String>()
    private var quietUntil = 0L
    private var done = false
    private var movieSkip = 0

    // Intro and title
    private var introClicks = 0
    private var titleThumb: Thumb? = null
    private var titleAt = -1L
    private var titleEntry = 0
    /** Entries of the menu that led nowhere (as points), and the last menu seen. */
    private val failedEntries = ArrayList<Pair<Float, Float>>()
    private var chosenEntry: Pair<Float, Float>? = null
    private var menuKey: Thumb? = null
    private var menu: List<Area> = emptyList()
    /** The words of the menu when an entry was clicked, where it was, and the words that did nothing. */
    private var wordsBefore: Set<String> = emptySet()
    private var wordsNow: Set<String> = emptySet()
    private var clickedAt: Pair<Float, Float>? = null
    private val deadWords = ArrayList<String>()
    private var submenus = 0
    private var dialogEnters = 0
    /** How often the entry just chosen has been tried another way, its box, and whether it has to be checked. */
    private var retries = 0
    private var clickedBox: TextBox? = null
    /** Somebody played by hand: the story may be going on although no title was left by the player. */
    private var lostPlace = false
    private var titleChecking = false
    private var titleReturns = 0
    private var storyScreensAtStart = 0

    // Story
    private var progressAt = 0L
    private var countedAt = 0L
    private var progressThumb: Thumb? = null
    private var ladder = 0
    private var ctrlSince = 0L
    /** Lines gone by since Ctrl went down; [ctrlStalled]: it stood still, is that Ctrl or the story? */
    private var ctrlProgress = 0
    private var ctrlStalled = false
    private var ctrlFailures = 0
    private var clickMode = false
    private var clickModeCount = 0
    /** Clicking: the pause between two clicks follows what the game takes. */
    private var clickEvery = 300L
    private var clickOpen = false
    private var clicksUnanswered = 0
    private var clickDead = 0
    private var autoPressed = false
    private var toggleCheck: Thumb? = null
    private var toggleRight = false
    private var skipPressed = false
    private var sameSince = 0L
    private var sameThumb: Thumb? = null

    private class Choice(val key: Thumb, val words: String, var next: Int)
    private val choiceMemory = ArrayList<Choice>()
    private val finder = ChoiceFinder()
    /** Options that did nothing however often they were clicked, and the choice that is waiting for its answer. */
    private val deadChoices = HashSet<String>()
    private var answered: ChoiceGroup? = null
    /** A group that is not sure to be a choice: does it react to the pointer? */
    private class Check(val group: ChoiceGroup, var before: Thumb? = null, var moved: Boolean = false)
    private var check: Check? = null
    private var rightClicked: Thumb? = null
    private var rightClicks = 0

    private var probe: HoverProbe? = null
    private var probeDone: Thumb? = null

    private var dialogText: String? = null
    private var dialogTries = 0

    /** A line of dialogue seen while the story was not expected, the clicks so far then, and how often it changed. */
    private var talk: TextBox? = null
    private var talkClicks = 0
    private var talkChanges = 0

    /**
     * The story's own click or key, the one the screen last changed much after, how often that opened a save, load or
     * settings screen, and the inputs that are left out for it.
     */
    private var lastInput: Act? = null
    private var opener: Act? = null
    private var strays = 0
    private val avoided = ArrayList<Act>()

    init {
        for (part in options.learned.orEmpty().split(';')) {
            if (part == "skip=click") {
                clickMode = true
                ctrlFailures = 2
            }
            val at = part.removePrefix("choice=").takeIf { it != part }?.split(',')?.mapNotNull { it.toFloatOrNull() }
            if (at?.size == 2) finder.learned = at[0] to at[1]
        }
    }

    override fun step(frame: Frame?, signals: Signals): Step {
        now = signals.nowMs
        if (startedAt < 0) {
            startedAt = now
            changedAt = now
            progressAt = now
        }
        if (!signals.alive) {
            judge.finish(now, crashed = true)?.let { note(movieNote(it)) }
            return Step(stage, emptyList(), 1000, takeNote())
        }
        if (frame == null || !signals.windowSeen) {
            val acts = if (signals.dialog != null) dialog(signals.dialog) else emptyList()
            return Step(stage, acts, 500, takeNote())
        }
        lastFrame = frame
        if (handBack) {
            val acts = ArrayList<Act>()
            handedBack(acts)
            quietUntil = now + 500
            return Step(stage, acts, 500, takeNote())
        }
        val t = Thumb.of(frame)
        observe(t)
        if (stage == Stage.STARTING && !t.isBlank) {
            stage = Stage.INTRO
            note("first picture")
        }

        signals.movie?.let { if (it.source == "animation" && animations.add(it.name)) note("looping animation: ${it.name}") }
        if (signals.movie != null && !judge.running) movieCutByCtrl = ctrlHeld
        val verdict = judge.observe(t, signals, stage)
        if (verdict != null) {
            note(movieNote(verdict))
            // A movie known by the picture only is not proof enough to end the test there.
            // A movie that was gone at once says nothing: our own skip key may have ended it.
            val proof = if (verdict.source != "picture") verdict.verdict != MovieVerdict.UNCLEAR
            else verdict.verdict == MovieVerdict.PLAYED && verdict.seconds >= 15
            if (verdict.verdict == MovieVerdict.UNCLEAR && verdict.seconds < 9 && movieCutByCtrl) {
                useCtrl = false
                note("the skip key ended the movie: clicking through the story from here")
            }
            if (verdict.stage == Stage.STORY && proof && options.stopAfterStoryMovie) done = true
            // Skip it. A click in a free corner, not where a menu may be.
            movieSkip = 1
        }
        if (judge.running) {
            doing = "watching a movie"
            val acts = ArrayList<Act>()
            release(acts)
            probe = null
            progressAt = now
            return Step(stage, acts, 100, takeNote())
        }
        if (done) {
            doing = "done with this game"
            val acts = ArrayList<Act>()
            release(acts)
            stage = Stage.FINISHED
            return Step(stage, acts, 1000, takeNote())
        }
        if (movieSkip > 0) return skipMovie(signals)

        if (signals.dialog != null) return finishStep(dialog(signals.dialog), 1200)
        dialogText = null

        check?.let { return checkStep(it, t) }

        probe?.let { p ->
            // Words that arrive while probing are better than the probe; a screen that stays is read now and then.
            if (!p.choicesOnly && (stage == Stage.INTRO || stage == Stage.TITLE) && reader != null && readFailures < 3 &&
                now - readSince > 3000) text(t)
            val read = readResult
            if (!p.choicesOnly && read != null && (stage == Stage.INTRO || stage == Stage.TITLE) && ScreenAnalysis.similar(read.key, t, 0.1) &&
                (best(read.boxes, PlayerWords.NEW_GAME) != null || best(read.boxes, PlayerWords.LAUNCH) != null || textWindow(read.boxes))) {
                probe = null
            } else if (stage == Stage.STORY && read != null && ScreenAnalysis.similar(read.key, t, 0.2) && choices(read.boxes, t).any { it.score >= ChoiceFinder.STRONG }) {
                probe = null
            } else return probeStep(p, t)
        }

        if (now < quietUntil) return Step(stage, emptyList(), (quietUntil - now).coerceAtMost(300), takeNote())

        // Something big keeps moving: hands off until it is clear whether this is a movie.
        val moving = judge.movingFor(now)
        if (moving in 1..6000 && (stage != Stage.STORY || moving > 1500)) {
            val acts = ArrayList<Act>()
            release(acts)
            return Step(stage, acts, 150, takeNote())
        }

        if (reader != null && readFailures < 3) {
            val boxes = text(t)
            if (boxes == null) {
                // Wait for the reading, but not for ever: the story goes on with Ctrl held.
                if (readBusy && now - readSince < 10_000 && !(stage == Stage.STORY && ctrlHeld)) return Step(stage, emptyList(), 200, takeNote())
                // No probing and clicking before a new screen of the start or the title has been read.
                if ((stage == Stage.INTRO || stage == Stage.TITLE) && !t.isBlank && calmFor < 2500 && now - quietUntil < 5000) {
                    return Step(stage, emptyList(), 200, takeNote())
                }
            } else if (boxes.isNotEmpty()) {
                // Not the Start button of Wine's task bar.
                byWords(t, boxes.filterNot { it.centerY > 0.95f && it.centerX < 0.12f })?.let { return it }
            }
        }

        doing = when (stage) {
            Stage.STARTING -> "waiting for the picture"
            Stage.INTRO -> "looking for the title menu"
            Stage.TITLE -> "waiting for the menu entry to answer"
            Stage.STORY -> "reading through the story"
            Stage.FINISHED -> "done with this game"
        }
        return when (stage) {
            Stage.STARTING -> waitForPicture(t)
            Stage.INTRO -> intro(t)
            Stage.TITLE -> title(t)
            Stage.STORY -> story(t)
            Stage.FINISHED -> Step(stage, emptyList(), 1000, takeNote())
        }
    }

    /**
     * A person played by hand for a while. Pending plans are dropped and the screen is read afresh; movies, choices
     * and text screens counted so far stay. Safe from any thread; takes effect with the next [step].
     */
    fun reset() {
        handBack = true
    }

    private fun handedBack(acts: MutableList<Act>) {
        handBack = false
        ctrlHeld = false
        ctrlStalled = false
        clickOpen = false
        acts.add(Act.Release(Key.CTRL))
        probe = null
        probeDone = null
        check = null
        answered = null
        movieSkip = 0
        toggleCheck = null
        titleChecking = false
        talk = null
        talkChanges = 0
        lastInput = null
        opener = null
        retries = 0
        clickedAt = null
        clickedBox = null
        chosenEntry = null
        rightClicked = null
        dialogText = null
        quietUntil = now
        progressAt = now
        progressThumb = null
        sameThumb = null
        sameSince = now
        ladder = 0
        anchor = null
        era++
        lastBoxes = emptyList()
        menu = emptyList()
        menuKey = null
        failedEntries.clear()
        deadWords.clear()
        judge.inputSent(now)
        if (stage == Stage.TITLE) stage = Stage.INTRO
        lostPlace = stage == Stage.INTRO
        note("the game was handled by hand: looking again")
        doing = "looking at the screen again"
    }

    /** The game is over for the caller (time limit, stopped): settles a movie that was still running. */
    fun finish(nowMs: Long): List<MovieResult> {
        judge.finish(nowMs)
        return movies
    }

    override fun close() {
        ownExecutor?.shutdown()
        ownExecutor?.awaitTermination(10, TimeUnit.SECONDS)
    }

    // ---- picture and text ----

    private fun observe(t: Thumb) {
        val a = anchor
        if (a == null || ScreenAnalysis.changed(a, t, 20) > 0.006) {
            anchor = t
            changedAt = now
        }
        if (thumb?.let { ScreenAnalysis.changed(it, t, 20) > 0.15 } == true) opener = lastInput
        blankSince = if (t.isBlank) (if (blankSince < 0) now else blankSince) else -1
        thumb = t
    }

    private val calmFor get() = now - changedAt

    /** The text of this screen, or null while it is not read yet. */
    private fun text(t: Thumb): List<TextBox>? {
        val last = readResult?.takeIf { it.era == era }
        if (last != null) {
            if (ScreenAnalysis.similar(last.key, t, 0.02)) return seen(last.boxes)
            // A screen that never stands still (turning mills, falling petals): however long the reading took, the
            // words that are still where they were are good for a moment.
            if (last.seenAt < 0) last.seenAt = now
            if (now - last.seenAt < 1500 && ScreenAnalysis.similar(last.key, t, 0.2)) {
                val still = last.boxes.filter { ScreenAnalysis.changed(last.key, t, 40, Area(it.left, it.top, it.right, it.bottom)) < 0.35 }
                if (still.isNotEmpty() && still.size * 2 >= last.boxes.size) return seen(still)
            }
        }
        if (readBusy || t.isBlank) return null
        // New screen: read it when it stands still, or when it never does.
        val settled = readWanted || calmFor >= 600 || now - readSince > 5000
        // With Ctrl held the story is read now and then: a picture that never stands still may hide a choice.
        if (!settled || (stage == Stage.STORY && ctrlHeld && now - progressAt < 1200 && now - readSince < 3000)) return null
        val big = (if (ocrFrame != null) ocrFrame.invoke() else lastFrame) ?: return null
        val copy = Frame(big.width, big.height, big.pixels.copyOf())
        readBusy = true
        readWanted = false
        readSince = now
        reads++
        val asked = era
        // Clicking has not moved the start screen: look closer.
        val start = stage == Stage.INTRO
        val stubborn = start && introClicks >= 2 && calmFor >= 600
        executor?.execute {
            try {
                var boxes = reader!!.read(copy).flatMap(WordSplit::split)
                if (start && needsCloserLook(boxes, stubborn)) boxes = closerLook(copy, boxes)
                readResult = Read(t, boxes, asked)
            } catch (e: Exception) {
                readFailures++
            } finally {
                readBusy = false
            }
        }
        val fresh = readResult
        return if (fresh != null && fresh.key === t) seen(fresh.boxes) else null
    }

    private fun seen(boxes: List<TextBox>): List<TextBox> {
        val chosen = lastBoxes.filter { it.chosen }
        lastBoxes = boxes.map { b -> SeenBox(b.left, b.top, b.right, b.bottom, b.text, chosen.any { it.left == b.left && it.top == b.top }) }
        return boxes
    }

    /** A start screen without an entry to start with: a title whose words are only partly readable, or nothing at all. */
    private fun needsCloserLook(boxes: List<TextBox>, stubborn: Boolean): Boolean {
        if (best(boxes, PlayerWords.NEW_GAME) != null || best(boxes, PlayerWords.LAUNCH) != null) return false
        return stubborn || menuWords(boxes) > 0
    }

    /** The lower part, then the middle, enlarged and with the contrast stretched: pale and thin menus. */
    private fun closerLook(frame: Frame, boxes: List<TextBox>): List<TextBox> {
        val all = ArrayList(boxes)
        for ((from, to) in listOf(0.55f to 1f, 0.25f to 0.7f)) {
            val y0 = (frame.height * from).toInt()
            val y1 = (frame.height * to).toInt()
            val band = OcrImage.scale(frame, 0, y0, frame.width, y1, frame.width * 3 / 2, (y1 - y0) * 3 / 2)
            for (b in reader!!.read(ScreenAnalysis.stretch(band)).flatMap(WordSplit::split)) {
                val box = b.copy(top = from + b.top * (to - from), bottom = from + b.bottom * (to - from))
                if (all.none { it.left < box.centerX && box.centerX < it.right && it.top < box.centerY && box.centerY < it.bottom }) all.add(box)
            }
            if (best(all, PlayerWords.NEW_GAME) != null) break
        }
        return all
    }

    private fun menuWords(boxes: List<TextBox>) =
        listOf(PlayerWords.LOAD, PlayerWords.CONFIG, PlayerWords.EXIT, PlayerWords.EXTRA).count { best(boxes, it) != null }

    private fun best(boxes: List<TextBox>, words: List<String>): TextBox? {
        var found: TextBox? = null
        var score = 0
        // The order of the words is their rank; an exact hit beats a partial one.
        for ((rank, word) in words.withIndex()) for (box in boxes) {
            val m = PlayerWords.match(box.text, word)
            val s = if (m == 0) 0 else m * 1000 - rank
            if (s > score) {
                score = s
                found = box
            }
        }
        return found
    }

    private fun byWords(t: Thumb, boxes: List<TextBox>): Step? {
        val all = boxes.joinToString("") { PlayerWords.normalize(it.text) }
        wordsNow = boxes.map { PlayerWords.normalize(it.text) }.toSet()
        submenu(t, boxes)?.let { return it }
        val tools = textWindow(boxes)
        if (lostPlace) {
            // No menu of the start in sight and not the picture of the title: the person went on into the game.
            val menuSeen = menuWords(boxes) > 0 || best(boxes, PlayerWords.NEW_GAME) != null || best(boxes, PlayerWords.LAUNCH) != null
            if (tools || quickMenu(boxes) || !menuSeen && leftTitle(titleThumb, t)) intoStory("the story goes on") else lostPlace = false
        }
        val yes = best(boxes, PlayerWords.YES)
        val no = best(boxes, PlayerWords.NO)

        // Questions with two buttons.
        if (PlayerWords.says(all, PlayerWords.ASKS_EXIT) || PlayerWords.says(all, PlayerWords.ASKS_NO)) {
            if (no != null) return click(no, "question answered with no: ${no.text}")
            if (yes != null) {
                note("question without a no button, closed")
                return finishStep(listOf(Act.RightClick(0.5f, 0.5f), Act.Wait(400), Act.Tap(Key.ESCAPE)), 1200)
            }
        }
        if (yes != null && no != null) return click(yes, "question answered with yes")
        best(boxes, PlayerWords.AGREE)?.let { return click(it, "agreed: ${it.text}") }

        // Save and load screens: leave them, never pick a slot.
        val grid = slotGrid(boxes)
        val heading = boxes.any { it.centerY < 0.2f && it.centerX < 0.5f && PlayerWords.matchAny(it.text, PlayerWords.SLOT_HEADING) == 2 }
        if (grid || heading) {
            strayScreen()
            return leave(boxes, "save or load screen left", grid)
        }
        if (settingsScreen(boxes)) {
            val back = best(boxes, PlayerWords.BACK)
            if (back != null) {
                strayScreen()
                return click(back, "settings screen left")
            }
            rightClick(t, "settings screen left")?.let {
                strayScreen()
                return it
            }
        }

        // Neither a title menu nor a launcher, but a story: blind clicks got there.
        if ((stage == Stage.INTRO || stage == Stage.TITLE) && best(boxes, PlayerWords.NEW_GAME) == null) {
            val told = talking(boxes)
            if (tools || told) {
                probe = null
                intoStory(if (tools) "a text window: the story is on" else "the text goes on: the story is on")
                return Step(stage, emptyList(), 300, takeNote())
            }
        }

        // A screen that says what it wants.
        if (PlayerWords.says(all, PlayerWords.ASKS_RIGHT_CLICK)) rightClick(t, "the screen asks for a right click")?.let { return it }
        // Save, log or "back to the title" entries: a menu inside the game, never a title menu. Close it.
        if (stage != Stage.STARTING && boxes.count { PlayerWords.matchAny(it.text, PlayerWords.IN_GAME) == 2 } >= 2 && !quickMenu(boxes) && !tools) {
            return rightClick(t, "menu of the game closed")
        }

        val newGame = best(boxes.filter { b -> deadWords.count { it == PlayerWords.normalize(b.text) } < 2 }, PlayerWords.NEW_GAME)
        val menu = menuWords(boxes)
        // No title menu offers to save: these are the controls of the game.
        val saves = boxes.any { PlayerWords.matchAny(it.text, PlayerWords.IN_GAME) == 2 }
        val isTitle = !saves && !tools && (menu >= 2 || newGame != null && menu >= 1)
        if (isTitle && !quickMenu(boxes)) {
            // An entry that is not read is only guessed at the start, never at a title the story seemed to return to.
            val atStart = stage == Stage.STARTING || stage == Stage.INTRO
            if (stage == Stage.STORY && !titleChecking) {
                backAtTitle()?.let { return it }
            }
            // The click is being checked: [title] does that.
            if (titleChecking) return if (now - titleAt < checkAfter()) Step(stage, emptyList(), 300, takeNote()) else null
            if (newGame != null) {
                stage = Stage.TITLE
                return startGame(t, newGame.centerX, newGame.centerY, "title: ${newGame.text}", newGame)
            }
            if (atStart && menu >= 2) unreadEntry(boxes)?.let {
                stage = Stage.TITLE
                return startGame(t, it.first, it.second, "title: the entry before the known ones")
            }
        }
        if (stage == Stage.STARTING || stage == Stage.INTRO) {
            val live = boxes.filter { b -> deadWords.count { it == PlayerWords.normalize(b.text) } < 2 }
            val launch = best(live, PlayerWords.LAUNCH) ?: newGame
            if (launch != null) {
                return if (launch === newGame) {
                    stage = Stage.TITLE
                    startGame(t, launch.centerX, launch.centerY, "start: ${launch.text}", launch)
                } else {
                    deadWords.add(PlayerWords.normalize(launch.text))
                    click(launch, "launcher: ${launch.text}")
                }
            }
            // A lone button of a notice.
            best(boxes, PlayerWords.OK)?.let { if (boxes.size <= 12) return click(it, "button: ${it.text}") }
            return null
        }
        if (stage == Stage.TITLE && newGame != null && !titleChecking) {
            return startGame(t, newGame.centerX, newGame.centerY, "chosen: ${newGame.text}", newGame)
        }

        // A menu that opened over the story.
        if (stage == Stage.STORY) {
            finder.observe(boxes)
            answered?.let { last ->
                // Its words are gone: that is what a choice of this game looks like.
                if (last.boxes.none { b -> PlayerWords.normalize(b.text) in wordsNow }) {
                    val h = last.boxes[0].bottom - last.boxes[0].top
                    finder.learned = h to last.boxes.map { it.centerX }.average().toFloat()
                    answered = null
                }
            }
            val back = best(boxes, PlayerWords.BACK)
            if (menu >= 2 && back != null && !tools) return click(back, "menu closed")
            val decide = best(boxes, PlayerWords.OK)
            if (decide != null && PlayerWords.says(all, PlayerWords.ASKS_NAME)) return click(decide, "name accepted")
            val groups = choices(boxes, t)
            val sure = groups.firstOrNull { it.score >= ChoiceFinder.STRONG }
            if (sure != null) return chooseGroup(t, sure)
            val doubtful = groups.firstOrNull()
            if (doubtful != null && now - progressAt > 2000) {
                check = Check(doubtful)
                return checkStep(check!!, t)
            }
            // Only when clicking does not get on either.
            if (!skipPressed && ctrlFailures >= 2 && clickDead >= 2) best(boxes, PlayerWords.SKIP)?.let {
                skipPressed = true
                return click(it, "the game's skip button")
            }
            if (!autoPressed && skipPressed && clickDead >= 4) best(boxes, PlayerWords.AUTO)?.let {
                autoPressed = true
                return click(it, "the game's auto button")
            }
        }
        return null
    }

    /** The buttons of a text window: at least two of them low down or in a column at a side, and nothing that starts. */
    private fun textWindow(boxes: List<TextBox>): Boolean {
        if (best(boxes, PlayerWords.NEW_GAME) != null || settingsScreen(boxes)) return false
        val found = boxes.filter { it.centerY > 0.6f && it.bottom - it.top < 0.07f || it.centerX < 0.2f || it.centerX > 0.8f }
            .mapNotNull { box -> PlayerWords.TOOLS.firstOrNull { PlayerWords.match(box.text, it) == 2 } ?:
                PlayerWords.TOOLS.firstOrNull { it.length >= 6 && PlayerWords.match(box.text, it) > 0 } }.toSet()
        // "Save" and "close" are also in other places.
        return found.size >= 2 && found.any { it != "CLOSE" && it != "SAVE" }
    }

    /**
     * A line of dialogue low on the screen that twice gave way to another in the same place after a click. Notices and
     * copyright lines change once at most.
     */
    private fun talking(boxes: List<TextBox>): Boolean {
        val line = boxes.firstOrNull { b ->
            val word = PlayerWords.normalize(b.text)
            val text = b.text.trim()
            b.centerY in 0.6f..0.95f && b.right - b.left > 0.25f && word.length >= 12 &&
                (text.first() in "「『\"“" || text.last() in "。」』.?!？！…\"”") &&
                NOTICE.none { word.contains(it) } && '©' !in text
        } ?: return false
        val before = talk
        if (before == null || abs(before.centerY - line.centerY) > 0.05f) {
            talk = line
            talkClicks = introClicks
            talkChanges = 0
            return false
        }
        val old = PlayerWords.normalize(before.text)
        val new = PlayerWords.normalize(line.text)
        // The same line, or more of it being typed.
        if (old.startsWith(new) || new.startsWith(old)) return false
        if (introClicks > talkClicks) talkChanges++
        talk = line
        talkClicks = introClicks
        return talkChanges >= 2
    }

    /** Slot labels, or one word written over and over in rows and columns. */
    private fun slotGrid(boxes: List<TextBox>): Boolean {
        if (boxes.count { PlayerWords.slotLabel(it.text) } >= 3) return true
        // Beside a text window such words are decoration.
        if (textWindow(boxes)) return false
        fun spread(values: List<Float>) = values.maxOrNull()!! - values.minOrNull()!! > 0.08f
        return boxes.filter { PlayerWords.normalize(it.text).length >= 2 }.groupBy { PlayerWords.normalize(it.text) }.values
            .any { same -> same.size >= 3 && spread(same.map { it.centerX }) && spread(same.map { it.centerY }) }
    }

    private fun settingsScreen(boxes: List<TextBox>): Boolean {
        val signs = boxes.map { PlayerWords.normalize(it.text) }.filter { t -> t.length <= 30 && PlayerWords.SETTINGS_SIGNS.any { t.contains(it) } }
        // A title has its one "settings" entry beside "start", or beside "load" and "exit".
        return signs.toSet().size >= 2 && best(boxes, PlayerWords.NEW_GAME) == null &&
            (best(boxes, PlayerWords.LOAD) == null || best(boxes, PlayerWords.EXIT) == null)
    }

    /** A save, load or settings screen is up: the menu entry or the input that opened it is not used again. */
    private fun strayScreen() {
        // "Start" itself is never the load entry; a place or a symbol that was tried may be.
        val guessed = clickedBox?.let { best(listOf(it), PlayerWords.NEW_GAME) == null } ?: true
        val fromTitle = titleChecking || stage == Stage.STORY && textScreens == storyScreensAtStart && titleAt >= 0 && now - titleAt < 10_000
        if (fromTitle && guessed) {
            titleChecking = false
            titleEntry++
            chosenEntry?.let { failedEntries.add(it) }
            clickedBox?.let { box -> repeat(2) { deadWords.add(PlayerWords.normalize(box.text)) } }
            stage = Stage.INTRO
            probeDone = null
        } else if (stage == Stage.STORY && ++strays >= 2) {
            val input = opener ?: lastInput ?: return
            if (avoided.none { sameInput(it, input) }) {
                avoided.add(input)
                note("leaving out the input that opens that screen")
            }
        }
    }

    private fun sameInput(a: Act, b: Act) = when {
        a is Act.Click && b is Act.Click -> abs(a.x - b.x) < 0.05f && abs(a.y - b.y) < 0.05f
        a is Act.Tap && b is Act.Tap -> a.key == b.key
        else -> a == b
    }

    /** [act], or another way to go on when that one opens a screen of the game's own. */
    private fun safe(act: Act): Act {
        if (avoided.none { sameInput(it, act) }) return act
        return listOf(Act.Tap(Key.ENTER, 60), Act.Click(0.5f, 0.35f, 60), Act.Click(0.3f, 0.6f, 60))
            .firstOrNull { other -> avoided.none { sameInput(it, other) } } ?: Act.Wait(100)
    }

    /** "Start" that opens "Episode 1 / Load" next to it: the new entry is taken. */
    private fun submenu(t: Thumb, boxes: List<TextBox>): Step? {
        val at = clickedAt ?: return null
        if (!titleChecking || now - titleAt !in 1500..9000 || submenus >= 2) return null
        // Only when the screen around it is still the menu.
        val title = titleThumb ?: return null
        if (ScreenAnalysis.changed(title, t, 30) !in 0.004..0.15) return null
        fun near(x: Float, y: Float) = abs(x - at.first) < 0.2f && y - at.second in 0.035f..0.28f
        val fresh = boxes.filter { b ->
            val word = PlayerWords.normalize(b.text)
            word.length >= 3 && b.score > 0.85f && near(b.centerX, b.centerY) && wordsBefore.none { it.contains(word) || word.contains(it) && it.length > 2 } &&
                PlayerWords.matchAny(b.text, PlayerWords.FORBIDDEN + PlayerWords.CONFIG + PlayerWords.BACK) == 0 &&
                // New on the screen, not a word the first reading missed.
                ScreenAnalysis.changed(title, t, 30, Area(b.left, b.top, b.right, b.bottom)) > 0.2
        }
        val entry = fresh.minByOrNull { it.centerY }
        val point = if (entry != null) entry.centerX to entry.centerY else newPart(title, t, ::near) ?: return null
        submenus++
        note("sub-menu: ${entry?.text ?: "new entry below"}")
        titleAt = now
        clickedAt = point
        clickedBox = entry
        retries = 0
        mark(point.first, point.second)
        era++
        return finishStep(listOf(Act.Click(point.first, point.second)), 2500)
    }

    /** The topmost thing that appeared below the clicked entry. */
    private fun newPart(before: Thumb, t: Thumb, near: (Float, Float) -> Boolean): Pair<Float, Float>? {
        val diff = ScreenAnalysis.changedCells(before, t, 30)
        for (row in 0 until t.rows) {
            val cols = (0 until t.cols).filter { diff[row * t.cols + it] && near(t.x(it), t.y(row)) }
            if (cols.size >= 6) return t.x(cols[cols.size / 2]) to t.y(minOf(t.rows - 1, row + 1))
        }
        return null
    }

    /**
     * The row of small buttons under the text window (SAVE LOAD ... CONFIG), or the column of them written downwards
     * at a side, is not a title menu.
     */
    private fun quickMenu(boxes: List<TextBox>): Boolean {
        // "Start" is never in it: a title menu in a thin band at the bottom.
        if (boxes.any { PlayerWords.matchAny(it.text, PlayerWords.NEW_GAME) == 2 }) return false
        val words = PlayerWords.LOAD + PlayerWords.CONFIG + PlayerWords.SKIP + PlayerWords.IN_GAME + listOf("SAVE", "LOG", "AUTO", "QSAVE", "QLOAD")
        val menu = boxes.filter { PlayerWords.matchAny(it.text, words) > 0 }
        if (menu.size >= 3 && menu.all { it.centerY > 0.6f && it.bottom - it.top < 0.05f }) return true
        val frame = lastFrame ?: return false
        val side = menu.filter { (it.bottom - it.top) * frame.height > 1.3f * (it.right - it.left) * frame.width }
        return side.size >= 2 && (side.all { it.centerX < 0.2f } || side.all { it.centerX > 0.8f }) &&
            side.maxOf { it.centerX } - side.minOf { it.centerX } < 0.05f
    }

    /**
     * A title whose other entries are read but not the one that starts (a stylised word, a picture): the entries of
     * the same row or column that come before the known ones in reading order, else the place before "load". Never
     * anything after a known entry, and never one that loads, sets or leaves.
     */
    internal fun unreadEntry(boxes: List<TextBox>): Pair<Float, Float>? {
        val frame = lastFrame ?: return null
        val aspect = frame.width.toFloat() / frame.height
        val avoid = PlayerWords.FORBIDDEN + PlayerWords.CONFIG + PlayerWords.EXTRA + PlayerWords.BACK
        val known = boxes.filter { PlayerWords.matchAny(it.text, avoid) > 0 }
        fun row(a: TextBox, b: TextBox) = abs(a.centerY - b.centerY) < 0.04f || abs(a.top - b.top) < 0.025f
        fun column(a: TextBox, b: TextBox) = abs(a.centerX - b.centerX) < 0.05f
        val rows = known.map { a -> known.filter { row(a, it) } }.maxByOrNull { it.size } ?: return null
        val columns = known.map { a -> known.filter { column(a, it) } }.maxByOrNull { it.size } ?: return null
        val sideways = rows.size >= columns.size
        val line = if (sideways) rows else columns
        if (line.size < 2) return null
        // Words written downwards are read from right to left.
        val backwards = sideways && line.count { (it.bottom - it.top) > (it.right - it.left) * aspect * 1.3f } * 2 > line.size
        fun place(b: TextBox) = if (!sideways) b.centerY else if (backwards) -b.centerX else b.centerX
        val ordered = line.sortedBy { place(it) }
        val first = ordered[0]
        fun free(x: Float, y: Float) = x in 0.02f..0.98f && y in 0.02f..0.98f &&
            failedEntries.none { abs(it.first - x) < 0.03f && abs(it.second - y) < 0.03f }
        // A load entry read with one wrong character is still a load entry.
        fun nearLoad(text: String): Boolean {
            val t = PlayerWords.normalize(text)
            return t.length >= 2 && PlayerWords.LOAD.any { w -> w.length == t.length && w.any { it.code >= 128 } && w.indices.count { w[it] != t[it] } == 1 }
        }
        val unread = boxes.filter {
            it !in known && !nearLoad(it.text) && !PlayerWords.slotLabel(it.text) && (if (sideways) row(first, it) else column(first, it)) && place(it) < place(first) &&
                PlayerWords.normalize(it.text).length <= 12 && free(it.centerX, it.centerY)
        }
        unread.minByOrNull { place(it) }?.let { return it.centerX to it.centerY }
        if (PlayerWords.matchAny(first.text, PlayerWords.LOAD) == 0) return null
        val x = 2 * first.centerX - ordered[1].centerX
        val y = 2 * first.centerY - ordered[1].centerY
        return if (free(x, y)) x to y else null
    }

    /** Lines that look like the choices of a story. */
    internal fun choiceBoxes(boxes: List<TextBox>): List<TextBox> =
        choices(boxes, null).firstOrNull { it.score >= ChoiceFinder.STRONG }?.boxes.orEmpty()

    private fun choices(boxes: List<TextBox>, t: Thumb?): List<ChoiceGroup> =
        if (settingsScreen(boxes) || slotGrid(boxes)) emptyList() else finder.find(boxes, t, single = now - progressAt > 2500).filterNot { it.key in deadChoices }

    private fun chooseGroup(t: Thumb, group: ChoiceGroup): Step {
        answered = group
        val memory = choiceMemory.find { it.words == group.key }
        // Every option tried and one once more: these are no buttons.
        if (memory != null && memory.next > group.boxes.size) {
            deadChoices.add(group.key)
            answered = null
            note("clicking these did nothing: ${group.boxes.joinToString(" / ") { it.text }}")
            return Step(stage, emptyList(), 200, takeNote())
        }
        return choose(t, group.boxes.map { it.centerX to it.centerY }, group.boxes.joinToString(" / ") { it.text }, group.key)
    }

    /** Park the pointer, look, put it on the option, look again: a button answers. */
    private fun checkStep(c: Check, t: Thumb): Step {
        val first = c.group.boxes[0]
        val acts = ArrayList<Act>()
        release(acts)
        judge.inputSent(now)
        if (c.before == null && !c.moved) {
            c.moved = true
            acts.add(Act.Move(HoverProbe.PARK_X, HoverProbe.PARK_Y))
            return Step(stage, acts, 300, takeNote())
        }
        val before = c.before
        if (before == null) {
            c.before = t
            acts.add(Act.Move(first.centerX, first.centerY))
            return Step(stage, acts, 350, takeNote())
        }
        check = null
        val h = first.bottom - first.top
        val around = Area(first.left - h, first.top - h / 2, first.right + h, first.bottom + h / 2)
        if (ScreenAnalysis.changed(before, t, 14, around) > 0.15) return chooseGroup(t, c.group)
        deadChoices.add(c.group.key)
        note("no button answers there: ${first.text}")
        return Step(stage, acts, 200, takeNote())
    }

    // ---- actions ----

    private fun note(text: String) {
        notes.add(text)
        doing = text.replaceFirstChar { it.uppercase() }.take(80)
        if (System.getProperty("testlab.trace") != null) println("trace $now $text")
    }

    private fun takeNote(): String? = if (notes.isEmpty()) null else notes.joinToString("; ").also { notes.clear() }

    private fun movieNote(r: MovieResult) =
        "movie ${r.name} (${r.source}): ${r.verdict}, ${"%.1f".format(r.seconds)} s, ${"%.1f".format(r.changesPerSecond)} changes/s"

    private fun release(acts: MutableList<Act>) {
        if (ctrlHeld) {
            acts.add(Act.Release(Key.CTRL))
            ctrlHeld = false
        }
    }

    private fun mark(x: Float, y: Float) {
        lastBoxes = lastBoxes.map { it.copy(chosen = x >= it.left && x <= it.right && y >= it.top && y <= it.bottom) }
    }

    private fun finishStep(acts: List<Act>, wait: Long): Step {
        val all = ArrayList<Act>()
        release(all)
        all.addAll(acts)
        if (acts.isNotEmpty()) {
            judge.inputSent(now)
            quietUntil = now + wait
        }
        return Step(stage, all, wait, takeNote())
    }

    private fun click(box: TextBox, why: String): Step {
        note(why)
        mark(box.centerX, box.centerY)
        era++
        return finishStep(listOf(Act.Click(box.centerX, box.centerY)), 1500)
    }

    /** Null when this screen has been right clicked often enough: then the story's other tries are due. */
    private fun rightClick(t: Thumb, why: String): Step? {
        val last = rightClicked
        if (last != null && ScreenAnalysis.similar(last, t, 0.02)) {
            if (++rightClicks > 2) return null
        } else {
            rightClicked = t
            rightClicks = 1
        }
        note(why)
        era++
        return finishStep(listOf(Act.RightClick(0.5f, 0.5f)), 2000)
    }

    private fun leave(boxes: List<TextBox>, why: String, slots: Boolean): Step {
        note(why)
        era++
        // "Exit" closes a screen of slots; elsewhere it may close the game.
        val back = best(boxes, PlayerWords.BACK) ?: if (slots) best(boxes, PlayerWords.EXIT) else null
        return finishStep(listOf(if (back != null) Act.Click(back.centerX, back.centerY) else Act.RightClick(0.5f, 0.5f)), 1500)
    }

    private fun skipMovie(signals: Signals): Step {
        val still = signals.movie != null && signals.movie.source != "animation" || judge.movingFor(now) > 500
        val act = when {
            movieSkip == 1 -> Act.Click(0.97f, 0.45f)
            !still -> null
            movieSkip == 2 -> Act.Tap(Key.ESCAPE)
            movieSkip == 3 -> Act.Tap(Key.ENTER)
            else -> null
        }
        if (act == null) {
            movieSkip = 0
            progressAt = now
            return Step(stage, emptyList(), 300, takeNote())
        }
        movieSkip++
        return finishStep(listOf(act), 900)
    }

    private fun dialog(text: String): List<Act> {
        if (text != dialogText) {
            dialogText = text
            dialogTries = 0
            note("dialog: ${text.take(120)}")
        }
        dialogTries++
        val t = PlayerWords.normalize(text)
        return when {
            // Yes is the default button: move to No.
            PlayerWords.says(t, PlayerWords.ASKS_EXIT) || PlayerWords.says(t, PlayerWords.ASKS_NO) ->
                listOf(Act.Tap(Key.TAB), Act.Wait(200), Act.Tap(Key.ENTER))
            dialogTries % 4 == 0 -> listOf(Act.Tap(Key.ESCAPE))
            else -> listOf(Act.Tap(Key.ENTER))
        }
    }

    // ---- stages ----

    private fun waitForPicture(t: Thumb): Step {
        if (now - startedAt > 15_000 && now - quietUntil > 5000) return finishStep(listOf(Act.Click(0.5f, 0.5f)), 2000)
        return Step(stage, emptyList(), 300, takeNote())
    }

    private fun intro(t: Thumb): Step {
        if (t.isBlank) {
            if (now - blankSince > 8000) {
                blankSince = now
                return advanceIntro()
            }
            return Step(stage, emptyList(), 300, takeNote())
        }
        // A small window on the empty desktop is a question or a launcher: Enter takes its default button.
        if (smallWindow(t) && calmFor > 1500 && now > quietUntil && dialogEnters < 3) {
            dialogEnters++
            note("small window, Enter")
            return finishStep(listOf(Act.Tap(Key.ENTER)), 3000)
        }
        // A menu stands still or moves only a little.
        if (calmFor < 1200 && now - quietUntil < 6000) return Step(stage, emptyList(), 250, takeNote())
        val known = menuKey
        if (known != null && ScreenAnalysis.similar(known, t, 0.15)) chooseEntry(t)?.let { return it }
        val done = probeDone
        if (engine.hover && (done == null || !ScreenAnalysis.similar(done, t, 0.15))) {
            // Words are surer than the pointer: a screen that was never calm enough to be read is read first.
            if (reader != null && readFailures < 3 && readResult?.let { it.era == era && ScreenAnalysis.similar(it.key, t, 0.1) } != true) {
                if (readsBeforeProbe < 0) {
                    readsBeforeProbe = reads
                    readWanted = true
                }
                if (reads == readsBeforeProbe || readBusy) return Step(stage, emptyList(), 200, takeNote())
            }
            readsBeforeProbe = -1
            return startProbe(t, choicesOnly = false)
        }
        return advanceIntro()
    }

    /** Most of the picture is one colour and something small is on it. */
    private fun smallWindow(t: Thumb): Boolean {
        val corner = t.rgb[t.cols + 1]
        var same = 0
        var bright = 0
        for (i in t.rgb.indices) if (t.rgb[i] == corner) same++ else if (t.luma[i] > 200) bright++
        return same > t.rgb.size * 7 / 10 && same < t.rgb.size * 97 / 100 && bright > (t.rgb.size - same) / 3
    }

    private fun advanceIntro(): Step {
        introClicks++
        // A line of dialogue is on the screen: read what the click brings.
        if (talk != null) era++
        val act = when {
            // Closes a load or settings screen that was opened by mistake.
            introClicks % 6 == 5 -> Act.RightClick(0.5f, 0.5f)
            introClicks % 4 == 0 -> Act.Tap(Key.ENTER)
            else -> Act.Click(0.5f, 0.5f)
        }
        // Keys as a last resort on a menu the pointer does not light up.
        if (introClicks % 18 == 0) {
            note("no menu found, trying the keyboard")
            return finishStep(listOf(Act.Tap(Key.DOWN), Act.Wait(300), Act.Tap(Key.ENTER)), 2500)
        }
        return finishStep(listOf(act), 1500)
    }

    private fun startGame(t: Thumb, x: Float, y: Float, why: String, box: TextBox? = null): Step {
        note(why)
        retries = 0
        clickedBox = box
        lostPlace = false
        mark(x, y)
        titleThumb = t
        titleAt = now
        titleChecking = true
        wordsBefore = wordsNow
        clickedAt = x to y
        chosenEntry = x to y
        era++
        probeDone = null
        return finishStep(listOf(Act.Click(x, y)), 2500)
    }

    /** After a menu entry was clicked: did the title go away? */
    private fun title(t: Thumb): Step {
        val title = titleThumb ?: run {
            stage = Stage.INTRO
            return Step(stage, emptyList(), 300, takeNote())
        }
        // Another screen, or a box (name entry, question) over the menu that stays.
        if (leftTitle(title, t) || now - titleAt > 4000 && calmFor > 800 && ScreenAnalysis.changed(title, t, 40) > 0.06) {
            intoStory("into the game")
            return Step(stage, emptyList(), 500, takeNote())
        }
        if (now - titleAt < checkAfter()) return Step(stage, emptyList(), 300, takeNote())
        submenu(t, readResult?.boxes.orEmpty())?.let { return it }
        // An answer that is small (an entry that lit up and no more) is none: the same entry another way.
        anotherWay()?.let { return it }
        titleChecking = false
        titleEntry++
        chosenEntry?.let { failedEntries.add(it) }
        // The word at the clicked place is not tried again.
        clickedBox?.let { box -> repeat(2) { deadWords.add(PlayerWords.normalize(box.text)) } }
        note("menu entry did nothing")
        stage = Stage.INTRO
        probeDone = null
        return Step(stage, emptyList(), 300, takeNote())
    }

    /** The picture is another one than the title menu's. */
    private fun leftTitle(menu: Thumb?, t: Thumb) = menu != null && !t.isBlank && !ScreenAnalysis.similar(menu, t, 0.25)

    /** Tests start behind the title. */
    internal fun startInStory() = intoStory("story")

    private fun intoStory(why: String) {
        titleChecking = false
        lostPlace = false
        stage = Stage.STORY
        note(why)
        progressAt = now
        sameSince = now
        storyScreensAtStart = textScreens
        ladder = 0
    }

    private fun checkAfter() = if (retries == 0) 5000L else 3500L

    /**
     * The click did nothing: a longer hold (engines that look at the button now and then), the picture above the word
     * (menus of symbols with captions), then the keyboard with the pointer resting on the entry. Null when all of
     * them have been tried.
     */
    private fun anotherWay(): Step? {
        val (x, y) = clickedAt ?: return null
        var next = retries + 1
        val box = clickedBox
        val above = box?.let { it.top - (it.bottom - it.top) * 0.9f }
        // Only where nothing else is written: what is there may be another entry.
        if (next == 2 && (box == null || above!! < 0.03f || lastBoxes.any { x in it.left..it.right && above in it.top..it.bottom })) next = 3
        val acts = when (next) {
            1 -> listOf(Act.Click(x, y, 450))
            2 -> listOf(Act.Click(x, above!!))
            3 -> listOf(Act.Move(x, y), Act.Wait(400), Act.Tap(Key.ENTER, 120))
            else -> return null
        }
        retries = next
        titleAt = now
        note(when (next) {
            1 -> "no answer, holding the button longer"
            2 -> "no answer, trying the picture above the word"
            else -> "no answer, trying the keyboard"
        })
        return finishStep(acts, 1500)
    }

    private fun backAtTitle(): Step? {
        if (textScreens - storyScreensAtStart < 4) {
            // We did not leave the title for real: the entry was not a new game.
            titleEntry++
            chosenEntry?.let { failedEntries.add(it) }
            stage = Stage.INTRO
            probeDone = null
            return null
        }
        titleReturns++
        note("back at the title after ${textScreens - storyScreensAtStart} screens")
        stage = if (titleReturns >= 3) Stage.FINISHED else Stage.TITLE
        if (stage == Stage.FINISHED) done = true
        return null
    }

    private fun story(t: Thumb): Step {
        val title = titleThumb
        if (title != null && calmFor > 2000 && ScreenAnalysis.similar(title, t, 0.06)) {
            if (textScreens - storyScreensAtStart >= 4) {
                titleReturns++
                note("back at the title")
                if (titleReturns >= 3) done = true
            }
            titleEntry++
            stage = Stage.INTRO
            probeDone = null
            return Step(stage, emptyList(), 300, takeNote())
        }

        // Sample after sample the whole picture changes: maybe a movie of the engine's own. Hands off long enough to see.
        sweeping = if (sweepThumb?.let { ScreenAnalysis.changed(it, t, 10) > 0.3 } == true) sweeping + 1 else 0
        sweepThumb = t
        if (sweeping >= 3) {
            sweeping = 0
            val acts = ArrayList<Act>()
            release(acts)
            quietUntil = now + 3600
            progressAt = quietUntil
            return Step(stage, acts, 150, takeNote())
        }

        val before = progressThumb
        if (before == null || advanced(before, t)) {
            if (before != null && now - countedAt > 1000) {
                textScreens++
                countedAt = now
            }
            progressThumb = t
            progressAt = now
            ladder = 0
            if (ctrlHeld && now - ctrlSince > 300 && ++ctrlProgress >= 5) ctrlFailures = 0
            // Clicking got on where Ctrl did not.
            if (ctrlStalled && !ctrlHeld && before != null) {
                ctrlStalled = false
                if (++ctrlFailures >= 2 && !clickMode) {
                    clickMode = true
                    note("Ctrl does not skip here: clicking through the story")
                }
            }
            if (clickOpen) {
                clickOpen = false
                clicksUnanswered = 0
                clickDead = 0
                clickEvery = (clickEvery - 40).coerceAtLeast(150)
            }
        }
        // Progress that leads nowhere (an animated screen at a choice) counts as standing still.
        val same = sameThumb
        if (same == null || !ScreenAnalysis.similar(same, t, 0.10)) {
            sameThumb = t
            sameSince = now
        }

        toggleCheck?.let { old ->
            toggleCheck = null
            // The click or key opened a menu or hid the text window: take it back.
            if (ScreenAnalysis.changed(old, t, 20) > 0.25) {
                note("closed what opened")
                return finishStep(listOf(if (toggleRight) Act.RightClick(0.5f, 0.5f) else Act.Tap(Key.ESCAPE)), 1500)
            }
        }

        // Held for a while and hardly a line has gone by: no faster than without.
        val idle = ctrlHeld && now - ctrlSince > 5000 && now - ctrlSince < 6000 && ctrlProgress < 3
        val stuck = idle || now - progressAt > 2500 || now - sameSince > 45_000
        if (!stuck) {
            if (clickMode || !useCtrl) return clickOn()
            val acts = ArrayList<Act>()
            if (engine.ctrl && !ctrlHeld && now >= quietUntil) {
                acts.add(Act.Press(Key.CTRL))
                ctrlHeld = true
                ctrlSince = now
                ctrlProgress = 0
                judge.inputSent(now)
            } else if (ctrlHeld && now - ctrlSince > 12_000) {
                // Some engines only notice a new press (after a scene change or a lost focus).
                acts.add(Act.Release(Key.CTRL))
                ctrlHeld = false
            }
            return Step(stage, acts, 300, takeNote())
        }

        if (now < quietUntil) return Step(stage, emptyList(), 200, takeNote())
        if (ctrlHeld) {
            val acts = ArrayList<Act>()
            release(acts)
            ctrlStalled = ladder == 0
            // Straight on to a click in the text window (or the next thing to try).
            progressAt = now - 3000
            return Step(stage, acts, 200, takeNote())
        }
        if (now - sameSince > 45_000) sameSince = now
        if (ladder == 0 && clickOpen) clickDead++
        clickOpen = false
        val s = ladder++ % 9
        progressAt = now - 1000
        fun act(vararg acts: Act, wait: Long = 1500): Step {
            quietUntil = now + wait
            judge.inputSent(now)
            val safe = acts.map { if (it is Act.Click || it is Act.Tap) safe(it) else it }
            lastInput = safe.lastOrNull { it !is Act.Wait }
            return Step(stage, safe, wait, takeNote())
        }
        return when (s) {
            0 -> act(Act.Click(0.5f, textY()), wait = 900)
            1 -> act(Act.Tap(Key.ENTER), wait = 900)
            2 -> if (engine.hover) startProbe(t, choicesOnly = true) else act(Act.Click(0.5f, 0.4f))
            3 -> act(Act.Click(0.5f, 0.5f))
            4 -> {
                toggleCheck = t
                toggleRight = true
                act(Act.RightClick(0.5f, 0.5f))
            }
            5 -> {
                note("stuck, trying keys")
                act(Act.Tap(Key.SPACE), Act.Wait(500), Act.Tap(Key.DOWN), Act.Wait(300), Act.Tap(Key.ENTER))
            }
            6 -> {
                toggleCheck = t
                toggleRight = false
                act(Act.Tap(Key.ESCAPE))
            }
            7 -> {
                probeDone = null
                startProbe(t, choicesOnly = false)
            }
            else -> act(Act.Click(0.5f, 0.3f))
        }
    }

    /** Low in the text window: choices are above it. */
    private fun textY() = finder.textArea?.let { (it.bottom - 0.07f).coerceIn(0.8f, 0.92f) } ?: 0.86f

    /** One click, then a look: never so fast that a choice could be taken along. */
    private fun clickOn(): Step {
        if (now < quietUntil) return Step(stage, emptyList(), 200, takeNote())
        clickModeCount++
        if (clickOpen && ++clicksUnanswered >= 2) clickEvery = (clickEvery + 100).coerceAtMost(700)
        clickOpen = true
        val act = safe(if (clickModeCount % 5 == 0) Act.Tap(Key.ENTER, 60) else Act.Click(0.5f, textY(), 60))
        lastInput = act
        // Ctrl may work after all, in another scene: one more try.
        if (useCtrl && clickModeCount % 80 == 0) {
            clickMode = false
            ctrlFailures = 1
        }
        judge.inputSent(now)
        return Step(stage, listOf(act), clickEvery, takeNote())
    }

    /** The story went on: in the text window where it is known, so that falling snow is not taken for text. */
    private fun advanced(before: Thumb, t: Thumb): Boolean {
        val area = finder.textArea ?: return ScreenAnalysis.changed(before, t, 20) > 0.006
        return ScreenAnalysis.changed(before, t, 40, area) > 0.012 || ScreenAnalysis.changed(before, t, 20) > 0.35
    }

    /** Takes a choice: the first one, another one when the same screen comes back. */
    private fun choose(t: Thumb, at: List<Pair<Float, Float>>, what: String, words: String = ""): Step {
        var memory = choiceMemory.find { if (words.isEmpty()) ScreenAnalysis.similar(it.key, t, 0.05) else it.words == words }
        if (memory == null) {
            memory = Choice(t, words, 0)
            choiceMemory.add(memory)
        }
        val index = memory.next % at.size
        memory.next++
        choices++
        ladder = 0
        era++
        mark(at[index].first, at[index].second)
        note("choice ${index + 1} of ${at.size}: $what")
        return finishStep(listOf(Act.Click(at[index].first, at[index].second)), 1500)
    }

    // ---- hover probe ----

    /** The first entry of the known menu that has not failed yet. */
    private fun chooseEntry(t: Thumb): Step? {
        // The last entry of a menu is nearly always "exit": not chosen without knowing what it says. That also counts
        // for two entries: they are often what is left of a menu the probe has seen only a part of.
        val allowed = if (menu.size >= 2) menu.dropLast(1) else menu
        val index = allowed.indexOfFirst { a -> failedEntries.none { a.contains(it.first, it.second) } }
        if (index < 0) return null
        val entry = allowed[index]
        chosenEntry = entry.centerX to entry.centerY
        stage = Stage.TITLE
        val where = menu.joinToString(" ") { "%.2f,%.2f".format(java.util.Locale.ROOT, it.centerX, it.centerY) }
        return startGame(t, entry.centerX, entry.centerY, "menu with ${menu.size} entries ($where), chose ${index + 1}")
    }

    private fun startProbe(t: Thumb, choicesOnly: Boolean): Step {
        // The same menu again: what was found before stays, the rest of the screen is searched.
        val known = if (!choicesOnly && menuKey?.let { ScreenAnalysis.similar(it, t, 0.15) } == true) menu else emptyList()
        // Where lettering is, or looks to be, before the grid.
        val words = lastBoxes.filter { PlayerWords.matchAny(it.text, PlayerWords.FORBIDDEN) == 0 }
            .filterNot { stage == Stage.STORY && finder.isArt(TextBox(it.text, it.left, it.top, it.right, it.bottom, 1f)) }
            .map { (it.left + it.right) / 2 to (it.top + it.bottom) / 2 }
        val first = if (choicesOnly) emptyList() else words.take(8) + ScreenAnalysis.textBlobs(t)
        val p = HoverProbe(choicesOnly, known, first)
        doing = "looking for buttons with the pointer"
        probe = p
        val acts = ArrayList<Act>()
        release(acts)
        acts.add(Act.Move(HoverProbe.PARK_X, HoverProbe.PARK_Y))
        judge.inputSent(now)
        return Step(stage, acts, 500, takeNote())
    }

    private fun probeStep(p: HoverProbe, t: Thumb): Step {
        val acts = p.next(t)
        if (acts != null) {
            judge.inputSent(now)
            return Step(stage, acts, HoverProbe.WAIT_MS, takeNote())
        }
        probe = null
        progressAt = now - 1000
        probeDone = if (p.aborted) null else t
        val entries = p.entries()
        if (p.aborted) return Step(stage, emptyList(), 300, takeNote())
        if (p.choicesOnly) {
            if (entries.size in 2..6) return choose(t, entries.map { it.centerX to it.centerY }, "${entries.size} buttons")
            if (entries.size == 1) {
                val act = safe(Act.Click(entries[0].centerX, entries[0].centerY))
                lastInput = act
                return finishStep(listOf(act), 1200)
            }
            return Step(stage, emptyList(), 100, takeNote())
        }
        if (entries.isEmpty()) return advanceIntro()
        menu = entries
        menuKey = t
        return chooseEntry(t) ?: advanceIntro()
    }
}

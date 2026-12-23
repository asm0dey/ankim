package io.github.asm0dey.ankim.ui

import android.content.Context
import android.graphics.Bitmap
import android.speech.tts.TextToSpeech
import android.text.InputType
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Review
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Memory
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.session.SessionEnd
import io.github.asm0dey.ankim.session.SessionRunner
import io.github.asm0dey.ankim.session.StudyFixture
import io.github.asm0dey.ankim.session.Voice
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTextToSpeech
import java.io.File
import java.time.Duration
import java.util.Locale
import android.graphics.Color as AndroidColor

private val articles = Extra("Artikel", "der", listOf("der", "die", "das"))

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class SessionScreenTest {
    @get:Rule(order = 0)
    val study = StudyFixture()

    @get:Rule(order = 1)
    val media = TemporaryFolder()

    @get:Rule(order = 2)
    val compose = createComposeRule()

    private lateinit var voice: Voice
    private var end: SessionEnd? = null
    private var hasLeft = false
    private lateinit var view: View
    private var model by mutableStateOf<SessionViewModel?>(null)

    private val phone =
        object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }

    @Before
    fun giveVoice() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.forLanguageTag("de"))
        voice = Voice(ApplicationProvider.getApplicationContext<Context>(), media.root)
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(TextToSpeech.SUCCESS)
        phone.lifecycle.currentState = Lifecycle.State.RESUMED
    }

    @After
    fun reset() = ShadowTextToSpeech.reset()

    /** What the user sees when [answer] can't be saved, and that it comes back when it can. */
    private fun answerIsLost(
        title: String,
        fail: suspend StudyFixture.(Item) -> () -> Unit,
    ) {
        val items = data { listOf(gapCard(deck("A"), 0), gapCard(deck("B"), 1)) }
        start()
        type("la")
        val repair = data { fail(items[0]) }
        val before = data { reviews(items[0]).size + reviews(items[1]).size }
        val kurt = data { dao.kurt() }
        tap("Check")
        // Without another tap: nobody should believe that it was saved.
        await(title)
        isGone("Right!")
        compose.onNodeWithText("Your last step may not be saved", substring = true).assertIsDisplayed()
        data { reviews(items[0]).size + reviews(items[1]).size } shouldBe before
        data { dao.kurt() } shouldBe kurt

        repair()
        tap("Try again")
        type("la")
        tap("Check")
        await("Right!")
        until { data { reviews(items[0]).size + reviews(items[1]).size } == before + 1 }
    }

    @Test
    fun `an answer that doesn't fit on a full phone never looks saved`() =
        answerIsLost("Not enough space") { fillPhone(track(it, TrackKind.GAP)) }

    @Test
    fun `an answer that can't be saved for another reason doesn't blame the space`() =
        answerIsLost("That didn't work") { refuse("INSERT ON Review") }

    @Test
    fun `a session that can't even start says so, and Kurt is one tap away`() {
        data { gapCard(deck("A"), 0) }
        study.refuse("INSERT ON Session")
        start()
        await("That didn't work")
        tap("Back to Kurt")
        hasLeft shouldBe true
    }

    @Test
    fun `an exercise that couldn't be removed doesn't look removed`() {
        data { repeat(2) { gapCard(deck("A$it"), it) } }
        start()
        type("la")
        tap("Check")
        await("Right!")
        val repair = study.refuse("UPDATE OF removed ON Track")
        val question = model!!.ui as SessionUi.Question
        look()
        compose.runOnIdle { model!!.remove(question) } shouldBe true
        await("That didn't work")
        repair()
        tap("Try again")
        until { model!!.ui is SessionUi.Question }
        data { dao.tracks(question.item.id).none { it.removed } } shouldBe true
    }

    private fun phoneVoice() = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())

    private val spoken get() = phoneVoice().spokenTextList

    private fun newModel(mode: Mode) =
        SessionViewModel(
            SessionRunner(study.db, { Fsrs() }, study.settings, study.clock, voice::canSay),
            study.dao,
            voice,
            media.root,
            SavedStateHandle(
                mapOf("mode" to mode.name),
            ),
        )

    @Composable
    private fun Screen() {
        view = LocalView.current
        CompositionLocalProvider(LocalLifecycleOwner provides phone) {
            AnkimTheme {
                Surface(color = MaterialTheme.colorScheme.background) {
                    model?.let { SessionScreen(it, onLeave = { hasLeft = true }, onOver = { over -> end = over }) }
                }
            }
        }
    }

    private fun start(mode: Mode = Mode.PRACTICE) {
        model = newModel(mode)
        compose.setContent { Screen() }
    }

    private fun await(text: String) =
        compose.waitUntil("“$text” is shown", 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }

    private fun until(condition: () -> Boolean) =
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.waitForIdle()
            condition()
        }

    /** As a person does it, who needs a moment to see what is there. */
    private fun look() = ShadowSystemClock.advanceBy(Duration.ofSeconds(1))

    private fun tap(text: String) {
        await(text)
        look()
        compose.onNodeWithText(text).performClick()
    }

    private fun type(text: String) {
        until { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput(text)
    }

    private val question get() = model?.ui as SessionUi.Question

    private fun isGone(text: String) = compose.onNodeWithText(text).assertDoesNotExist()

    private fun <T> data(read: suspend StudyFixture.() -> T): T = runBlocking { study.read() }

    private suspend fun StudyFixture.reviews(item: Item): List<Review> = dao.tracks(item.id).flatMap { dao.reviews(it.id) }

    private suspend fun StudyFixture.item(
        kind: ItemKind,
        front: String,
        back: String,
        tracks: List<Track>,
        deckId: Long? = null,
        extras: List<Extra> = emptyList(),
        note: String? = null,
        gap: Gap? = null,
        image: String? = null,
    ) = add(
        Item(
            sourceKey = "$kind/$front/$back",
            deckId = deckId ?: deck("German", "de"),
            kind = kind,
            position = 0,
            front = front,
            back = back,
            extras = extras,
            note = note,
            gap = gap,
            image = image,
        ),
        tracks,
    )

    /** Known for some days, and due. */
    private fun known(
        kind: TrackKind,
        days: Float = 5f,
    ) = Track(kind = kind, memory = Memory(days, 5f, days), s90 = days, lastReviewAt = 0, dueAt = 1, queuedAt = 0, startedAt = 0)

    private suspend fun StudyFixture.dog(
        note: String? = null,
        image: String? = null,
    ) = item(
        ItemKind.WORD,
        "der Hund",
        "dog",
        listOf(Track(kind = TrackKind.FIELD, field = "Artikel", queuedAt = 0)),
        extras = listOf(articles),
        note = note,
        image = image,
    )

    private val fight = Gap("Ich sehe […] Kampf.", "den", "der", "I see the fight.", null)

    private suspend fun StudyFixture.fight(
        deckId: Long? = null,
        note: String? = null,
        track: Track = Track(kind = TrackKind.GAP, queuedAt = 0),
    ) = item(
        ItemKind.WORD,
        "der Kampf",
        "fight",
        listOf(track),
        deckId = deckId,
        gap = fight,
        note = note,
    )

    private suspend fun StudyFixture.typed(
        front: String,
        back: String,
        deckId: Long? = null,
    ) = item(ItemKind.WORD, front, back, listOf(known(TrackKind.RECALL)), deckId)

    @Test
    fun `a wrong pick shows what is right, and that it comes back`() {
        val dog = data { dog() }
        start()
        tap("die")
        await("Not quite. It's \"der\".")
        compose.onNodeWithText("der Hund").assertIsDisplayed()
        compose.onNodeWithText("You'll see it again in a moment.").assertIsDisplayed()
        tap("Continue")
        await("Pick the Artikel")
        data { reviews(dog) }.map { it.rating } shouldContainExactly listOf(Rating.AGAIN)
    }

    @Test
    fun `a right pick ends the session of one question`() {
        val dog = data { dog() }
        start()
        await("dog")
        tap("der")
        await("Right!")
        isGone("You'll see it again in a moment.")
        tap("Continue")
        until { end != null }
        end.shouldNotBeNull().growth.grew shouldBe true
        data { reviews(dog) }.map { it.rating } shouldContainExactly listOf(Rating.GOOD)
    }

    @Test
    fun `the values of a field have the colours of their order`() {
        data { dog() }
        start()
        await("das")
        val question = model!!.ui as SessionUi.Question
        choiceIndex(question, "die") shouldBe 1
        choiceIndex(question, "das") shouldBe 2
    }

    @Test
    fun `a verdict appears as a pane, so that TalkBack reads it`() {
        data { dog() }
        start()
        tap("die")
        await("Continue")
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Not quite. It's \"der\".")).assertExists()
    }

    @Test
    fun `another word with the same meaning may be tried again`() {
        val (start, _) =
            data {
                val deck = deck("German", "de")
                typed("anfangen", "to begin", deck) to
                    item(ItemKind.WORD, "beginnen", "to begin", listOf(Track(kind = TrackKind.RECALL)), deck)
            }
        start()
        type("beginnen")
        look()
        compose.onNode(hasSetTextAction()).performImeAction()
        await("That fits too. This one starts with “a”.")
        compose
            .onNode(hasSetTextAction())
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text shouldBe ""
        compose.onNodeWithText("Type the word").assertIsDisplayed()
        isGone("Continue")
        data { reviews(start) }.shouldBeEmpty()
        type("anfangen")
        tap("Check")
        await("Right!")
        data { reviews(start) } shouldHaveSize 1
    }

    @Test
    fun `a small typo is right, but the spelling is shown`() {
        data { typed("beginnen", "to begin") }
        start()
        type("beginen")
        tap("Check")
        await("Right!")
        compose.onNodeWithText("Mind the spelling: beginnen").assertIsDisplayed()
    }

    @Test
    fun `a gap is filled in the sentence`() {
        data { fight() }
        start()
        await("Fill the gap")
        compose.onNodeWithText("Ich sehe", substring = true).assertIsDisplayed()
        compose.onNodeWithText("I see the fight.").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextContains("der").assertIsFocused()
        spoken.shouldBeEmpty()
        type("der")
        tap("Check")
        await("Not quite. It's \"den\".")
        compose.onNodeWithText("Right word, wrong form").assertIsDisplayed()
        compose.onNodeWithText("Ich sehe den Kampf.").assertIsDisplayed()
        until { spoken == listOf("Ich sehe den Kampf.") }
    }

    @Test
    fun `an exercise that is wrong never comes back`() {
        val fight = data { fight() }
        start()
        type("die")
        tap("Check")
        tap("This exercise is wrong")
        await("Removed. You won't see it again.")
        // It was the last one and would have come back.
        tap("Continue")
        await("Nothing to study right now")
        data { dao.tracks(fight.id).single().removed } shouldBe true
    }

    @Test
    fun `an exercise that is wrong leaves the rest of the session alone`() {
        data {
            val deck = deck("German", "de")
            // Due, so it comes before what is new.
            fight(deck, track = known(TrackKind.GAP))
            add(
                Item(sourceKey = "b", deckId = deck, kind = ItemKind.PLAIN, position = 1, front = "Question", back = "Answer"),
                listOf(Track(kind = TrackKind.PLAIN, queuedAt = 0)),
            )
        }
        start()
        type("die")
        tap("Check")
        tap("This exercise is wrong")
        tap("Continue")
        tap("Question")
        tap("Knew it")
        until { end != null }
    }

    @Test
    fun `only gaps that were made from an example can be wrong`() {
        data { item(ItemKind.GAP, "Ich sehe […] Kampf.", "den", listOf(Track(kind = TrackKind.GAP, queuedAt = 0)), gap = fight) }
        start()
        type("den")
        tap("Check")
        await("Right!")
        isGone("This exercise is wrong")
    }

    @Test
    fun `a rule can be read before and after the answer, with its tables`() {
        data { dog(note = "Which article?\nMasculine\tder\nFeminine\tdie") }
        start()
        tap("Show the rule")
        await("Which article?")
        val masculine = compose.onNodeWithText("Masculine").assertIsDisplayed().fetchSemanticsNode()
        val feminine = compose.onNodeWithText("Feminine").fetchSemanticsNode()
        masculine.positionInRoot.x shouldBe feminine.positionInRoot.x
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)).assertExists()
        tap("Close")
        until { compose.onAllNodesWithText("Masculine").fetchSemanticsNodes().isEmpty() }
        tap("die")
        await("Continue")
        tap("Show the rule")
        await("Masculine")
    }

    @Test
    fun `without a note there is no rule`() {
        data { dog() }
        start()
        await("Pick the Artikel")
        isGone("Show the rule")
    }

    @Test
    fun `after a right first answer the user can say that they knew it already`() {
        val dog = data { dog() }
        start()
        await("Pick the Artikel")
        isGone("I know this")
        tap("der")
        await("Right!")
        tap("I know this")
        until { end != null }
        // Kurt has grown from the answer, and only once.
        data { dao.kurt() }.shouldNotBeNull().length shouldBe 1
        data { reviews(dog) }.map { it.rating } shouldContainExactly listOf(Rating.EASY)
    }

    @Test
    fun `when the last word can't be saved as known, the next session can still be left`() {
        data { dog() }
        start()
        tap("der")
        await("Right!")
        until { model!!.isOver }
        val repair = study.refuse("UPDATE OF rating ON Review")
        tap("I know this")
        await("That didn't work")
        repair()
        data { plain() }
        tap("Try again")
        await("Front")
        compose.runOnIdle { model!!.isOver } shouldBe false
    }

    @Test
    fun `the bar keeps its place and its length when the user doesn't know an answer`() {
        data { repeat(2) { gapCard(deck("A$it"), it) } }
        start()

        fun bar() =
            compose
                .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo))
                .fetchSemanticsNode()
                .run { boundsInRoot to config[SemanticsProperties.ProgressBarRangeInfo].current }
        await("I don't know")
        val before = bar()
        tap("I don't know")
        await("Continue")
        isGone("Flip")
        bar() shouldBe before
        tap("Continue")
        await("I don't know")
        bar() shouldBe before
    }

    @Test
    fun `whoever was wrong didn't know it, also when they are right later`() {
        data { dog() }
        start()
        tap("die")
        await("Continue")
        isGone("I know this")
        tap("Continue")
        tap("der")
        await("Right!")
        isGone("I know this")
    }

    @Test
    fun `a known word leaves the session, and the next one says when it comes back`() {
        data {
            val deck = deck("German", "de")
            for ((front, back) in listOf("Hund" to "dog", "Maus" to "mouse", "Katze" to "cat", "Pferd" to "horse")) {
                item(ItemKind.WORD, front, back, listOf(Track(kind = TrackKind.UNDERSTAND, queuedAt = 0)), deck)
            }
        }
        start()
        await("Pick the meaning")
        val first = question.item
        tap(first.back)
        await("Right!")
        tap("I know this")
        await("See you in two months")
        question.item shouldNotBe first
        // The bar stays where the right answer took it.
        question.run { done to total } shouldBe (1 to 4)
    }

    @Test
    fun `in Flip the user can say that they knew a card once they have seen its back`() {
        data {
            val deck = deck("German", "de")
            for (i in 1..2) {
                add(
                    Item(sourceKey = "$i", deckId = deck, kind = ItemKind.PLAIN, position = i, front = "Front $i", back = "Back $i"),
                    listOf(Track(kind = TrackKind.PLAIN, queuedAt = 0)),
                )
            }
        }
        start(Mode.FLIP)
        await("Do you know it?")
        val first = question.item
        isGone("I know this")
        tap(first.front)
        await(first.back)
        tap("I know this")
        await("See you in two months")
        question.item shouldNotBe first
    }

    private suspend fun StudyFixture.plain() = item(ItemKind.PLAIN, "Front", "Back", listOf(Track(kind = TrackKind.PLAIN, queuedAt = 0)))

    @Test
    fun `a card is flipped and rated with buttons`() {
        val card = data { plain() }
        start(Mode.FLIP)
        await("Front")
        isGone("Knew it")
        tap("Front")
        await("Back")
        tap("Forgot")
        await("Tap the card to flip it")
        tap("Front")
        tap("Knew it")
        until { end != null }
        data { reviews(card) }.map { it.rating } shouldContainExactly listOf(Rating.AGAIN, Rating.GOOD)
    }

    @Test
    fun `a card is rated by swiping, but only once it was flipped`() {
        val card = data { plain() }
        start(Mode.FLIP)
        await("Front")
        look()
        compose.onNodeWithText("Front").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        data { reviews(card) }.shouldBeEmpty()
        tap("Front")
        await("Back")
        look()
        compose.onNodeWithText("Back").performTouchInput { swipeLeft() }
        await("Tap the card to flip it")
        tap("Front")
        await("Back")
        look()
        compose.onNodeWithText("Back").performTouchInput { swipeRight() }
        until { end != null }
        data { reviews(card) }.map { it.rating } shouldContainExactly listOf(Rating.AGAIN, Rating.GOOD)
    }

    private suspend fun StudyFixture.animals(language: String? = "de") {
        val deck = deck("German", language)
        item(ItemKind.WORD, "Katze", "cat", listOf(known(TrackKind.UNDERSTAND)), deck)
        for ((front, back) in listOf("Hund" to "dog", "Maus" to "mouse", "Pferd" to "horse")) {
            item(ItemKind.WORD, front, back, listOf(Track(kind = TrackKind.UNDERSTAND)), deck)
        }
    }

    @Test
    fun `a word is heard at once, and shown when the user can't listen`() {
        data { animals() }
        start()
        await("What do you hear?")
        until { spoken == listOf("Katze") }
        isGone("Katze")
        tap("Play the word")
        until { spoken == listOf("Katze", "Katze") }
        tap("Can't listen now")
        await("Katze")
        compose.onNodeWithText("Pick the meaning").assertIsDisplayed()
        tap("cat")
        await("Right!")
        data { dao.lastDurations(1) } shouldHaveSize 1
    }

    @Test
    fun `the sound of a card doesn't give its answer away`() {
        data {
            item(ItemKind.WORD, "Katze", "cat", listOf(known(TrackKind.RECALL)))
        }
        start()
        await("Type the word")
        isGone("Listen")
        type("Katze")
        spoken.shouldBeEmpty()
        tap("Check")
        until { spoken == listOf("Katze") }
        compose.onNodeWithText("Listen").assertIsDisplayed()
    }

    @Test
    fun `turning the phone keeps a half-typed answer`() {
        data { typed("beginnen", "to begin") }
        val restoration = StateRestorationTester(compose)
        model = newModel(Mode.PRACTICE)
        restoration.setContent { Screen() }
        type("begi")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNode(hasSetTextAction()).assertTextContains("begi")
    }

    @Test
    fun `after the app was killed the same question is there, with what was typed`() {
        data {
            val deck = deck("German", "de")
            for (word in listOf("beginnen", "laufen", "singen")) typed(word, "to $word", deck)
        }
        val restoration = StateRestorationTester(compose)
        model = newModel(Mode.PRACTICE)
        restoration.setContent { Screen() }
        type("begi")
        val before = (model!!.ui as SessionUi.Question).exercise
        model = null
        model = newModel(Mode.PRACTICE)
        restoration.emulateSavedInstanceStateRestore()
        until { model!!.ui is SessionUi.Question }
        (model!!.ui as SessionUi.Question).exercise shouldBe before
        compose.onNode(hasSetTextAction()).assertTextContains("begi")
    }

    @Test
    fun `a second tap doesn't answer what the user hasn't seen`() {
        val dog = data { dog() }
        start()
        await("die")
        // The question has only just appeared.
        compose.onNodeWithText("die").performClick()
        isGone("Continue")
        tap("die")
        await("Continue")
        compose.onNodeWithText("Continue").performClick()
        compose.onNodeWithText("Continue").assertIsDisplayed()
        tap("Continue")
        await("die")
        compose.onNodeWithText("die").performClick()
        compose.waitForIdle()
        isGone("Continue")
        data { reviews(dog) } shouldHaveSize 1
    }

    @Test
    fun `Enter checks an answer, but not an empty one`() {
        data { typed("Katze", "cat") }
        start()
        type("")
        look()
        compose.onNode(hasSetTextAction()).performImeAction()
        isGone("Continue")
        type("Katze")
        compose.onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        await("Right!")
    }

    @Test
    fun `whoever has no idea can say so`() {
        val cat = data { typed("Katze", "cat") }
        start()
        tap("I don't know")
        await("Not quite. It's \"Katze\".")
        data { reviews(cat) }.single().rating shouldBe Rating.AGAIN
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `the keyboard makes no suggestions and knows the language`() {
        data { typed("Katze", "cat") }
        val info = EditorInfo()
        val spy =
            PlatformTextInputInterceptor { request, next ->
                request.createInputConnection(info)
                next.startInputMethod(request)
            }
        model = newModel(Mode.PRACTICE)
        compose.setContent { InterceptPlatformTextInput(spy) { Screen() } }
        type("K")
        compose.waitForIdle()
        (info.inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) shouldBe InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        (info.inputType and InputType.TYPE_TEXT_FLAG_AUTO_CORRECT) shouldBe 0
        info.hintLocales?.toLanguageTags() shouldBe "de"
    }

    @Test
    fun `time in the background doesn't count`() {
        val dog = data { dog() }
        start()
        await("der")
        ShadowSystemClock.advanceBy(Duration.ofSeconds(4))
        compose.runOnIdle { phone.lifecycle.currentState = Lifecycle.State.CREATED }
        ShadowSystemClock.advanceBy(Duration.ofMinutes(10))
        compose.runOnIdle { phone.lifecycle.currentState = Lifecycle.State.RESUMED }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        compose.onNodeWithText("der").performClick()
        await("Continue")
        until { data { reviews(dog) }.isNotEmpty() }
        // Compose's own waiting may add some milliseconds.
        val seconds = data { reviews(dog) }.single().durationMs / 1000
        seconds.toInt() shouldBe 7
    }

    @Test
    fun `the user can change to Flip and back in the middle`() {
        val dog = data { dog() }
        start()
        await("Pick the Artikel")
        look()
        compose.onNodeWithText("Flip").performClick()
        await("Tap the card to flip it")
        look()
        compose.onNodeWithText("Practice").performClick()
        await("Pick the Artikel")
        data { reviews(dog) }.shouldBeEmpty()
    }

    @Test
    fun `closing leaves the session as it is`() {
        data { dog() }
        start()
        await("der")
        compose.onNodeWithContentDescription("Close the session").performClick()
        hasLeft shouldBe true
        data { dao.lastSession() }.shouldNotBeNull().finishedAt shouldBe null
    }

    @Test
    fun `closing after the last answer still ends the session`() {
        data { dog() }
        start()
        tap("der")
        await("Right!")
        until { data { dao.lastSession() }!!.finishedAt != null }
        look()
        compose.onNodeWithContentDescription("Close the session").performClick()
        until { end != null }
        hasLeft shouldBe false
    }

    @Test
    fun `a session whose last answer was given before the app was killed is finished at once`() {
        data {
            dog()
            runner().startOrResume(Mode.PRACTICE)
            runner().run {
                startOrResume(Mode.PRACTICE)
                answer(Rating.GOOD, 1_000)
            }
        }
        start()
        until { end != null }
    }

    @Test
    fun `with nothing to study it says so and leads home`() {
        start()
        await("Nothing to study right now")
        tap("Back to Kurt")
        hasLeft shouldBe true
    }

    @Test
    fun `when only the limit holds cards back it says that more come tomorrow`() {
        data {
            useUpNewCards()
            words(deck("Next"), 3)
        }
        start()
        await("Nothing to study right now")
        compose.onNodeWithText("Today's new cards are done. More come tomorrow.").assertIsDisplayed()
        isGone("Every card is resting. Kurt is off for a nap, too.")
    }

    /** As the phone tells it when the keyboard comes up. */
    private fun showKeyboard(height: Int) =
        compose.runOnIdle {
            val insets = WindowInsetsCompat.Builder().setInsets(Type.ime(), Insets.of(0, 0, 0, height)).setVisible(Type.ime(), true)
            ViewCompat.dispatchApplyWindowInsets(view, insets.build())
        }

    @Test
    @Config(qualifiers = "w890dp-h250dp")
    fun `a low window without a keyboard keeps its buttons`() {
        data { fight() }
        start()
        await("Fill the gap")
        compose.onNodeWithContentDescription("Close the session").assertIsDisplayed()
        compose.onNodeWithText("Flip").assertIsDisplayed()
        compose.onNodeWithText("I don't know").assertIsDisplayed()
        showKeyboard(100)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Close the session").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w890dp-h411dp")
    fun `there is room to type when the phone is on its side`() {
        data { fight() }
        start()
        await("Fill the gap")
        showKeyboard(286)
        type("den")
        compose.waitForIdle()
        val field = compose.onNode(hasSetTextAction())
        // The whole line of text, if not all of the space below it.
        field.fetchSemanticsNode().boundsInRoot.height shouldBeGreaterThan 40f
        compose.onNodeWithText("Check").performScrollTo()
        tap("Check")
        await("Right!")
    }

    @Test
    fun `with nothing to study it looks again when the user comes back`() {
        start()
        await("Nothing to study right now")
        compose.runOnIdle { phone.lifecycle.currentState = Lifecycle.State.CREATED }
        data { fight() }
        compose.runOnIdle { phone.lifecycle.currentState = Lifecycle.State.RESUMED }
        await("Fill the gap")
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp", fontScale = 2f)
    fun `on a small screen with large letters the answer buttons can be reached`() {
        data { fight(note = "A rule") }
        start()
        await("Fill the gap")
        val bounds =
            compose
                .onNodeWithText("I don't know")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        bounds.bottom.toInt() shouldBeLessThan 569
        type("die")
        tap("Check")
        compose.onNodeWithText("Continue").assertIsDisplayed()
    }

    private suspend fun StudyFixture.gap(
        gap: Gap,
        language: String = "de",
        note: String? = null,
    ) = item(
        ItemKind.GAP,
        gap.sentence.replace("[…]", gap.answer),
        gap.answer,
        listOf(Track(kind = TrackKind.GAP, queuedAt = 0)),
        deckId = deck("Sentences", language),
        gap = gap,
        note = note,
    )

    @Test
    fun `a gap to flip says what belongs there`() {
        data { gap(fight) }
        start(Mode.FLIP)
        await("Ich sehe (gap, hint: der) Kampf.")
        gapToFlip(fight, Color.Red).text shouldBe "Ich sehe […\u00A0(\u2068der\u2069)] Kampf."
        tap("Ich sehe (gap, hint: der) Kampf.")
        await("Ich sehe den Kampf.")
    }

    @Test
    fun `a gap to flip without a hint is only a gap`() {
        val gap = fight.copy(hint = null)
        data { gap(gap) }
        start(Mode.FLIP)
        await("Ich sehe (gap) Kampf.")
        gapToFlip(gap, Color.Red).text shouldBe "Ich sehe […] Kampf."
    }

    @Test
    fun `a gap that is too long to type has its hint in Practice, too`() {
        data { gap(Gap("Er will […].", "so bald wie möglich gehen", "to leave soon", null, null)) }
        start()
        await("Er will (gap, hint: to leave soon).")
        compose.onNodeWithText("Tap the card to flip it").assertIsDisplayed()
    }

    private val german = Gap("Ich warte auf […].", "dich", "du", "I wait for you.", null)
    private val arabic = Gap("أنا أسكن في […].", "بيت", "منزل", "I live in a house.", null)

    private fun direction(text: String): ResolvedTextDirection {
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(
                text,
                substring = true,
                useUnmergedTree = true,
            ).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                it(layouts)
            }
        return layouts.single().getParagraphDirection(0)
    }

    /** How far to the right the middle of it is. */
    private fun SemanticsNodeInteraction.x() = fetchSemanticsNode().boundsInRoot.center.x

    @Test
    @Config(qualifiers = "ar-ldrtl-w360dp-h740dp")
    fun `a German sentence runs from left to right on an Arabic phone`() {
        data { gap(german) }
        start()
        await("Fill the gap")
        direction("Ich warte") shouldBe ResolvedTextDirection.Ltr
        compose.onNode(hasSetTextAction()).x() shouldBeGreaterThan compose.onNodeWithText("Ich warte", substring = true).x()
        type("dich")
        tap("Check")
        await("Right!")
        direction("Ich warte auf dich.") shouldBe ResolvedTextDirection.Ltr
    }

    @Test
    fun `an Arabic sentence runs from right to left on a German phone`() {
        data { gap(arabic, "ar") }
        start()
        await("Fill the gap")
        direction("أنا أسكن") shouldBe ResolvedTextDirection.Rtl
        compose.onNode(hasSetTextAction()).x() shouldBeLessThan compose.onNodeWithText("أنا أسكن", substring = true).x()
        direction("I live in a house.") shouldBe ResolvedTextDirection.Ltr
        type("بيت")
        tap("Check")
        await("Right!")
        direction("أنا أسكن في بيت.") shouldBe ResolvedTextDirection.Rtl
    }

    @Test
    fun `a hint in another script doesn't turn a sentence that starts with the gap`() {
        val sentences =
            listOf(
                Gap("[…] كبير.", "بيت", "house", null, null) to ResolvedTextDirection.Rtl,
                Gap("[…] ist groß.", "Das Haus", "بيت", null, null) to ResolvedTextDirection.Ltr,
            )
        val directions = mutableMapOf<Gap, ResolvedTextDirection>()
        compose.setContent {
            AnkimTheme {
                for ((gap) in sentences) {
                    Text(
                        gapToFlip(gap, Color.Red),
                        style = MaterialTheme.typography.headlineMedium,
                        onTextLayout = { directions[gap] = it.getParagraphDirection(0) },
                    )
                }
            }
        }
        compose.waitForIdle()
        directions shouldBe sentences.toMap()
    }

    @Test
    fun `an Arabic table starts on the right`() {
        data { gap(arabic, "ar", note = "مذكر\tمؤنث\nهو\tهي") }
        start()
        tap("Show the rule")
        await("مذكر")
        compose.onNodeWithText("مذكر").x() shouldBeGreaterThan compose.onNodeWithText("مؤنث").x()
        // The table is narrow, and the sheet is 360 wide.
        compose.onNodeWithText("مؤنث").x() shouldBeGreaterThan 180f
    }

    @Test
    @Config(qualifiers = "ar-ldrtl-w360dp-h740dp")
    fun `a German table starts on the left on an Arabic phone`() {
        data { gap(german, note = "\tMaskulin\tFeminin\nNominativ\tder\tdie") }
        start()
        tap("Show the rule")
        await("Maskulin")
        compose.onNodeWithText("Maskulin").x() shouldBeLessThan compose.onNodeWithText("Feminin").x()
    }

    @Test
    fun `nothing is heard after the user has left the app`() {
        data { gap(fight) }
        start()
        type("den")
        tap("Check")
        await("Right!")
        until { spoken == listOf("Ich sehe den Kampf.") }
        phoneVoice().isStopped shouldBe false
        compose.runOnIdle { phone.lifecycle.currentState = Lifecycle.State.CREATED }
        until { phoneVoice().isStopped }
    }

    @Test
    fun `a word that was about to be spoken isn't heard after the user has left the app`() {
        data { gap(fight) }
        start()
        type("den")
        await("Check")
        look()
        compose.runOnIdle {
            model!!.type(model!!.ui as SessionUi.Question, "den") shouldBe true
            phone.lifecycle.currentState = Lifecycle.State.CREATED
        }
        until { spoken.isNotEmpty() && phoneVoice().isStopped }
    }

    /** A magenta picture, a colour that nothing else has. */
    private fun picture(
        width: Int,
        height: Int,
        name: String = "picture",
    ): String {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.MAGENTA) }
        File(media.root, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return name
    }

    /** Where the picture is on the screen, or null. */
    private fun shown(): IntRect? {
        compose.waitForIdle()
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val columns = (0 until pixels.width).filter { x -> (0 until pixels.height).any { pixels[x, it] == Color.Magenta } }
        val rows = (0 until pixels.height).filter { y -> (0 until pixels.width).any { pixels[it, y] == Color.Magenta } }
        return if (rows.isEmpty()) null else IntRect(columns.first(), rows.first(), columns.last() + 1, rows.last() + 1)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a picture is shown after the answer, whole, and as large as there is room`() {
        data { dog(image = picture(400, 600)) }
        start()
        await("die")
        shown() shouldBe null
        tap("die")
        await("You'll see it again in a moment.")
        val area = shown().shouldNotBeNull()
        area.height shouldBeGreaterThan 120
        (area.width / area.height.toFloat()) shouldBe (2 / 3f plusOrMinus 0.03f)
        area.bottom.toFloat() shouldBeLessThan
            compose
                .onNodeWithText("Not quite. It's \"der\".")
                .fetchSemanticsNode()
                .boundsInRoot.top
        for (text in listOf("Not quite. It's \"der\".", "der Hund", "Continue")) compose.onNodeWithText(text).assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a picture is whole even with the longest verdict`() {
        val gap = Gap("Ich trinke aus […] Tasse.", "der", "die", "I drink from the cup.", null)
        data {
            val track = Track(kind = TrackKind.GAP, queuedAt = 0)
            item(ItemKind.WORD, "die Tasse", "cup", listOf(track), gap = gap, note = "A rule", image = picture(400, 600))
        }
        start()
        type("die")
        tap("Check")
        await("Right word, wrong form")
        val area = shown().shouldNotBeNull()
        (area.width / area.height.toFloat()) shouldBe (2 / 3f plusOrMinus 0.03f)
        compose.onNodeWithText("Not quite. It's \"der\".").assertIsDisplayed()
        compose.onNodeWithText("This exercise is wrong").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a small picture isn't blown up`() {
        data { dog(image = picture(40, 60)) }
        start()
        tap("der")
        await("Right!")
        shown()?.size shouldBe IntSize(40, 60)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a small picture has a dp for each of its pixels on a sharp screen`() {
        data { dog(image = picture(40, 60)) }
        start()
        tap("der")
        await("Right!")
        shown()?.size shouldBe IntSize(120, 180)
    }

    @Test
    @Config(qualifiers = "w360dp-h1000dp-xxhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a large picture is read as sharp as it is drawn, but not in full`() {
        val name = picture(3000, 4500)
        data { dog(image = name) }
        start()
        tap("der")
        await("Right!")
        val drawn = shown().shouldNotBeNull()
        val read = readPicture(media.root, name).shouldNotBeNull()
        read.height shouldBeGreaterThanOrEqual drawn.height
        read.height shouldBeLessThan 4500
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a picture is on the back of a card`() {
        data { item(ItemKind.WORD, "Katze", "cat", listOf(Track(kind = TrackKind.UNDERSTAND, queuedAt = 0)), image = picture(400, 600)) }
        start(Mode.FLIP)
        await("Katze")
        shown() shouldBe null
        tap("Katze")
        await("cat")
        val area = shown().shouldNotBeNull()
        (area.width / area.height.toFloat()) shouldBe (2 / 3f plusOrMinus 0.03f)
        compose.onNodeWithText("Knew it").assertIsDisplayed()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a picture doesn't give away what is heard`() {
        data {
            val deck = deck("German", "de")
            item(ItemKind.WORD, "Katze", "cat", listOf(known(TrackKind.UNDERSTAND)), deck, image = picture(400, 600))
            for ((front, back) in listOf("Hund" to "dog", "Maus" to "mouse", "Pferd" to "horse")) {
                item(ItemKind.WORD, front, back, listOf(Track(kind = TrackKind.UNDERSTAND)), deck)
            }
        }
        start()
        await("What do you hear?")
        shown() shouldBe null
        tap("Can't listen now")
        await("Pick the meaning")
        shown() shouldBe null
        tap("cat")
        await("Right!")
        shown().shouldNotBeNull()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `a picture that is missing, broken or somewhere else isn't shown, and leaves no hole`() {
        File(media.root, "broken").writeText("no picture")
        picture(400, 600, "../outside")
        compose.setContent { Screen() }
        val places =
            listOf(null, "gone", "broken", "../outside").map { image ->
                val deck =
                    data {
                        deck("German", "de").also {
                            item(ItemKind.WORD, "Katze", "cat", listOf(Track(kind = TrackKind.UNDERSTAND, queuedAt = 0)), it, image = image)
                        }
                    }
                model = newModel(Mode.FLIP)
                tap("Katze")
                await("cat")
                shown() shouldBe null
                data { dao.deleteDeck(deck) }
                compose.onNodeWithText("cat", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            }
        places.distinct() shouldHaveSize 1
        File(media.root, "../outside").delete()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp", fontScale = 2f)
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `on a small screen with large letters a picture doesn't push the button away`() {
        data { dog(image = picture(400, 600)) }
        start()
        await("Pick the Artikel")
        compose.onNodeWithText("die").performScrollTo()
        tap("die")
        await("Continue")
        compose.onNodeWithText("Continue").assertIsDisplayed()
        compose.onNodeWithText("Not quite. It's \"der\".").assertIsDisplayed()
    }
}

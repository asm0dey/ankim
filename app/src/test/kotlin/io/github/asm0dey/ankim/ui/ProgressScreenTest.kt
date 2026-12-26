package io.github.asm0dey.ankim.ui

import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.data.DeckProgress
import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.session.StudyFixture
import io.github.asm0dey.ankim.session.growth
import io.github.asm0dey.ankim.session.know
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class ProgressScreenTest {
    @get:Rule(order = 0)
    val study = StudyFixture()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private fun Track.waits(days: Long) =
        copy(startedAt = 0, lastReviewAt = 1_000, dueAt = 1_000 + Duration.ofDays(days).toMillis(), imported = true)

    private fun show() {
        val model = ProgressViewModel(study.dao, { Fsrs() }, study.clock)
        compose.setContent { AnkimTheme { Surface { ProgressScreen(model, onLeave = {}) } } }
        compose.waitUntil(5_000) { model.progress != null }
    }

    private fun isShown(text: String) = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()

    @Test
    fun `a word is as strong as its weaker direction, and its forms count apart`() =
        runBlocking<Unit> {
            val deck = study.deck("Spanish")
            for ((understand, recall) in listOf(200L to 90L, 89L to 100L, 30L to 30L, 60L to 29L, 7L to 7L, 60L to 6L)) {
                study.word(deck, "$understand/$recall") { it.waits(if (it.kind == TrackKind.UNDERSTAND) understand else recall) }
            }
            study.word(deck, "recall not started") { if (it.kind == TrackKind.UNDERSTAND) it.waits(60) else it }
            study.word(deck, "new", extras = listOf(Extra("Plural", "-s", emptyList())))
            study.word(deck, "known form", extras = listOf(Extra("Plural", "-s", emptyList()))) {
                if (it.kind == TrackKind.FIELD) it.waits(30) else it
            }
            study.word(deck, "removed") { it.copy(removed = true) }
            study.gapCard(deck, 0)

            study.dao.deckProgress() shouldContainExactly
                listOf(
                    DeckProgress(
                        deck,
                        "Spanish",
                        veryStrong = 1,
                        strong = 2,
                        growing = 2,
                        weak = 2,
                        unseen = 2,
                        gaps = 1,
                        knownGaps = 0,
                        forms = 2,
                        knownForms = 1,
                    ),
                )
        }

    @Test
    fun `the weeks add up to what is known now, and a forgotten word is gone again`() =
        runBlocking<Unit> {
            val deck = study.deck("Spanish")
            study.words(deck, 30)
            val runner = study.runner()
            runner.know(3)
            study.clock.pass(Duration.ofDays(8))
            runner.know(2)
            // The words that were known in the first week come back, and one is forgotten.
            study.clock.pass(Duration.ofDays(70))
            val before = growth(study.dao, Fsrs(), study.clock.millis())
            before.ends shouldHaveSize 12
            before.known.getValue(deck).run { first() to last() } shouldBe (3 to 5)
            val forgotten =
                study.dao
                    .startedWords()
                    .first()
                    .track
            var state = runner.startOrResume(Mode.PRACTICE)
            while (state.exercise != null) {
                val isForgotten = state.exercise?.trackId == forgotten.id && study.dao.reviews(forgotten.id).size == 1
                state = runner.answer(if (isForgotten) Rating.AGAIN else Rating.GOOD, 1_000)
            }

            val now = growth(study.dao, Fsrs(), study.clock.millis())
            now.known.getValue(deck).last() shouldBe
                study.dao
                    .deckProgress()
                    .single()
                    .known
            now.known.getValue(deck).last() shouldBe 4
            now.weekAgo.getValue(deck) shouldBe 5
        }

    @Test
    fun `it shows all decks, or the one that is chosen`() {
        runBlocking {
            study.words(study.deck("Spanish::Verbs"), 2) { it.waits(40) }
            study.words(study.deck("German"), 3) { it.waits(40) }
        }
        show()
        isShown("5 words known")
        isShown("Spanish › Verbs")
        isShown("Strong: 3")
        compose.onNodeWithText("All decks").performScrollTo().performClick()
        // The deck itself is behind the dialog.
        compose.onAllNodesWithText("German").run { get(fetchSemanticsNodes().lastIndex) }.performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Spanish › Verbs").assertDoesNotExist()
        compose.onAllNodesWithText("3 words known").fetchSemanticsNodes() shouldHaveSize 2
    }

    @Test
    fun `in the first week there is no chart yet`() {
        runBlocking {
            study.words(study.deck("Spanish"), 10)
            study.runner().know(2)
        }
        show()
        isShown("This is your first week. After it, you'll see here how the number grows.")
        compose.onAllNodesWithText("+2 in the last 7 days").fetchSemanticsNodes() shouldHaveSize 2
    }
}

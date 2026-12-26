package io.github.asm0dey.ankim.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.KurtRow
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.data.ankimDatabase
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.importer.ImportState
import io.github.asm0dey.ankim.importer.ImportSummary
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.studyDay
import io.github.asm0dey.ankim.session.SessionRunner
import io.github.asm0dey.ankim.session.StudyFixture
import io.github.asm0dey.ankim.session.Today
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class HomeScreenTest {
    @get:Rule(order = 0)
    val study = StudyFixture()

    @get:Rule(order = 1)
    val compose = createComposeRule()

    private var home by mutableStateOf<Home?>(null)
    private val chosen = mutableListOf<Mode>()
    private var addsDeck = false
    private var opensSettings = false
    private var adding by mutableStateOf<ImportState>(ImportState.Idle)
    private val today get() = studyDay(study.clock.instant(), study.clock.zone)

    /** The home screen of someone with this Kurt, who last studied [daysAgo]. */
    private fun show(
        kurt: Kurt? = null,
        daysAgo: Long = 1,
        hasDeck: Boolean = true,
        prepare: suspend StudyFixture.() -> Unit = {},
    ) {
        runBlocking {
            if (hasDeck) study.words(study.deck("Any"), 30)
            kurt?.let { study.dao.saveKurt(KurtRow(it.copy(lastDay = today.minusDays(daysAgo)))) }
            study.prepare()
            load()
        }
        compose.setContent {
            AnkimTheme {
                Surface {
                    home?.let {
                        HomeScreen(it, adding, chosen::add, { addsDeck = true }, { opensSettings = true }, onProgress = {})
                    }
                }
            }
        }
    }

    private suspend fun load() {
        home = HomeViewModel(study.runner(), study.dao, study.settings, study.clock).also { it.load() }.home
    }

    private fun isShown(text: String) = compose.onNodeWithText(text, substring = true).assertIsDisplayed()

    private fun texts() =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { it.config[SemanticsProperties.Text] }
            .map { it.text }

    @Test
    fun `it shows Kurt, his days, his cubes and both ways to study`() {
        show(Kurt(13, streak = 9, bestStreak = 20, cubes = 2))
        compose.onNodeWithText("13").assertIsDisplayed()
        compose.onNodeWithText("days long").assertIsDisplayed()
        isShown("9 days in a row")
        isShown("Best: 20")
        isShown("2 ice cubes")
        compose.onNodeWithText("Practice", substring = true).performClick()
        compose.onNodeWithText("Flip cards").performClick()
        chosen shouldContainExactly listOf(Mode.PRACTICE, Mode.FLIP)
    }

    @Test
    fun `it never counts what is due, and never splits what is studied`() {
        show(Kurt(13, 9, 20, 2)) {
            val item = word(deck("Late"), "late") { it.copy(dueAt = 1, lastReviewAt = 0, startedAt = 0) }
            track(item, TrackKind.UNDERSTAND)
        }
        texts().filter { Regex("due|overdue|waiting|vocabulary|grammar|points|hearts", RegexOption.IGNORE_CASE) in it }.shouldBeEmpty()
        texts().filter { "30" in it || "31" in it }.shouldBeEmpty()
    }

    @Test
    fun `without a deck there is one button, and the settings`() {
        show(hasDeck = false)
        compose.onAllNodes(hasClickAction()).fetchSemanticsNodes() shouldHaveSize 2
        compose.onNodeWithText("Settings").performClick()
        opensSettings shouldBe true
        compose.onNodeWithText("to earn a stripe", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Add your first deck").performClick()
        addsDeck shouldBe true
    }

    @Test
    fun `another deck can be added, and an import is never lost from sight`() {
        show()
        compose.onNodeWithText("Add a deck").performClick()
        addsDeck shouldBe true
        for (
        (state, words) in listOf(
            ImportState.Running(0.5f) to "Adding cards…",
            ImportState.Done(ImportSummary(1, 0, 0)) to "Cards added",
            ImportState.Failed(null) to "Cards not added",
        )
        ) {
            adding = state
            isShown(words)
        }
    }

    @Test
    fun `Kurt says how he is`() {
        show(Kurt(13, 9, 20, 2))
        isShown("I'm 13 days long. Four minutes and I earn my next stripe.")
        for (
        (kurt, daysAgo, words) in listOf(
            Triple(Kurt(12, 9, 20, 2), 1L, "I'm 12 days long. Four minutes and I grow by a day."),
            Triple(Kurt(12, 9, 20, 2), 0L, "I'm 12 days long. See you tomorrow!"),
            Triple(Kurt(13, 9, 20, 1), 2L, "Brrr! Your ice cube kept me at 13 days. Study with me and I thaw."),
            Triple(Kurt(13, 9, 20, 2), 3L, "Brrr! Your ice cubes kept me at 13 days. Study with me and I thaw."),
            Triple(Kurt(13, 9, 20, 0), 14L, "There you are! I only lost one stripe. We can knit it back."),
            Triple(Kurt(5, 5, 5, 0), 14L, "There you are! I missed you. Let's grow again."),
        )
        ) {
            runBlocking {
                study.dao.saveKurt(KurtRow(kurt.copy(lastDay = today.minusDays(daysAgo))))
                load()
            }
            isShown(words)
        }
    }

    @Test
    fun `it says how far the next stripe is, and whether an ice cube comes with it`() {
        show(Kurt(13, 9, 20, 2))
        isShown("Study 1 more day to earn a stripe and an ice cube.")
        for (
        (kurt, daysAgo, words) in listOf(
            Triple(Kurt(14, 9, 20, 2), 0L, "Study 7 more days to earn a stripe and an ice cube."),
            Triple(Kurt(12, 9, 20, 3), 1L, "Study 2 more days to earn a stripe."),
            // One of the three was spent on the missed day.
            Triple(Kurt(12, 9, 20, 3), 2L, "Study 2 more days to earn a stripe and an ice cube."),
        )
        ) {
            runBlocking {
                study.dao.saveKurt(KurtRow(kurt.copy(lastDay = today.minusDays(daysAgo))))
                load()
            }
            isShown(words)
        }
    }

    @Test
    fun `a session that was left can be continued, but only today`() {
        show(Kurt(12, 9, 20, 2)) {
            runner().run {
                startOrResume(Mode.FLIP)
                answer(Rating.GOOD, 1_000)
            }
        }
        compose.onNodeWithText("Continue flipping").performClick()
        compose.onNodeWithText("Practice").performClick()
        chosen shouldContainExactly listOf(Mode.FLIP, Mode.PRACTICE)
        study.clock.pass(Duration.ofDays(1))
        runBlocking { load() }
        compose.onNodeWithText("Continue flipping").assertDoesNotExist()
    }

    @Test
    fun `a session without an answer is nothing to continue`() {
        show { runner().startOrResume(Mode.PRACTICE) }
        isShown("Practice, 4 min")
    }

    @Test
    fun `without anything to study today it offers no practice, and promises no growth`() {
        show(Kurt(12, 9, 20, 2)) { useUpNewCards() }
        isShown("Today's new cards are done. More come tomorrow.")
        compose.onNodeWithText("Practice", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Four minutes", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Flip cards").performClick()
        chosen shouldContainExactly listOf(Mode.FLIP)

        runBlocking {
            study.dao.saveKurt(KurtRow(Kurt(12, 9, 20, 2, lastDay = today)))
            load()
        }
        isShown("See you tomorrow!")
        isShown("Today's new cards are done. More come tomorrow.")

        study.clock.pass(Duration.ofDays(1))
        runBlocking { load() }
        isShown("Practice, 4 min")
    }

    @Test
    fun `a session that has nothing left can't be continued`() {
        show(Kurt(12, 9, 20, 2)) {
            runner().run {
                startOrResume(Mode.PRACTICE)
                answer(Rating.AGAIN, 1_000)
            }
            dao.decks().forEach { dao.setEnabled(it.id, false) }
        }
        isShown("Nothing to study right now")
        compose.onNodeWithText("Continue practicing").assertDoesNotExist()
        isShown("Flip cards")
    }

    /** An import holds the database for minutes. */
    @Test
    fun `home doesn't wait for someone who writes`() =
        runBlocking<Unit> {
            val file = ankimDatabase(ApplicationProvider.getApplicationContext(), "home.db").build()
            val deck = file.dao().insertDeck(Deck(name = "Any", enabled = true, language = null))
            val item = Item(sourceKey = "a", deckId = deck, kind = ItemKind.PLAIN, position = 0, front = "a", back = "b")
            val id = file.dao().insertItems(listOf(item)).single()
            file.dao().insertTracks(listOf(Track(itemId = id, kind = TrackKind.PLAIN, queuedAt = 0)))
            file.dao().saveKurt(KurtRow(Kurt(12, 9, 20, 2, lastDay = today.minusDays(1))))
            val runner = SessionRunner(file, { Fsrs() }, study.settings, study.clock) { _, _ -> false }
            val model = HomeViewModel(runner, file.dao(), study.settings, study.clock)
            val writes = CompletableDeferred<Unit>()
            val isDone = CompletableDeferred<Unit>()
            val writer =
                launch(Dispatchers.IO) {
                    file.withTransaction {
                        file.dao().insertDeck(Deck(name = "New", enabled = true, language = null))
                        writes.complete(Unit)
                        isDone.await()
                    }
                }
            writes.await()

            withTimeoutOrNull(10_000) { model.load() }
            val seen = model.home
            isDone.complete(Unit)
            writer.join()
            file.close()

            seen?.last?.length shouldBe 12
            seen?.toStudy shouldBe Today.EXERCISES
        }

    @Test
    fun `Kurt is there before it is known what there is to study, and nothing is promised until then`() {
        runBlocking {
            study.words(study.deck("Any"), 30)
            study.dao.saveKurt(KurtRow(Kurt(12, 9, 20, 2, lastDay = today.minusDays(1))))
        }
        val gate = CompletableDeferred<Unit>()
        val slow =
            SessionRunner(study.db, {
                gate.await()
                Fsrs()
            }, study.settings, study.clock) { _, _ -> false }
        val model = HomeViewModel(slow, study.dao, study.settings, study.clock)
        compose.setContent {
            LaunchedEffect(Unit) { model.load() }
            AnkimTheme { Surface { model.home?.let { HomeScreen(it, adding, chosen::add, {}, {}, {}) } } }
        }

        fun awaitText(text: String) =
            compose.waitUntil("“$text” is shown", 30_000) {
                compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
            }
        awaitText("9 days in a row")
        isShown("One moment")
        compose.onNodeWithText("Four minutes", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Practice", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Flip cards").assertDoesNotExist()

        gate.complete(Unit)
        awaitText("Practice, 4 min")
        isShown("Four minutes and I grow by a day.")
        isShown("Flip cards")
        // The app comes back from the background: what was found today stays until there is news.
        val seen = model.home
        runBlocking { model.load(isBack = true) }
        model.home shouldBe seen
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp", fontScale = 2f)
    fun `both buttons can be reached on a small screen with large letters`() {
        show(Kurt(13, 9, 20, 2))
        isShown("Practice, 4 min")
        isShown("Flip cards")
    }
}

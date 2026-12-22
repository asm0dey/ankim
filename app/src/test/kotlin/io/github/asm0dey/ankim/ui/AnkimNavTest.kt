package io.github.asm0dey.ankim.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.AnkimApp
import io.github.asm0dey.ankim.MainActivity
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** The whole app, with its own database. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class AnkimNavTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val app get() = ApplicationProvider.getApplicationContext<AnkimApp>().container

    private fun await(text: String) =
        compose.waitUntil("“$text” is shown", 5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) {
        await(text)
        // Until the screens have changed places.
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        compose.onNodeWithText(text).performClick()
    }

    private fun addDeck() =
        runBlocking {
            val dao = app.db.dao()
            val deck = dao.insertDeck(Deck(name = "Spanish", enabled = true, language = "es"))
            val item =
                Item(
                    sourceKey = "a",
                    deckId = deck,
                    kind = ItemKind.GAP,
                    position = 0,
                    front = "Veo […] casa.",
                    back = "la",
                    gap = Gap("Veo […] casa.", "la", null, null, null),
                )
            dao.insertTracks(listOf(Track(itemId = dao.insertItem(item), kind = TrackKind.GAP, queuedAt = 0)))
        }

    @Test
    fun `from the first deck to a longer Kurt`() {
        tap("Add your first deck")
        await("Adding decks comes next. Kurt can hardly wait.")
        addDeck()
        tap("Back to Kurt")
        tap("Practice, 4 min")
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("l")
        compose.activityRule.scenario.recreate()
        compose.onNode(hasSetTextAction()).performTextInput("a")
        tap("Check")
        await("Right!")
        tap("Continue")
        await("Kurt grew!")
        tap("Done for today")
        await("I'm 1 day long. See you tomorrow!")
    }

    @Test
    fun `Back leaves a session, and home is behind it`() {
        addDeck()
        compose.activityRule.scenario.recreate()
        tap("Practice, 4 min")
        await("Fill the gap")
        compose.mainClock.advanceTimeBy(1_000)
        pressBack()
        await("Practice, 4 min")
        compose.onNodeWithText("Flip cards").assertIsDisplayed()
    }
}

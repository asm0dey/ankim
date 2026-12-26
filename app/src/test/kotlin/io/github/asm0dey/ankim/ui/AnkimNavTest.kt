package io.github.asm0dey.ankim.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.AnkimApp
import io.github.asm0dey.ankim.Finished
import io.github.asm0dey.ankim.MainActivity
import io.github.asm0dey.ankim.backup.SETTINGS
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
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
        compose.onNodeWithText(text).reach().performClick()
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
            dao.insertTracks(listOf(Track(itemId = dao.insertItems(listOf(item)).single(), kind = TrackKind.GAP, queuedAt = 0)))
        }

    @Test
    fun `from the first deck to a longer Kurt`() {
        tap("I don't know yet")
        tap("No, thanks")
        tap("Later")
        tap("Add your first deck")
        await("Choose a file")
        addDeck()
        tap("Back")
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
    fun `the end of a session is gone the next day, because Kurt isn't safe any more`() {
        addDeck()
        val phone = compose.activityRule.scenario
        phone.recreate()
        tap("Practice, 4 min")
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasSetTextAction()).performTextInput("la")
        tap("Check")
        tap("Continue")
        await("Kurt is safe for today.")
        phone.moveToState(Lifecycle.State.CREATED)
        phone.moveToState(Lifecycle.State.RESUMED)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Kurt is safe for today.").assertExists()

        phone.moveToState(Lifecycle.State.CREATED)
        val growth = app.finished!!.end.growth
        val yesterday = growth.after.copy(lastDay = growth.after.lastDay!!.minusDays(1))
        app.finished = Finished(app.finished!!.end.copy(growth = growth.copy(after = yesterday)), Mode.PRACTICE)
        phone.moveToState(Lifecycle.State.RESUMED)
        await("Flip cards")
    }

    @Test
    fun `the welcome comes once, and never to someone with a deck`() {
        await("When do you usually study?")
        addDeck()
        compose.activityRule.scenario.recreate()
        await("Practice, 4 min")
        compose.onNodeWithText("When do you usually study?").assertDoesNotExist()
        runBlocking { app.db.dao().run { deleteDeck(decks().single().id) } }
        runBlocking { app.settings.setWelcomeSeen() }
        compose.activityRule.scenario.recreate()
        await("Add your first deck")
    }

    @Test
    fun `the first deck can be added from the welcome, which is over then`() {
        tap("I don't know yet")
        tap("No, thanks")
        tap("Add a deck")
        await("Choose a file")
        tap("Back")
        await("Add your first deck")
    }

    @Test
    fun `a welcome that can't be saved says so instead of ending the app`() {
        await("When do you usually study?")
        val context = ApplicationProvider.getApplicationContext<AnkimApp>()
        File("${context.preferencesDataStoreFile(SETTINGS)}.tmp/in the way").mkdirs()
        tap("I don't know yet")
        tap("No, thanks")
        await("That didn't work")
        tap("Close")
        tap("Later")
        await("That didn't work")
        tap("Close")
        await("Later")
    }

    @Test
    fun `settings and notices are one step from home`() {
        addDeck()
        compose.activityRule.scenario.recreate()
        tap("Settings")
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Licenses").performScrollTo()
        tap("Licenses")
        await("Ankim includes the work of others.")
        compose.mainClock.advanceTimeBy(1_000)
        pressBack()
        await("Minutes a day")
        compose.mainClock.advanceTimeBy(1_000)
        pressBack()
        await("Practice, 4 min")
    }

    @Test
    fun `progress is one step from home`() {
        addDeck()
        compose.activityRule.scenario.recreate()
        tap("Progress")
        await("Gaps known: 0 of 1")
        tap("Back")
        await("Practice, 4 min")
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

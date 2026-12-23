package io.github.asm0dey.ankim

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.reminder.PRACTICE
import io.github.asm0dey.ankim.reminder.REMINDER
import io.github.asm0dey.ankim.reminder.REMINDERS
import io.github.asm0dey.ankim.ui.reach
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import java.time.Instant
import java.time.LocalTime

/** What a reminder opens, and what the app does about reminders while it is open. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class ReminderTapTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<AnkimApp>()
    private val app get() = context.container
    private val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun main(action: String) = Intent(action).setClass(context, MainActivity::class.java)

    private fun open(action: String = Intent.ACTION_MAIN) = ActivityScenario.launch<MainActivity>(main(action))

    private fun ActivityScenario<MainActivity>.tapReminder() =
        onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(it, main(PRACTICE)) }

    private fun shows(text: String) =
        compose.waitUntil("“$text” is shown", 10_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    /** Until the screens have changed places. */
    private fun settle() {
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    }

    private fun tap(text: String) {
        shows(text)
        settle()
        compose.onNodeWithText(text).reach().performClick()
    }

    private fun addDeck() =
        runBlocking {
            val dao = app.db.dao()
            val deck = dao.insertDeck(Deck(name = "Spanish", enabled = true, language = "es"))
            for (n in 1..2) {
                val text = "Veo […] casa $n."
                val item =
                    Item(
                        sourceKey = "$n",
                        deckId = deck,
                        kind = ItemKind.GAP,
                        position = n,
                        front = text,
                        back = "la",
                        gap = Gap(text, "la", null, null, null),
                    )
                dao.insertTracks(listOf(Track(itemId = dao.insertItems(listOf(item)).single(), kind = TrackKind.GAP, queuedAt = 0)))
            }
        }

    private fun answer() {
        compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        settle()
        compose.onNode(hasSetTextAction()).performTextInput("la")
        tap("Check")
        tap("Continue")
        settle()
    }

    private fun sessions() =
        runBlocking {
            app.db
                .dao()
                .lastSession()
                ?.id ?: 0
        }

    @Test
    fun `a reminder starts the app with Practice, and home is behind it`() {
        addDeck()
        open(PRACTICE).use {
            shows("Fill the gap")
            settle()
            it.recreate()
            shows("Fill the gap")
            settle()
            pressBack()
            shows("Practice, 4 min")
            settle()
            // Turning the phone is no second tap.
            it.recreate()
            shows("Practice, 4 min")
        }
    }

    @Test
    fun `a reminder leads from home to Practice`() {
        addDeck()
        open().use {
            shows("Practice, 4 min")
            settle()
            it.tapReminder()
            shows("Fill the gap")
            settle()
            pressBack()
            shows("Practice, 4 min")
        }
    }

    @Test
    fun `a session that is running goes on`() {
        addDeck()
        open().use {
            tap("Practice, 4 min")
            answer()
            compose.onNode(hasSetTextAction()).performTextInput("half an ans")
            it.tapReminder()
            settle()
            compose.onNodeWithText("half an ans").assertExists()
            sessions() shouldBe 1
            pressBack()
            shows("Continue practicing")
        }
    }

    @Test
    fun `with nothing to practise, a reminder leads home`() {
        runBlocking { app.settings.setWelcomeSeen() }
        open(PRACTICE).use {
            shows("Add your first deck")
            settle()
            shows("Add your first deck")
            compose.onNodeWithText("Nothing to study right now").assertDoesNotExist()
        }
    }

    @Test
    fun `the last answer takes the reminder away`() {
        addDeck()
        manager.createNotificationChannel(NotificationChannel(REMINDERS, "Any", NotificationManager.IMPORTANCE_DEFAULT))
        open().use {
            tap("Practice, 4 min")
            // It comes while the session goes on.
            manager.notify(REMINDER, Notification.Builder(context, REMINDERS).build())
            answer()
            shadowOf(manager).getNotification(REMINDER) shouldNotBe null
            answer()
            shows("Kurt grew!")
            compose.waitUntil(timeoutMillis = 5_000) { shadowOf(manager).getNotification(REMINDER) == null }
        }
    }

    private fun alarm() =
        shadowOf(context.getSystemService(AlarmManager::class.java))
            .scheduledAlarms
            .singleOrNull()
            ?.let {
                Instant
                    .ofEpochMilli(it.triggerAtMs)
                    .atZone(app.clock.zone)
                    .toLocalTime()
            }

    private fun alarmBecomes(time: LocalTime?) = compose.waitUntil("The alarm is at $time", 5_000) { alarm() == time }

    @Test
    fun `the app sets the alarm when it starts, and after each change in settings`() {
        open().use {
            alarmBecomes(LocalTime.of(20, 30))
            runBlocking { app.settings.setEveningTime(LocalTime.of(21, 0)) }
            alarmBecomes(LocalTime.of(21, 0))
            runBlocking { app.settings.setRemindersOn(false) }
            alarmBecomes(null)
            runBlocking { app.settings.setRemindersOn(true) }
            alarmBecomes(LocalTime.of(21, 0))
        }
    }

    @Test
    fun `reminders know whether the app is on the screen`() {
        open().use {
            app.reminders.isVisible shouldBe true
            it.recreate()
            app.reminders.isVisible shouldBe true
            it.moveToState(Lifecycle.State.CREATED)
            app.reminders.isVisible shouldBe false
        }
    }

    @Test
    fun `home says once that Android blocks Kurt, and only if he may remind`() {
        addDeck()
        shadowOf(manager).setNotificationsEnabled(false)
        open().use {
            tap("Open Android's settings")
            shadowOf(context).nextStartedActivity.action shouldBe ACTION_APP_NOTIFICATION_SETTINGS
            compose.onNodeWithText("Kurt can't reach you").assertExists()
            runBlocking { app.settings.setRemindersOn(false) }
            compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithText("Kurt can't reach you").fetchSemanticsNodes().isEmpty() }
            runBlocking { app.settings.setRemindersOn(true) }
            tap("Hide this")
            compose.waitUntil(timeoutMillis = 5_000) { compose.onAllNodesWithText("Kurt can't reach you").fetchSemanticsNodes().isEmpty() }
            runBlocking { app.settings.blockedHintClosed.first() } shouldBe true
        }
    }

    @Test
    fun `home also notices when only the reminders are switched off`() {
        addDeck()
        manager.createNotificationChannel(NotificationChannel(REMINDERS, "Any", NotificationManager.IMPORTANCE_NONE))
        open().use { shows("Kurt can't reach you") }
    }

    @Test
    fun `home is quiet when Kurt can reach the user`() {
        addDeck()
        open().use {
            shows("Practice, 4 min")
            settle()
            compose.onNodeWithText("Kurt can't reach you").assertDoesNotExist()
        }
    }
}

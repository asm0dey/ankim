package io.github.asm0dey.ankim.ui

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import android.provider.Settings.EXTRA_APP_PACKAGE
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.session.StudyFixture
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalTime

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class SettingsScreenTest {
    @get:Rule(order = 0)
    val study = StudyFixture()

    @get:Rule(order = 1)
    val temp = TemporaryFolder()

    @get:Rule(order = 2)
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
    private var showsNotices = false

    private fun show() {
        val model = SettingsViewModel(study.db, study.settings, temp.root)
        compose.setContent { AnkimTheme { Surface { SettingsScreen(model, onNotices = { showsNotices = true }, onLeave = {}) } } }
        await("Settings")
    }

    private fun await(text: String) =
        compose.waitUntil("“$text” is shown", 5_000) {
            compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
        }

    private fun tap(text: String) {
        await(text)
        compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    }

    private fun choose(text: String) =
        compose.onNode(hasText(text) and hasClickAction() and hasAnyAncestor(isDialog())).reach().performClick()

    /** Lets the main thread go on meanwhile, which only looking at the database wouldn't. */
    private fun until(condition: () -> Boolean) =
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.waitForIdle()
            condition()
        }

    private fun <T> Flow<T>.now() = runBlocking { first() }

    private fun <T> Flow<T>.becomes(value: T) = until { now() == value }

    @Test
    fun `minutes and times are chosen from lists`() {
        show()
        tap("Minutes a day")
        choose("20 minutes")
        study.settings.dailyMinutes.becomes(20)
        await("20 minutes")

        tap("Usual study time")
        compose.onNode(hasText("I don't know yet") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("7:00 PM"))
        choose("7:00 PM")
        study.settings.usualTime.becomes(LocalTime.of(19, 0))
        tap("Evening reminder")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("9:00 PM"))
        choose("9:00 PM")
        study.settings.eveningTime.becomes(LocalTime.of(21, 0))
        tap("Usual study time")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("I don't know yet"))
        choose("I don't know yet")
        study.settings.usualTime.becomes(null)
    }

    @Test
    fun `reminders can be turned off, and then Android's settings don't matter`() {
        notifications.setNotificationsEnabled(false)
        show()
        await("Android doesn't let Kurt send notifications.")
        tap("Open Android's settings")
        shadowOf(app).nextStartedActivity.run {
            action shouldBe ACTION_APP_NOTIFICATION_SETTINGS
            getStringExtra(EXTRA_APP_PACKAGE) shouldBe app.packageName
        }
        compose.onNode(isToggleable() and hasText("Reminders")).assertIsOn().performClick()
        study.settings.remindersOn.becomes(false)
        compose.waitForIdle()
        compose.onNode(isToggleable() and hasText("Reminders")).assertIsOff()
        compose.onNodeWithText("Android doesn't let Kurt send notifications.").assertDoesNotExist()
        compose.onNodeWithText("Evening reminder").assertDoesNotExist()
    }

    @Test
    fun `nothing is said about notifications that Android allows`() {
        notifications.setNotificationsEnabled(true)
        show()
        await("Evening reminder")
        compose.onNodeWithText("Android doesn't let Kurt send notifications.").assertDoesNotExist()
    }

    @Test
    fun `a deck can be paused`() {
        val deck = runBlocking { study.deck("Course::Part 1") }
        show()
        await("Course › Part 1")
        compose
            .onNode(isToggleable() and hasText("Course › Part 1"))
            .performScrollTo()
            .assertIsOn()
            .performClick()
        until {
            runBlocking {
                study.dao
                    .decks()
                    .single { it.id == deck }
                    .enabled
            }.not()
        }
        compose.waitForIdle()
        compose.onNode(isToggleable() and hasText("Course › Part 1")).assertIsOff()
    }

    @Test
    fun `a deck is only removed after a question that names it`() {
        val unused = "a".repeat(64)
        File(temp.root, unused).writeText("sound")
        runBlocking {
            study.words(study.deck("Rivers"), 3)
            study.words(study.deck("Trees"), 2)
        }
        show()
        await("Rivers")

        fun remove() = compose.onNode(hasContentDescription("Remove Rivers")).performScrollTo().performClick()
        remove()
        compose.onNodeWithText("Remove “Rivers”?").assertIsDisplayed()
        compose.onNodeWithText("Your progress with its cards will be lost. This can't be undone.").assertIsDisplayed()
        choose("Cancel")
        runBlocking { study.dao.decks().map { it.name } } shouldContainExactly listOf("Rivers", "Trees")
        File(temp.root, unused).exists() shouldBe true
        remove()
        choose("Remove")
        until { runBlocking { study.dao.decks().map { it.name } } == listOf("Trees") }
        until { !File(temp.root, unused).exists() }
        runBlocking { study.dao.itemKeys().size } shouldBe 2
        until { compose.onAllNodes(hasText("Rivers")).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `the notices can be opened`() {
        show()
        tap("Licenses")
        showsNotices shouldBe true
        app.assets
            .open("NOTICE")
            .bufferedReader()
            .use { it.readText() } shouldBe File("../NOTICE").readText()
    }
}

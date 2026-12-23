package io.github.asm0dey.ankim.ui

import android.Manifest
import android.app.Application
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalTime

/** Scrolls to it, unless it is one of the buttons that are always there. */
internal fun SemanticsNodeInteraction.reach(): SemanticsNodeInteraction {
    val canScroll = generateSequence(fetchSemanticsNode()) { it.parent }.any { SemanticsActions.ScrollBy in it.config }
    return if (canScroll) performScrollTo() else this
}

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class WelcomeScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val times = mutableListOf<LocalTime?>()
    private val reminders = mutableListOf<Boolean>()
    private val ends = mutableListOf<Boolean>()

    /** What the user is asked for, and what they answer. */
    private val asked = mutableListOf<Any?>()
    private var allows = true

    private val phone =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        asked += input
                        dispatchResult(requestCode, allows)
                    }
                }
        }

    private val restoration by lazy { StateRestorationTester(compose) }

    private fun show() =
        restoration.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides phone) {
                AnkimTheme { Surface { WelcomeScreen(times::add, reminders::add, ends::add) } }
            }
        }

    private fun tap(text: String) = compose.onNodeWithText(text, substring = true).reach().performClick()

    @Test
    fun `a time, then notifications, then a deck`() {
        show()
        compose.onNodeWithText("When do you usually study?").assertIsDisplayed()
        tap("In the evening")
        times shouldContainExactly listOf(LocalTime.of(19, 0))
        compose.onNodeWithText("Shall I remind you?").assertIsDisplayed()
        asked.shouldBeEmpty()
        tap("Yes, remind me")
        asked shouldContainExactly listOf(Manifest.permission.POST_NOTIFICATIONS)
        reminders shouldContainExactly listOf(true)
        tap("Add a deck")
        ends shouldContainExactly listOf(true)
    }

    @Test
    fun `any other time can be picked`() {
        show()
        tap("Another time")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("6:30", substring = true))
        compose.onNode(hasText("6:30", substring = true) and hasAnyAncestor(isDialog())).performClick()
        times shouldContainExactly listOf(LocalTime.of(6, 30))
        compose.onNodeWithText("Shall I remind you?").assertIsDisplayed()
    }

    @Test
    fun `everything can be declined`() {
        show()
        tap("I don't know yet")
        times shouldContainExactly listOf(null)
        tap("No, thanks")
        reminders shouldContainExactly listOf(false)
        asked.shouldBeEmpty()
        tap("Later")
        ends shouldContainExactly listOf(false)
    }

    @Test
    fun `refusing the permission leads on, too`() {
        allows = false
        show()
        tap("In the morning")
        tap("Yes, remind me")
        // The wish stays. Settings say that Android is in the way.
        reminders shouldContainExactly listOf(true)
        compose.onNodeWithText("Add a deck").assertIsDisplayed()
        asked.size shouldBe 1
    }

    @Test
    fun `Android isn't asked for what it allows already`() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        show()
        tap("In the morning")
        tap("Yes, remind me")
        asked.shouldBeEmpty()
        compose.onNodeWithText("Add a deck").assertIsDisplayed()
    }

    @Test
    fun `turning the phone doesn't start over`() {
        show()
        tap("In the morning")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Shall I remind you?").assertIsDisplayed()
    }
}

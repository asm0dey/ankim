package io.github.asm0dey.ankim.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.kurt.Growth
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.finishSession
import io.github.asm0dey.ankim.session.SessionEnd
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.collections.shouldContainExactly
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class SessionEndScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val today = LocalDate.of(2026, 3, 2)
    private val tapped = mutableListOf<String>()
    private var end by mutableStateOf(end(growth(12)))

    private fun growth(
        length: Int,
        cubes: Int = 1,
        daysAgo: Long = 1,
    ) = Kurt(length, 5, 9, cubes, today.minusDays(daysAgo)).finishSession(today)

    private fun end(
        growth: Growth,
        answered: Int = 20,
        missed: Int = 0,
        left: Int = 3,
    ) = SessionEnd(growth, answered, missed, left)

    private fun show(first: SessionEnd) {
        end = first
        compose.setContent { AnkimTheme { Surface { SessionEndScreen(end, { tapped += "done" }, { tapped += "more" }) } } }
    }

    private fun isShown(text: String) = compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()

    @Test
    fun `it says what happened to Kurt`() {
        show(end(growth(12)))
        for (
        (growth, title) in listOf(
            growth(12) to "Kurt grew!",
            growth(13) to "Kurt grew, and earned a stripe!",
            growth(12, daysAgo = 2) to "Kurt thawed, and grew!",
            growth(13, daysAgo = 2) to "Kurt thawed, and earned a stripe!",
            growth(12, daysAgo = 0) to "Bonus session done",
        )
        ) {
            end = end(growth)
            isShown(title)
            isShown("Kurt is safe for today.")
        }
    }

    @Test
    fun `it shows a won ice cube`() {
        show(end(growth(13)))
        isShown("You won an ice cube! It covers one missed day.")
        end = end(growth(13, cubes = 3))
        compose.onNodeWithText("You won an ice cube! It covers one missed day.").assertDoesNotExist()
    }

    @Test
    fun `it tells what is left of today's plan`() {
        show(end(growth(12), left = 3))
        isShown("3 more sessions fit in today's plan, if you like.")
        end = end(growth(12), left = 1)
        isShown("1 more session fits in today's plan, if you like.")
        end = end(growth(12), left = 0)
        isShown("That was all of today's plan.")
    }

    @Test
    fun `it counts the answers without blame`() {
        show(end(growth(12), answered = 20, missed = 0))
        isShown("20 answered, none missed")
        end = end(growth(12), answered = 20, missed = 3)
        isShown("20 answered, 3 needed a second try")
        end = end(growth(12), answered = 0)
        compose.onNodeWithText("answered", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the user can stop or go on`() {
        show(end(growth(12)))
        compose.onNodeWithText("Done for today").performClick()
        compose.onNodeWithText("One more session").performClick()
        tapped shouldContainExactly listOf("done", "more")
    }
}

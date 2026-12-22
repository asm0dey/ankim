package io.github.asm0dey.ankim.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.kotest.matchers.shouldBe
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClayButtonTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `it is large enough to touch and does what it says`() {
        var clicks = 0
        compose.setContent { AnkimTheme { ClayButton("Ok", { clicks++ }) } }
        val button = compose.onNodeWithText("Ok").assertHasClickAction().assertHeightIsAtLeast(48.dp)
        button.performTouchInput { click() }
        compose.runOnIdle { clicks shouldBe 1 }
    }

    @Test
    fun `its text can have the colour of a choice`() {
        compose.setContent { AnkimTheme { ClayButton("Ok", {}, textColor = Color.Red) } }
        val layouts = mutableListOf<TextLayoutResult>()
        val text = compose.onNodeWithText("Ok", useUnmergedTree = true).fetchSemanticsNode()
        text.config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        layouts
            .single()
            .layoutInput.style.color shouldBe Color.Red
    }

    @Test
    fun `pressing it moves nothing around it`() {
        compose.setContent { AnkimTheme { ClayButton("Ok", {}, primary = true) } }
        val button = compose.onNodeWithText("Ok")
        val before = button.getUnclippedBoundsInRoot()
        button.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(500)
        button.getUnclippedBoundsInRoot() shouldBe before
    }
}

package io.github.asm0dey.ankim.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.kurt.Growth
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.KurtToday
import io.github.asm0dey.ankim.kurt.Mood
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KurtDrawingTest {
    /** What Android puts here from the system's animation scale. */
    private val motion =
        object : MotionDurationScale {
            override var scaleFactor = 1f
        }

    @get:Rule
    val compose = createComposeRule(motion)

    private var today by mutableStateOf(kurt(13))
    private var growth by mutableStateOf<Growth?>(null)

    private fun kurt(
        length: Int,
        mood: Mood = Mood.HAPPY,
    ) = KurtToday(Kurt(length = length), mood, studiedToday = false)

    private fun show(
        kurt: KurtToday,
        grows: Growth? = null,
    ) {
        today = kurt
        growth = grows
        compose.setContent { AnkimTheme { KurtScene(today, Modifier.width(312.dp), growth) } }
    }

    /** Stops the clock at the first frame of the animation, if there is one. */
    private fun finishSession(result: Growth) {
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { growth = result }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
    }

    private fun picture(): Bitmap =
        compose
            .onRoot()
            .captureToImage()
            .asAndroidBitmap()

    @Test
    fun `a stripe is knitted a seventh a day`() {
        val shape = kurtShape(13)
        shape.stripes shouldBe 1
        shape.unfinishedStripe shouldBe 6
        kurtShape(14).stripes shouldBe 2
        kurtShape(14).unfinishedStripe shouldBe 0
    }

    @Test
    fun `the body stops stretching at 60 days`() {
        kurtShape(0).bodyFraction shouldBe 0f
        kurtShape(1).bodyFraction shouldBe 0f
        kurtShape(60).bodyFraction shouldBe 1f
        kurtShape(2000).bodyFraction shouldBe 1f
    }

    @Test
    fun `52 stripes become a year badge and a sweater of another colour`() {
        val old = kurtShape(2000)
        old.stripes shouldBe 285
        old.yearBadges shouldBe 5
        old.sweaterStripes shouldBe 25
        kurtShape(363).yearBadges shouldBe 0
        kurtShape(364).yearBadges shouldBe 1
        kurtShape(364).sweaterStripes shouldBe 0
        kurtShape(364).sweaterColour shouldNotBe kurtShape(363).sweaterColour
    }

    @Test
    fun `every day changes something`() {
        for (length in 1..2000) kurtShape(length) shouldNotBe kurtShape(length - 1)
    }

    @Test
    fun `every day can be seen, also when he no longer stretches`() {
        show(kurt(0, Mood.NEW))
        for (length in listOf(0, 1, 13, 60, 363, 1995, 2000)) {
            today = kurt(length)
            val before = kurtOnly()
            today = kurt(length + 1)
            kurtOnly().sameAs(before) shouldBe false
        }
    }

    /** Without the number below him, which changes every day anyway. */
    private fun kurtOnly(): Bitmap =
        compose
            .onNodeWithContentDescription("Kurt", substring = true)
            .captureToImage()
            .asAndroidBitmap()

    @Test
    fun `a screen reader hears how long he is and how he is doing`() {
        show(kurt(13))
        for (
        (kurt, description) in listOf(
            kurt(13) to "Kurt, 13 days long, 1 stripe",
            kurt(14) to "Kurt, 14 days long, 2 stripes",
            kurt(6) to "Kurt, 6 days long",
            kurt(1) to "Kurt, 1 day long",
            kurt(13, Mood.FROZEN) to "Kurt, frozen in a block of ice, 13 days long",
            kurt(6, Mood.SAD) to "Kurt, looking sad, 6 days long",
            kurt(0, Mood.NEW) to "Kurt, a very short dachshund who grows when you study",
        )
        ) {
            today = kurt
            compose.onNodeWithContentDescription(description).assertIsDisplayed()
        }
    }

    @Test
    fun `his length is written below him`() {
        show(kurt(13))
        compose.onNodeWithText("13").assertIsDisplayed()
        compose.onNodeWithText("days long").assertIsDisplayed()
        today = kurt(1)
        compose.onNodeWithText("day long").assertIsDisplayed()
    }

    @Test
    fun `a screen reader stops at the drawing and not again at the number below`() {
        show(kurt(13))
        isReadAloud(compose.onNodeWithContentDescription("Kurt, 13 days long, 1 stripe")) shouldBe true
        isReadAloud(compose.onNodeWithText("13")) shouldBe false
        isReadAloud(compose.onNodeWithText("days long")) shouldBe false
    }

    /** What Android tells TalkBack about this node. */
    private fun isReadAloud(node: SemanticsNodeInteraction): Boolean {
        val semantics = node.fetchSemanticsNode()
        val view = (semantics.root as ViewRootForTest).view
        return compose.runOnIdle {
            view.accessibilityNodeProvider.createAccessibilityNodeInfo(semantics.id)!!.isImportantForAccessibility
        }
    }

    @Test
    fun `he stretches for 1,1 seconds and then stays as he is`() {
        show(kurt(14))
        val grown = picture()
        finishSession(Growth(Kurt(13), Kurt(14), grew = true, newStripe = true, cubeWon = false))
        compose.mainClock.advanceTimeBy(200)
        picture().sameAs(grown) shouldBe false
        compose.mainClock.advanceTimeBy(700)
        picture().sameAs(grown) shouldBe false
        compose.mainClock.advanceTimeBy(300)
        picture().sameAs(grown) shouldBe true
    }

    @Test
    fun `he doesn't stretch when animations are off`() {
        motion.scaleFactor = 0f
        show(kurt(14))
        val grown = picture()
        finishSession(Growth(Kurt(13), Kurt(14), grew = true, newStripe = true, cubeWon = false))
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        picture().sameAs(grown) shouldBe true
    }

    @Test
    fun `he doesn't stretch after a bonus session`() {
        show(kurt(14))
        val still = picture()
        finishSession(Growth(Kurt(14), Kurt(14), grew = false, newStripe = false, cubeWon = false))
        compose.mainClock.advanceTimeBy(200)
        picture().sameAs(still) shouldBe true
    }

    @Test
    fun `tapping him shows his full length`() {
        show(kurt(2000))
        compose.onNodeWithContentDescription("Kurt, 2000 days long, 285 stripes").assertHasClickAction().performClick()
        compose.onNodeWithContentDescription("Kurt at his full length, with 285 marks, one for each week").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Close").assertDoesNotExist()
    }

    @Test
    fun `his full length starts at his head, whichever way the language is written`() {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                AnkimTheme { KurtScene(kurt(2000), Modifier.width(312.dp)) }
            }
        }
        compose.onNodeWithContentDescription("Kurt, 2000 days long, 285 stripes").performClick()
        val strip = compose.onNodeWithContentDescription("Kurt at his full length", substring = true).fetchSemanticsNode()
        // The right end of the drawing, where his head is, is the end that can be seen.
        strip.positionInWindow.x shouldBeLessThan 0f
    }

    @Test
    fun `the scene is lighter along the top and darker along the bottom`() {
        show(kurt(13))
        val picture = picture()
        val x = picture.width / 4

        fun light(y: Int) = Color(picture.getPixel(x, y)).luminance()
        val scene = picture.height - 6 - 4
        light(6) shouldBeGreaterThan light(24)
        light(scene - 2) shouldBeLessThan light(scene - 18)
    }

    @Test
    fun `there is nothing to scroll along before the first day`() {
        show(kurt(0, Mood.NEW))
        compose.onNodeWithContentDescription("Kurt", substring = true).assertHasNoClickAction()
    }
}

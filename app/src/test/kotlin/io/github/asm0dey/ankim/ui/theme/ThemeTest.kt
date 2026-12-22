package io.github.asm0dey.ankim.ui.theme

import android.content.pm.ActivityInfo
import android.graphics.drawable.AdaptiveIconDrawable
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.MainActivity
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
class ThemeTest {
    /** What Android fills the window with until the first frame is drawn. */
    private fun startColour(): Int {
        val activity: ComponentActivity = Robolectric.buildActivity(MainActivity::class.java).get()
        activity.setTheme(
            activity.packageManager.getActivityInfo(activity.componentName, 0).let(ActivityInfo::getThemeResource),
        )
        val value = android.util.TypedValue()
        activity.theme.resolveAttribute(android.R.attr.windowBackground, value, true)
        return value.data
    }

    @Test
    fun `the app starts on the light ground`() {
        startColour() shouldBe LightScheme.background.toArgb()
    }

    @Test
    @Config(qualifiers = "night")
    fun `the app starts on the dark ground, without a white flash`() {
        startColour() shouldBe DarkScheme.background.toArgb()
    }

    @Test
    fun `the launcher icon has a layer for themed icons`() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        val icon = app.getDrawable(app.applicationInfo.icon).shouldBeInstanceOf<AdaptiveIconDrawable>()
        icon.monochrome.shouldNotBeNull()
    }
}

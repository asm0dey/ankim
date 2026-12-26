package io.github.asm0dey.ankim.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import io.github.asm0dey.ankim.R

/** What the look needs beyond Material's colours. */
data class AnkimColors(
    /** The lower edge of white clay, and of the main button. */
    val edge: Color,
    val primaryEdge: Color,
    /** Text about a right answer. A wrong one uses Material's error colour. */
    val good: Color,
    /** Kurt's scene, its text, and the shadow under him. */
    val sky: Color,
    val frost: Color,
    val onSky: Color,
    val skyShadow: Color,
    /** The light along the top of the scene, and the shade along the bottom. */
    val skyShine: Color,
    val skyShade: Color,
    /** The values of a choice field, in the order of its options. Later options get [neutralChoice]. */
    val choices: List<Color>,
    val neutralChoice: Color,
    /** How well words are known, the strongest first. */
    val strength: List<Color>,
)

// The background is also R.color.ground, which Android shows before the first frame.
internal val LightScheme =
    lightColorScheme(
        primary = Color(0xFF4F46E5),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFE0E7FF),
        onPrimaryContainer = Color(0xFF312E81),
        inversePrimary = Color(0xFFA5B4FC),
        secondary = Color(0xFF4F46E5),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE0E7FF),
        onSecondaryContainer = Color(0xFF312E81),
        tertiary = Color(0xFF4F46E5),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFE0E7FF),
        onTertiaryContainer = Color(0xFF312E81),
        background = Color(0xFFEEF2FF),
        onBackground = Color(0xFF312E81),
        surface = Color.White,
        onSurface = Color(0xFF312E81),
        surfaceVariant = Color(0xFFE0E7FF),
        onSurfaceVariant = Color(0xFF475569),
        surfaceTint = Color(0xFF4F46E5),
        inverseSurface = Color(0xFF312E81),
        inverseOnSurface = Color(0xFFEEF2FF),
        error = Color(0xFFB91C1C),
        onError = Color.White,
        errorContainer = Color(0xFFFEE2E2),
        onErrorContainer = Color(0xFF7F1D1D),
        outline = Color(0xFF6366F1),
        outlineVariant = Color(0xFFC7D2FE),
        surfaceBright = Color.White,
        surfaceDim = Color(0xFFE0E7FF),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color.White,
        surfaceContainer = Color.White,
        surfaceContainerHigh = Color(0xFFEEF2FF),
        surfaceContainerHighest = Color(0xFFE0E7FF),
    )

internal val DarkScheme =
    darkColorScheme(
        primary = Color(0xFFA5B4FC),
        onPrimary = Color(0xFF1E1B4B),
        primaryContainer = Color(0xFF3730A3),
        onPrimaryContainer = Color(0xFFE0E7FF),
        inversePrimary = Color(0xFF4F46E5),
        secondary = Color(0xFFA5B4FC),
        onSecondary = Color(0xFF1E1B4B),
        secondaryContainer = Color(0xFF3730A3),
        onSecondaryContainer = Color(0xFFE0E7FF),
        tertiary = Color(0xFFA5B4FC),
        onTertiary = Color(0xFF1E1B4B),
        tertiaryContainer = Color(0xFF3730A3),
        onTertiaryContainer = Color(0xFFE0E7FF),
        background = Color(0xFF100E26),
        onBackground = Color(0xFFE0E7FF),
        surface = Color(0xFF2F2B62),
        onSurface = Color(0xFFE0E7FF),
        surfaceVariant = Color(0xFF3B3778),
        onSurfaceVariant = Color(0xFFCBD5E1),
        surfaceTint = Color(0xFFA5B4FC),
        inverseSurface = Color(0xFFE0E7FF),
        inverseOnSurface = Color(0xFF312E81),
        error = Color(0xFFFCA5A5),
        onError = Color(0xFF450A0A),
        errorContainer = Color(0xFF7F1D1D),
        onErrorContainer = Color(0xFFFEE2E2),
        outline = Color(0xFF818CF8),
        outlineVariant = Color(0xFF4A4590),
        surfaceBright = Color(0xFF3B3778),
        surfaceDim = Color(0xFF100E26),
        surfaceContainerLowest = Color(0xFF100E26),
        surfaceContainerLow = Color(0xFF2F2B62),
        surfaceContainer = Color(0xFF2F2B62),
        surfaceContainerHigh = Color(0xFF36326E),
        surfaceContainerHighest = Color(0xFF3B3778),
    )

internal val LightColors =
    AnkimColors(
        edge = Color(0xFFC7D2FE),
        primaryEdge = Color(0xFF3730A3),
        good = Color(0xFF166534),
        sky = Color(0xFFA9D8FF),
        frost = Color(0xFFDDF3FF),
        onSky = Color(0xFF312E81),
        skyShadow = Color(0xFF7FBDEB),
        skyShine = Color.White.copy(alpha = 0.55f),
        skyShade = Color(0xFF312E81).copy(alpha = 0.18f),
        choices = listOf(Color(0xFF1D4ED8), Color(0xFFB91C1C), Color(0xFF166534)),
        neutralChoice = Color(0xFF475569),
        strength = listOf(Color(0xFF312E81), Color(0xFF4F46E5), Color(0xFF6F74F2), Color(0xFF9AA8F8)),
    )

internal val DarkColors =
    AnkimColors(
        edge = Color(0xFF1E1B45),
        primaryEdge = Color(0xFF6366F1),
        good = Color(0xFF86EFAC),
        sky = Color(0xFF35609A),
        frost = Color(0xFF2B5C80),
        onSky = Color.White,
        skyShadow = Color(0xFF274A7A),
        skyShine = Color.White.copy(alpha = 0.22f),
        skyShade = Color(0xFF100E26).copy(alpha = 0.4f),
        choices = listOf(Color(0xFF93C5FD), Color(0xFFFCA5A5), Color(0xFF86EFAC)),
        neutralChoice = Color(0xFFCBD5E1),
        strength = listOf(Color(0xFFE0E7FF), Color(0xFFA5B4FC), Color(0xFF818CF8), Color(0xFF6366F1)),
    )

private val Fredoka =
    FontFamily(font(FontWeight.SemiBold, R.font.fredoka, R.font.nunito), font(FontWeight.Bold, R.font.fredoka, R.font.nunito))

private val Nunito = FontFamily(font(FontWeight.SemiBold, R.font.nunito), font(FontWeight.Bold, R.font.nunito))

private fun fredoka(
    size: TextUnit,
    weight: FontWeight = FontWeight.SemiBold,
) = TextStyle(fontFamily = Fredoka, fontWeight = weight, fontSize = size, lineHeight = 1.25.em, textDirection = TextDirection.Content)

private fun nunito(
    size: TextUnit,
    weight: FontWeight = FontWeight.SemiBold,
) = TextStyle(fontFamily = Nunito, fontWeight = weight, fontSize = size, lineHeight = 1.4.em, textDirection = TextDirection.Content)

/** Headings and buttons are Fredoka, everything else Nunito. A text runs as its language does, whatever the phone's is. */
private val AnkimTypography =
    Typography(
        displayLarge = fredoka(56.sp, FontWeight.Bold),
        displayMedium = fredoka(45.sp, FontWeight.Bold),
        displaySmall = fredoka(34.sp, FontWeight.Bold),
        headlineLarge = fredoka(32.sp),
        headlineMedium = fredoka(28.sp),
        headlineSmall = fredoka(24.sp),
        titleLarge = fredoka(20.sp),
        titleMedium = fredoka(16.sp),
        titleSmall = fredoka(14.sp),
        bodyLarge = nunito(16.sp),
        bodyMedium = nunito(15.sp),
        bodySmall = nunito(13.sp),
        labelLarge = fredoka(18.sp),
        labelMedium = nunito(14.sp, FontWeight.Bold),
        labelSmall = nunito(12.sp, FontWeight.Bold),
    )

private val LocalAnkimColors = staticCompositionLocalOf { LightColors }

/** The colours that [MaterialTheme] doesn't have. */
object AnkimTheme {
    val colors: AnkimColors
        @Composable @ReadOnlyComposable
        get() = LocalAnkimColors.current
}

@Composable
fun AnkimTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalAnkimColors provides if (dark) DarkColors else LightColors) {
        MaterialTheme(
            colorScheme = if (dark) DarkScheme else LightScheme,
            typography = AnkimTypography,
            content = content,
        )
    }
}

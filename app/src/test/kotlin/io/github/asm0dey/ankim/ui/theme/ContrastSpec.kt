package io.github.asm0dey.ankim.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual

private data class TextPair(
    val name: String,
    val text: Color,
    val ground: Color,
) {
    override fun toString() = name
}

private fun contrast(
    a: Color,
    b: Color,
): Float {
    val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
    return (light + 0.05f) / (dark + 0.05f)
}

private fun pairs(
    theme: String,
    scheme: ColorScheme,
    colors: AnkimColors,
): List<TextPair> {
    val grounds =
        mapOf(
            "background" to scheme.background,
            "surface" to scheme.surface,
            "surfaceVariant" to scheme.surfaceVariant,
            "surfaceContainerLowest" to scheme.surfaceContainerLowest,
            "surfaceContainerLow" to scheme.surfaceContainerLow,
            "surfaceContainer" to scheme.surfaceContainer,
            "surfaceContainerHigh" to scheme.surfaceContainerHigh,
            "surfaceContainerHighest" to scheme.surfaceContainerHighest,
        )
    val texts =
        mapOf(
            "onBackground" to scheme.onBackground,
            "onSurface" to scheme.onSurface,
            "onSurfaceVariant" to scheme.onSurfaceVariant,
            "primary" to scheme.primary,
            "error" to scheme.error,
            "good" to colors.good,
            "neutral choice" to colors.neutralChoice,
        ) + colors.choices.mapIndexed { i, colour -> "choice $i" to colour }
    return grounds.flatMap { (ground, g) -> texts.map { (text, t) -> TextPair("$theme: $text on $ground", t, g) } } +
        listOf(
            TextPair("$theme: onPrimary", scheme.onPrimary, scheme.primary),
            TextPair("$theme: onPrimaryContainer", scheme.onPrimaryContainer, scheme.primaryContainer),
            TextPair("$theme: onSecondary", scheme.onSecondary, scheme.secondary),
            TextPair("$theme: onSecondaryContainer", scheme.onSecondaryContainer, scheme.secondaryContainer),
            TextPair("$theme: onTertiary", scheme.onTertiary, scheme.tertiary),
            TextPair("$theme: onTertiaryContainer", scheme.onTertiaryContainer, scheme.tertiaryContainer),
            TextPair("$theme: onError", scheme.onError, scheme.error),
            TextPair("$theme: onErrorContainer", scheme.onErrorContainer, scheme.errorContainer),
            TextPair("$theme: inverseOnSurface", scheme.inverseOnSurface, scheme.inverseSurface),
            TextPair("$theme: inversePrimary", scheme.inversePrimary, scheme.inverseSurface),
            TextPair("$theme: onSky on sky", colors.onSky, colors.sky),
            TextPair("$theme: onSky on frost", colors.onSky, colors.frost),
            TextPair("$theme: onSky on skyShadow", colors.onSky, colors.skyShadow),
        )
}

class ContrastSpec :
    FunSpec({
        withData(pairs("light", LightScheme, LightColors) + pairs("dark", DarkScheme, DarkColors)) {
            contrast(it.text, it.ground) shouldBeGreaterThanOrEqual 4.5f
        }

        test("the first values of a choice field keep the agreed colours") {
            LightColors.choices shouldContainExactly listOf(Color(0xFF1D4ED8), Color(0xFFB91C1C), Color(0xFF166534))
        }
    })

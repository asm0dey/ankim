package io.github.asm0dey.ankim.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import android.graphics.fonts.Font as PlatformFont
import android.graphics.fonts.FontFamily as PlatformFamily
import android.graphics.fonts.FontStyle as PlatformStyle

/**
 * The variable font [file] at [weight]. Letters it lacks come from [fallbacks], then from the system's fonts.
 *
 * shortcut: before Android 10 there are no [fallbacks] and the system's letters look thin, drop this with minSdk 29
 */
internal fun font(
    weight: FontWeight,
    file: Int,
    vararg fallbacks: Int,
): Font =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        HouseFont(weight, listOf(file, *fallbacks.toTypedArray()))
    } else {
        Font(file, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))
    }

/** Compose's own resource font tells Android the file's default weight, so the system adds missing letters in Light. */
@RequiresApi(Build.VERSION_CODES.Q)
private class HouseFont(
    override val weight: FontWeight,
    val files: List<Int>,
) : AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
    override val style = FontStyle.Normal

    private object Loader : TypefaceLoader {
        override fun loadBlocking(
            context: Context,
            font: AndroidFont,
        ): Typeface {
            val weight = font.weight.weight
            val families =
                (font as HouseFont).files.mapIndexed { i, id ->
                    // Fredoka is so round that Nunito needs two steps more to look as heavy beside it.
                    val drawn = if (i == 0) weight else weight + 200
                    val file =
                        PlatformFont
                            .Builder(context.resources, id)
                            .setWeight(weight)
                            .setFontVariationSettings("'wght' $drawn")
                            .build()
                    PlatformFamily.Builder(file).build()
                }
            return Typeface
                .CustomFallbackBuilder(families.first())
                .apply { families.drop(1).forEach(::addCustomFallback) }
                .setSystemFallback("sans-serif")
                .setStyle(PlatformStyle(weight, FONT_SLANT_UPRIGHT))
                .build()
        }

        override suspend fun awaitLoad(
            context: Context,
            font: AndroidFont,
        ) = loadBlocking(context, font)
    }
}

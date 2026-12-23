package io.github.asm0dey.ankim.importer

import android.content.Context
import android.os.Build
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage

private const val MAX_LENGTH = 2_000

/** The language of [text] as the phone sees it. Null when it doesn't know, and before Android 10. Not for the main thread. */
fun detectLanguage(
    context: Context,
    text: String,
): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || text.none(Char::isLetter)) return null
    val classifier = context.getSystemService(TextClassificationManager::class.java).textClassifier
    val result = classifier.detectLanguage(TextLanguage.Request.Builder(text.take(MAX_LENGTH)).build())
    if (result.localeHypothesisCount == 0) return null
    val best = result.getLocale(0)
    return best.language.takeIf { result.getConfidenceScore(best) >= 0.5f && it.isNotEmpty() && it != "und" }
}

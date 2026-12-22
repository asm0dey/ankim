package io.github.asm0dey.ankim.dictionary

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.data.Gender
import io.kotest.matchers.shouldBe
import org.junit.Test
import org.junit.runner.RunWith

/** The Android build unpacks and renames gzipped assets, so this opens the dictionary the way the app must. */
@RunWith(AndroidJUnit4::class)
class NounAssetTest {
    @Test
    fun `the packaged asset is readable text`() {
        val assets = ApplicationProvider.getApplicationContext<Context>().assets
        val card = GermanWord(Gender.M, "Hund")
        NounDictionary { assets.open("nouns.tsv") }.find(setOf(card)) shouldBe
            mapOf(card to Noun("Hund", Gender.M, listOf("Hunde")))
    }
}

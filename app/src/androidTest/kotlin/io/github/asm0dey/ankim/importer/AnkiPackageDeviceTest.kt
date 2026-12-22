package io.github.asm0dey.ankim.importer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.asm0dey.ankim.fsrs.PastReview
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Reads the unit tests' deck files with the phone's own SQLite and the zstd library built for it. */
@RunWith(AndroidJUnit4::class)
class AnkiPackageDeviceTest {
    private val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "AnkiPackageDeviceTest")
    private val workDir = File(directory, "work")

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun opensACurrentDeck() = opens("current.apkg")

    @Test
    fun opensALegacyDeck() = opens("legacy.apkg")

    @Test
    fun opensAWholeCollection() = opens("collection.colpkg")

    private fun opens(name: String) {
        directory.mkdirs()
        val file = File(directory, name)
        javaClass.getResourceAsStream("/decks/$name").shouldNotBeNull().use { file.writeBytes(it.readBytes()) }

        AnkiPackage.open(file, workDir).use { pkg ->
            pkg.decks.map { it.name to it.noteCount } shouldContainAll listOf("German::Nouns" to 3, "Maths" to 1)
            pkg.noteTypes.filter { it.isCloze }.map { it.name } shouldContain "Cloze"

            val nouns = pkg.decks.single { it.name == "German::Nouns" }.id
            val hund = pkg.notes(setOf(nouns)).first()
            hund.fields shouldBe listOf("<b>der Hund</b>&nbsp;[sound:hund.mp3]", "dog")
            hund.cards shouldBe
                listOf(
                    AnkiCard(0, nouns, listOf(PastReview(3, 0f), PastReview(1, 2f), PastReview(4, 0.5f)), 1_750_216_000_000),
                    AnkiCard(1, nouns, listOf(PastReview(2, 0f)), 1_750_086_400_000),
                )
            pkg.openMedia("hund.mp3").shouldNotBeNull().use { it.readBytes() } shouldBe "woof ".repeat(100).toByteArray()
        }
        workDir.list()!!.toList().shouldBeEmpty()
    }
}

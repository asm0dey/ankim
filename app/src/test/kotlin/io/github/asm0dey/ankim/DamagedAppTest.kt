package io.github.asm0dey.ankim

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.backup.DATABASE
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.ankimDatabase
import io.github.asm0dey.ankim.ui.reach
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile

private const val NEWS = "Your progress file was damaged"

/** The whole app, started with a database that can't be read. */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class DamagedAppTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val app = ApplicationProvider.getApplicationContext<AnkimApp>()
    private val file = app.getDatabasePath(DATABASE)

    /** As an earlier start of the app left it. */
    private fun addDeck() =
        runBlocking {
            val db = ankimDatabase(app, DATABASE).build()
            db.dao().insertDeck(Deck(name = "Spanish", enabled = true, language = "es"))
            db.close()
        }

    private fun damage(): ByteArray {
        addDeck()
        RandomAccessFile(file, "rw").use { it.write(ByteArray(4096) { 0x55 }) }
        return file.readBytes()
    }

    private fun await(text: String) =
        compose.waitUntil("“$text” is shown", 30_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) {
        await(text)
        compose.onNodeWithText(text).reach().performClick()
    }

    private fun kept() = File(app.noBackupFilesDir, "damaged").walk().filter { it.name == DATABASE }.toList()

    @Test
    fun `after a damaged database the app starts, says so, and leads to the restore`() {
        val bytes = damage()

        ActivityScenario.launch(MainActivity::class.java).use {
            await(NEWS)
            kept().single().readBytes() shouldBe bytes
            tap("Restore a backup")
            await("Minutes a day")
            compose.onNode(hasText(NEWS)).assertDoesNotExist()
            app.container.damaged.isNew.value shouldBe false
        }
    }

    @Test
    fun `the news of the damage comes once`() {
        damage()

        ActivityScenario.launch(MainActivity::class.java).use {
            tap("Close")
            compose.waitUntil(30_000) { compose.onAllNodesWithText(NEWS).fetchSemanticsNodes().isEmpty() }
            it.recreate()
            await("When do you usually study?")
            compose.onNode(hasText(NEWS)).assertDoesNotExist()
        }
    }

    @Test
    fun `an app without damage says nothing of it`() {
        ActivityScenario.launch(MainActivity::class.java).use {
            await("When do you usually study?")
            compose.onNode(hasText(NEWS)).assertDoesNotExist()
        }
        kept().shouldBeEmpty()
    }
}

package io.github.asm0dey.ankim.ui

import android.app.Application
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS
import android.provider.Settings.EXTRA_APP_PACKAGE
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.backup.Backup
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Session
import io.github.asm0dey.ankim.data.ankimDatabase
import io.github.asm0dey.ankim.importer.importing
import io.github.asm0dey.ankim.kurt.studyDay
import io.github.asm0dey.ankim.session.StudyFixture
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.time.LocalTime

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class SettingsScreenTest {
    @get:Rule(order = 0)
    val study = StudyFixture()

    @get:Rule(order = 1)
    val temp = TemporaryFolder()

    @get:Rule(order = 2)
    val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
    private var showsNotices = false

    private var backup: Backup? = null
    private var restarts = 0

    private fun show() {
        val model =
            SettingsViewModel(
                study.db,
                study.settings,
                temp.root,
                backup ?: Backup(app, study.db, temp.root),
                app.contentResolver,
                study.clock,
            )
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                AnkimTheme { Surface { SettingsScreen(model, { showsNotices = true }, { restarts++ }, onLeave = {}) } }
            }
        }
        // Everything that is read. Until then rows move, and a tap can miss.
        await(hasText("Minutes a day") and hasText(" minutes", substring = true))
        await(hasText("Evening reminder") and hasText(":", substring = true))
        until { model.decks != null }
    }

    private fun await(text: String) = await(hasText(text, substring = true))

    private fun await(what: SemanticsMatcher) =
        compose.waitUntil("${what.description} is shown", 5_000) { compose.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }

    private fun tap(text: String) {
        await(text)
        compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    }

    private fun choose(text: String) {
        val button = hasText(text) and hasClickAction() and hasAnyAncestor(isDialog())
        await(button)
        compose.onNode(button).reach().performClick()
    }

    /** Lets the main thread go on meanwhile, which only looking at the database wouldn't. */
    private fun until(condition: () -> Boolean) =
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.waitForIdle()
            condition()
        }

    private fun <T> Flow<T>.now() = runBlocking { first() }

    private fun <T> Flow<T>.becomes(value: T) = until { now() == value }

    @Test
    fun `minutes and times are chosen from lists`() {
        show()
        tap("Minutes a day")
        choose("20 minutes")
        study.settings.dailyMinutes.becomes(20)
        await("20 minutes")

        tap("Usual study time")
        compose.onNode(hasText("I don't know yet") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("7:00 PM"))
        choose("7:00 PM")
        study.settings.usualTime.becomes(LocalTime.of(19, 0))
        tap("Evening reminder")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("9:00 PM"))
        choose("9:00 PM")
        study.settings.eveningTime.becomes(LocalTime.of(21, 0))
        tap("Usual study time")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("I don't know yet"))
        choose("I don't know yet")
        study.settings.usualTime.becomes(null)
    }

    @Test
    fun `reminders can be turned off, and then Android's settings don't matter`() {
        notifications.setNotificationsEnabled(false)
        show()
        await("Android doesn't let Kurt send notifications.")
        tap("Open Android's settings")
        shadowOf(app).nextStartedActivity.run {
            action shouldBe ACTION_APP_NOTIFICATION_SETTINGS
            getStringExtra(EXTRA_APP_PACKAGE) shouldBe app.packageName
        }
        compose.onNode(isToggleable() and hasText("Reminders")).assertIsOn().performClick()
        study.settings.remindersOn.becomes(false)
        await(isOff() and hasText("Reminders"))
        compose.onNodeWithText("Android doesn't let Kurt send notifications.").assertDoesNotExist()
        compose.onNodeWithText("Evening reminder").assertDoesNotExist()
    }

    @Test
    fun `nothing is said about notifications that Android allows`() {
        notifications.setNotificationsEnabled(true)
        show()
        await("Evening reminder")
        compose.onNodeWithText("Android doesn't let Kurt send notifications.").assertDoesNotExist()
    }

    @Test
    fun `a learned time is named, until the user chooses another`() {
        val now = study.clock.now
        runBlocking {
            study.settings.setUsualTime(LocalTime.of(18, 0), 0)
            for (daysAgo in 1L..5L) {
                val start = now.minus(Duration.ofDays(daysAgo)).plusSeconds(60 * 12)
                study.dao.insertSession(
                    Session(0, studyDay(start, study.clock.zone).toEpochDay(), start.toEpochMilli(), start.toEpochMilli(), Mode.FLIP, "{}"),
                )
            }
        }
        show()
        await("6:00 PM")
        await("You usually start at 6:12 PM, so Kurt comes then.")
        tap("Usual study time")
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("6:00 PM"))
        choose("6:00 PM")
        until { compose.onAllNodes(hasText("You usually start", substring = true)).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `a setting that can't be saved stays as it was, and the user hears of it`() {
        show()
        study.blockSettings()
        tap("Minutes a day")
        choose("20 minutes")
        await("That didn't work")
        choose("Close")
        await(hasText("Minutes a day") and hasText("15 minutes"))
        study.settings.dailyMinutes.now() shouldBe 15
    }

    @Test
    fun `a deck that can't be changed stays as it was, and the user hears of it`() {
        runBlocking { study.deck("Course") }
        show()
        val allow = study.refuse("UPDATE ON Deck")
        tap("Course")
        await("That didn't work")
        choose("Close")
        await(isOn() and hasText("Course"))
        allow()

        study.refuse("DELETE ON Deck")
        tap("Remove")
        choose("Remove")
        await("That didn't work")
        choose("Close")
        await(isOn() and hasText("Course"))
        runBlocking { study.dao.decks().size } shouldBe 1
    }

    @Test
    fun `a deck can be paused`() {
        val deck = runBlocking { study.deck("Course::Part 1") }
        show()
        await("Course › Part 1")
        compose
            .onNode(isToggleable() and hasText("Course › Part 1"))
            .performScrollTo()
            .assertIsOn()
            .performClick()
        until {
            runBlocking {
                study.dao
                    .decks()
                    .single { it.id == deck }
                    .enabled
            }.not()
        }
        await(isOff() and hasText("Course › Part 1"))
    }

    @Test
    fun `a deck is only removed after a question that names it`() {
        val unused = "a".repeat(64)
        File(temp.root, unused).writeText("sound")
        runBlocking {
            study.words(study.deck("Rivers"), 3)
            study.words(study.deck("Trees"), 2)
        }
        show()
        await("Rivers")

        fun remove() = compose.onNode(hasContentDescription("Remove Rivers")).performScrollTo().performClick()
        remove()
        compose.onNodeWithText("Remove “Rivers”?").assertIsDisplayed()
        compose.onNodeWithText("Your progress with its cards will be lost. This can't be undone.").assertIsDisplayed()
        choose("Cancel")
        runBlocking { study.dao.decks().map { it.name } } shouldContainExactly listOf("Rivers", "Trees")
        File(temp.root, unused).exists() shouldBe true
        remove()
        choose("Remove")
        until { runBlocking { study.dao.decks().map { it.name } } == listOf("Trees") }
        until { !File(temp.root, unused).exists() }
        runBlocking { study.dao.itemKeys().size } shouldBe 2
        until { compose.onAllNodes(hasText("Rivers")).fetchSemanticsNodes().isEmpty() }
    }

    /** Picks [file] whenever a file is asked for. */
    private val picker =
        object : ActivityResultRegistryOwner {
            override val activityResultRegistry =
                object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?,
                    ) {
                        dispatchResult(requestCode, file)
                    }
                }
        }
    private val file = Uri.parse("content://files/backup.zip")

    @Test
    fun `a restore asks first, and then the app starts again`() {
        shadowOf(app.contentResolver).registerInputStream(file, File("../NOTICE").inputStream())
        show()
        tap("Restore a backup")
        await("Everything that is in Ankim now will be replaced")
        choose("Cancel")
        tap("Restore a backup")
        choose("Restore")
        await("This backup is damaged, or it isn't one from Ankim.")
        await("Nothing was changed.")
        choose("Close")
        restarts shouldBe 0
    }

    @Test
    fun `the app starts again after a restore`() {
        val db = ankimDatabase(app, "ankim.db").build()
        val saved = ByteArrayOutputStream()
        runBlocking { Backup(app, db, temp.root).save { saved } }
        db.close()
        shadowOf(app.contentResolver).registerInputStream(file, saved.toByteArray().inputStream())
        show()
        tap("Restore a backup")
        choose("Restore")
        until { restarts == 1 }
    }

    @Test
    fun `a backup is written to the file that the user picks`() {
        val db = ankimDatabase(app, "ankim.db").build()
        val saved = ByteArrayOutputStream()
        shadowOf(app.contentResolver).registerOutputStream(file, saved)
        backup = Backup(app, db, temp.root)
        show()
        tap("Save a backup")
        await("Your backup is saved.")
        saved.size() shouldBeGreaterThan 1000
        db.close()
    }

    /** Another app's file, that can be there already. */
    private class Documents : ContentProvider() {
        override fun onCreate() = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ) = MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply { addRow(arrayOf<Any?>(document.length())) }

        override fun call(
            method: String,
            arg: String?,
            extras: Bundle?,
        ): Bundle? {
            if (method == "android:deleteDocument") document.delete()
            return null
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = 0
    }

    private fun document(
        content: String,
        open: () -> OutputStream = { document.outputStream() },
    ) {
        document = temp.newFile().apply { writeText(content) }
        Robolectric.buildContentProvider(Documents::class.java).create("files")
        shadowOf(app.contentResolver).run {
            registerOutputStreamSupplier(file, open)
            registerInputStreamSupplier(file) { document.inputStream() }
        }
    }

    /** The study's own database is only in memory, so its file can't be copied. */
    @Test
    fun `a backup that can't be made leaves an older one alone`() {
        document("an older backup")
        show()
        tap("Save a backup")
        await("The backup couldn't be saved. Is there enough space?")
        await("Nothing was changed.")
        choose("Close")
        document.readText() shouldBe "an older backup"
    }

    @Test
    fun `a new file goes when there is no backup for it`() {
        document("")
        show()
        tap("Save a backup")
        await("The backup couldn't be saved.")
        document.exists() shouldBe false
    }

    @Test
    fun `a file that can't even be opened hasn't lost anything`() =
        withRealDatabase {
            document("an older backup") { throw FileNotFoundException("The other app is out of order") }
            show()
            tap("Save a backup")
            await("Nothing was changed.")
            document.readText() shouldBe "an older backup"
        }

    @Test
    fun `a file that was emptied before the opening failed is lost`() =
        withRealDatabase {
            document("an older backup") {
                document.writeText("")
                throw FileNotFoundException("The other app is out of order")
            }
            show()
            tap("Save a backup")
            await("The file you chose is incomplete now and can't be restored.")
        }

    @Test
    fun `the user hears about media that aren't in the backup`() =
        withRealDatabase { db ->
            val names = listOf("a", "b").map { it.repeat(64) }
            File(temp.root, names[0]).writeText("not what its name says")
            runBlocking {
                val deck = db.dao().insertDeck(Deck(name = "Rivers", enabled = true, language = null))
                val item = Item(sourceKey = "a", deckId = deck, kind = ItemKind.WORD, position = 0, front = "Spree", back = "Spree")
                db.dao().insertItems(listOf(item.copy(audio = names[0], image = names[1]))).single()
            }
            document("")
            show()
            tap("Save a backup")
            await("Your backup is saved.")
            await("2 sounds or pictures aren't in it")
        }

    private fun withRealDatabase(test: (AnkimDatabase) -> Unit) {
        val db = ankimDatabase(app, "ankim.db").build()
        backup = Backup(app, db, temp.root)
        runBlocking { db.dao().decks() }
        test(db)
        db.close()
    }

    @Test
    fun `a cancelled save leaves an older backup alone`() =
        withRealDatabase {
            document("an older backup")
            show()
            runBlocking {
                importing.withLock {
                    tap("Save a backup")
                    await("Saving your backup…")
                    choose("Cancel")
                    until { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
                }
            }
            document.readText() shouldBe "an older backup"
        }

    @Test
    fun `an older file that is only half overwritten isn't deleted, and the user knows`() =
        withRealDatabase {
            document("an older backup") {
                object : FilterOutputStream(document.outputStream()) {
                    override fun write(
                        bytes: ByteArray,
                        offset: Int,
                        length: Int,
                    ) {
                        out.write(bytes, offset, 10)
                        throw IOException("The other app is full")
                    }
                }
            }
            show()
            tap("Save a backup")
            await("The file you chose is incomplete now and can't be restored.")
            compose.onNodeWithText("Nothing was changed.", substring = true).assertDoesNotExist()
            document.length() shouldBe 10
        }

    @Test
    fun `missing sounds and pictures are pointed out`() {
        runBlocking { study.word(study.deck("Rivers"), "Spree").let { study.dao.updateItems(listOf(it.copy(audio = "a".repeat(64)))) } }
        show()
        await("Some sounds and pictures are missing.")
    }

    @Test
    fun `the notices can be opened`() {
        show()
        tap("Licenses")
        showsNotices shouldBe true
        app.assets
            .open("NOTICE")
            .bufferedReader()
            .use { it.readText() } shouldBe File("../NOTICE").readText()
    }
}

private lateinit var document: File

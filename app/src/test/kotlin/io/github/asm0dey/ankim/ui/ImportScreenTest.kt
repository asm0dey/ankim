package io.github.asm0dey.ankim.ui

import android.app.Notification
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.asm0dey.ankim.AnkimApp
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.importer.DeckChoice
import io.github.asm0dey.ankim.importer.DeckFiles
import io.github.asm0dey.ankim.importer.ImportCancelReceiver
import io.github.asm0dey.ankim.importer.ImportJob
import io.github.asm0dey.ankim.importer.ImportPlan
import io.github.asm0dey.ankim.importer.ImportState
import io.github.asm0dey.ankim.importer.ImportWorker
import io.github.asm0dey.ankim.importer.InventedNote
import io.github.asm0dey.ankim.importer.InventedType
import io.github.asm0dey.ankim.importer.importing
import io.github.asm0dey.ankim.importer.removeDeck
import io.github.asm0dey.ankim.importer.writeDeck
import io.github.asm0dey.ankim.session.StudyFixture
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executors

// All decks are made up.

private val words =
    InventedType(
        11,
        listOf("Wort", "Bedeutung", "Artikel", "Plural"),
        "{{Artikel}} {{Wort}}" to "{{Bedeutung}} {{Plural}}",
        "{{Bedeutung}}" to "{{Artikel}} {{Wort}}",
    )
private val sentences = InventedType(12, listOf("Text"), "{{cloze:Text}}" to "{{cloze:Text}}", isCloze = true)

/** Asks for the word, so the guess takes the translation for the word. */
private val backwards = InventedType(13, listOf("Cara", "Dorso"), "{{Cara}}" to "{{Dorso}}")

private val german =
    listOf("Garten,garden,der,Gärten", "Lampe,lamp,die,Lampen", "Messer,knife,das,Messer", "Tisch,table,der,Tische") +
        listOf("Wolke,cloud,die,Wolken", "Fenster,window,das,Fenster", "Hafen,harbour,der,Häfen", "Tasse,cup,die,Tassen")

private val moreGerman =
    listOf("Apfel,apple,der,Äpfel", "Straße,street,die,Straßen", "Buch,book,das,Bücher", "Stuhl,chair,der,Stühle") +
        listOf("Uhr,clock,die,Uhren", "Bild,picture,das,Bilder", "Schuh,shoe,der,Schuhe", "Tür,door,die,Türen")

/** Nonsense, so that there are enough articles for a choice. */
private val nonsense =
    List(30) { at ->
        val noun = "${"BDFGKLMNPRSTVWZ"[at % 15]}${"aeiou"[at % 5]}${"lmnrst"[at / 5]}${"eiou"[at % 4]}k"
        "$noun,${noun.lowercase().reversed()},${listOf("der", "die", "das")[at % 3]},${noun}en"
    }

private fun germanNotes(
    deck: Long,
    lines: List<String> = german,
) = lines.map { it.split(',') }.map { InventedNote(it[0], words, deck, *it.toTypedArray()) }

private val spanish =
    listOf("house" to "casa", "book" to "libro", "table" to "mesa", "chair" to "silla", "window" to "ventana", "street" to "calle")

/** Where other apps have their files. */
class OtherApp : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ) = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
        addRow(arrayOf<Any?>(uri.getQueryParameter("name"), File(uri.path!!).length()))
    }

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor = ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)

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

@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w360dp-h740dp")
class ImportScreenTest {
    @get:Rule(order = 0)
    val study = StudyFixture()

    @get:Rule(order = 1)
    val temp = TemporaryFolder()

    @get:Rule(order = 2)
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val mediaDir by lazy { File(temp.root, "media") }
    private lateinit var job: ImportJob
    private var model by mutableStateOf<ImportViewModel?>(null)
    private var hasLeft = false

    /** What the phone takes each language for, by a word in it. */
    private val languages = mutableMapOf("garden" to "en", "Garten" to "de", "house" to "en", "casa" to "es", "Hund" to "de")

    @Before
    fun start() {
        Robolectric.setupContentProvider(OtherApp::class.java, "other")
        job = ImportJob(context, study.db, { Fsrs() }, mediaDir)
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration
                .Builder()
                .setExecutor(Executors.newSingleThreadExecutor())
                .setWorkerFactory(
                    object : WorkerFactory() {
                        override fun createWorker(
                            appContext: Context,
                            workerClassName: String,
                            workerParameters: WorkerParameters,
                        ): ListenableWorker = ImportWorker(appContext, workerParameters, job)
                    },
                ).build(),
        )
        model = newModel()
        compose.setContent { AnkimTheme { Surface { model?.let { ImportScreen(it) { hasLeft = true } } } } }
    }

    private fun newModel(files: DeckFiles = DeckFiles(context.contentResolver, File(context.cacheDir, "import"))) =
        ImportViewModel(study.dao, files, job) { text -> languages.entries.find { it.key in text }?.value }

    private fun file(
        content: File.() -> Unit,
        name: String = "deck.apkg",
    ): Uri {
        val file = temp.newFile().apply(content)
        return Uri.parse("content://other${file.path}?name=${Uri.encode(name)}")
    }

    private fun deck(
        notes: List<InventedNote>,
        vararg decks: Pair<Long, String> = arrayOf(1L to "Wörter"),
    ) = file({ writeDeck(decks.toMap(), notes) })

    private fun open(uri: Uri) = compose.runOnUiThread { model!!.open(uri) }

    private fun await(text: String) =
        compose.waitUntil("“$text” is shown", 10_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }

    private fun tap(text: String) {
        await(text)
        compose.onNode(hasText(text) and hasClickAction()).performClick()
    }

    private fun scrollAndTap(text: String) {
        await(text)
        compose.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    }

    private fun choose(text: String) =
        compose.onNode(hasText(text) and hasClickAction() and !hasSetTextAction() and hasAnyAncestor(isDialog())).performClick()

    private fun items() = runBlocking { study.dao.items(study.dao.itemKeys().map { it.id }) }

    private fun deckNames() = runBlocking { study.dao.decks().map { it.name to it.language } }

    private fun leftFiles() =
        File(context.cacheDir, "import")
            .walk()
            .filter { it.isFile }
            .toList()

    @Test
    fun `from a file to two decks with their languages`() {
        val notes =
            germanNotes(2) + germanNotes(3, moreGerman + nonsense) + InventedNote("empty", words, 2, "Leer", "", "", "") +
                InventedNote("gap", sentences, 3, "Ich helfe {{c1::dem::der}} Mann.")
        open(deck(notes, 1L to "Kurs", 2L to "Kurs::A1", 3L to "Kurs::A2", 4L to "Kurs::A3"))

        await("Which decks do you want?")
        compose.onNodeWithText("2 decks, 48 notes").assertIsDisplayed()
        compose.onNode(hasText("A1") and hasText("becomes a deck", substring = true)).assertIsOn()
        // The empty one isn't worth a line.
        compose.onNodeWithText("A3").assertDoesNotExist()
        tap("Kurs")
        compose.onNodeWithText("1 deck, 48 notes").assertIsDisplayed()
        tap("Kurs")
        compose.onNodeWithText("Tick at least one deck.").assertIsDisplayed()
        compose.onNodeWithText("Add").assertDoesNotExist()
        compose.onNode(hasText("A1") and hasClickAction()).performClick().assertIsOn()
        compose.onNode(hasText("Kurs") and hasClickAction()).fetchSemanticsNode().config[SemanticsProperties.ToggleableState] shouldBe
            ToggleableState.Indeterminate
        tap("A2")
        compose.onNodeWithText("2 decks, 48 notes").assertIsDisplayed()
        tap("Check the cards")

        await("What language does each deck teach?")
        compose.onNode(hasText("Kurs › A1") and hasText("German")).assertIsDisplayed()
        tap("Kurs › A2")
        compose.onNode(hasSetTextAction()).performTextInput("swiss")
        compose.onNode(hasText("Swiss German") and hasAnyAncestor(isDialog())).performClick()
        tap("Next")

        await("What is on these cards?")
        compose.onNodeWithText("Kind of card 1 of 1: Type 11").assertExists()
        // As they will be asked.
        for ((word, meaning) in listOf("der Garten" to "garden", "die Lampe" to "lamp", "das Messer" to "knife")) {
            compose.onNode(hasText(word) and hasText(meaning)).assertExists()
        }
        compose.onNode(hasText("Artikel") and hasText("der, die, das", substring = true)).assertExists()
        compose
            .onNode(hasText("Plural") and hasText("for example, Gärten"))
            .performScrollTo()
            .performClick()
            .assertIsOff()
        tap("Add")

        await("47 added, 1 skipped because a side was empty")
        deckNames() shouldContainExactly listOf("Kurs::A1" to "de", "Kurs::A2" to "gsw")
        items()
            .filter { it.kind == ItemKind.WORD }
            .flatMap { it.extras }
            .map { it.name }
            .toSet() shouldBe setOf("Artikel")
        tap("Back to Kurt")
        hasLeft shouldBe true
        leftFiles().shouldBeEmpty()
    }

    @Test
    fun `sides that are the wrong way round for the language are turned`() {
        open(deck(spanish.mapIndexed { at, (one, other) -> InventedNote("$at", backwards, 1, one, other) }))
        tap("Check the cards")
        await("What language does this deck teach?")
        compose.onNodeWithText("English").assertIsDisplayed()
        tap("Wörter")
        compose.onNode(hasSetTextAction()).performTextInput("Spanish")
        choose("Spanish")
        tap("Next")
        await("What is on these cards?")
        compose.onNode(hasText("casa") and hasText("house")).assertExists()
        compose.onNode(hasText("Word") and hasText("Dorso")).assertExists()

        scrollAndTap("Swap")
        compose.onNode(hasText("Word") and hasText("Cara")).assertExists()
        // The same field on both sides makes no sense, so picking the other side's field swaps, too.
        scrollAndTap("Word")
        choose("Dorso")
        compose.onNode(hasText("Meaning") and hasText("Cara")).assertExists()
        tap("Add")
        await("6 added")
        items().first().run { front to back } shouldBe ("casa" to "house")
    }

    @Test
    fun `cards that aren't words stay as they are in the deck`() {
        open(deck(germanNotes(1)))
        tap("Check the cards")
        tap("Next")
        scrollAndTap("Keep them as they are")
        compose.onNodeWithText("Swap").assertDoesNotExist()
        tap("Add")
        await("16 added")
        items().map { it.kind }.toSet() shouldBe setOf(ItemKind.PLAIN)
    }

    @Test
    fun `the app only asks what it can't tell`() {
        val decks = arrayOf(2L to "Kurs::A1", 3L to "Kurs::A2")
        open(deck(germanNotes(2) + germanNotes(3, moreGerman), *decks))
        // It knows everything here.
        tap("Add")
        await("16 added")
        deckNames() shouldContainExactly listOf("Kurs::A1" to "de", "Kurs::A2" to "de")
        items().first().run { front to back } shouldBe ("Garten" to "garden")
    }

    @Test
    fun `a deck that seems to teach the phone's own language is asked about, and then turned`() {
        open(deck(spanish.mapIndexed { at, (one, other) -> InventedNote("$at", backwards, 1, one, other) }))
        tap("Add")
        await("What language does this deck teach?")
        tap("Wörter")
        compose.onNode(hasSetTextAction()).performTextInput("Spanish")
        choose("Spanish")
        // Now it is clear which side is the word.
        tap("Add")
        await("6 added")
        items().first().run { front to back } shouldBe ("casa" to "house")
    }

    @Test
    fun `cards are asked about if the phone doesn't know their language`() {
        languages.clear()
        open(deck(germanNotes(1)))
        tap("Add")
        await("What language does this deck teach?")
        tap("Wörter")
        compose.onNode(hasSetTextAction()).performTextInput("Spanish")
        choose("Spanish")
        tap("Next")
        await("Kind of card 1 of 1: Type 11")
        tap("Add")
        await("8 added")
    }

    private fun importGerman() {
        open(deck(germanNotes(1)))
        tap("Add")
        await("8 added")
        tap("Back to Kurt")
    }

    @Test
    fun `a note type is asked about once`() {
        importGerman()
        val before = items()
        open(deck(germanNotes(1)))
        tap("Check the cards")
        await("What language does this deck teach?")
        // There is nothing more to ask.
        tap("Add")
        await("0 added")
        compose.onNodeWithText("Everything in this file was here already. Your progress is as it was.").assertIsDisplayed()
        items() shouldBe before
    }

    private fun remove(name: String) =
        runBlocking {
            val deck = study.dao.decks().single { it.name == name }
            removeDeck(study.db, mediaDir, deck.id)
        }

    @Test
    fun `a wrong import can be corrected after removing the deck, starting from what was chosen`() {
        runBlocking { study.deck("Other") }
        open(deck(germanNotes(1, german + moreGerman + nonsense)))
        tap("Check the cards")
        tap("Next")
        scrollAndTap("Swap")
        compose.onNode(hasText("Plural") and hasText("for example, Gärten")).performScrollTo().performClick()
        tap("Add")
        await("46 added")
        tap("Back to Kurt")
        remove("Wörter")

        open(deck(germanNotes(1, german + moreGerman + nonsense)))
        tap("Check the cards")
        tap("Next")
        await("What is on these cards?")
        compose.onNodeWithText("Keep them as they are").assertExists()
        compose.onNode(hasText("Word") and hasText("Bedeutung")).assertExists()
        compose.onNode(hasText("Plural") and hasText("for example, Gärten")).performScrollTo().assertIsOff()
        compose.onNode(hasText("Artikel") and hasText("der, die, das", substring = true)).assertIsOn()
        scrollAndTap("Swap")
        tap("Add")
        await("46 added")
        items().first().back shouldBe "garden"
    }

    @Test
    fun `removing another deck changes nothing about cards that stay`() {
        runBlocking { study.deck("Other") }
        open(deck(germanNotes(1)))
        tap("Check the cards")
        tap("Next")
        scrollAndTap("Swap")
        compose.onNode(hasText("Plural") and hasText("for example, Gärten")).performScrollTo().performClick()
        tap("Add")
        await("8 added")
        tap("Back to Kurt")
        val before = items()
        remove("Other")

        // The file has none of the notes that are here, but notes of the same type.
        open(deck(germanNotes(1, moreGerman), 1L to "Mehr Wörter"))
        tap("Check the cards")
        await("What language does this deck teach?")
        tap("Add")
        await("8 added")
        tap("Back to Kurt")
        open(deck(germanNotes(1)))
        tap("Check the cards")
        await("What language does this deck teach?")
        tap("Add")
        await("0 added")
        items().take(8) shouldBe before
        items() shouldHaveSize 16
    }

    @Test
    fun `cards that are there already can't change between words and other cards`() {
        importGerman()
        // Whatever is remembered about the type, the cards count.
        runBlocking { study.dao.saveMappings(study.dao.mappings().map { it.copy(isWords = false) }) }
        open(deck(germanNotes(1)))
        tap("Check the cards")
        tap("Next")
        await("These cards are in Ankim already, and you practice both sides.")
        compose.onNodeWithText("Keep them as they are").assertDoesNotExist()
        tap("Add")
        await("0 added")
        items() shouldHaveSize 8
    }

    @Test
    fun `a bad file says why, and changes nothing`() {
        open(file({ writeText("PK, but no deck") }))
        await("This deck file is damaged or incomplete. Try to download or export it again.")
        compose.onNodeWithText("Nothing was changed.").assertIsDisplayed()
        compose.onNodeWithText("Not enough space").assertDoesNotExist()
        leftFiles().shouldBeEmpty()

        open(file({ writeBytes(ByteArray(500) { it.toByte() }) }))
        await("There are no cards in this file.")
        compose.onNodeWithText("Nothing was changed.").assertIsDisplayed()
        open(Uri.parse("content://nobody/deck.apkg"))
        await("This file can't be opened.")
    }

    private class SmallDirectory(
        path: String,
        private val bytes: Long,
    ) : File(path) {
        override fun getUsableSpace() = (32L shl 20) + bytes
    }

    @Test
    fun `a full phone is not a bad file`() {
        model = newModel(DeckFiles(context.contentResolver, SmallDirectory(File(context.cacheDir, "import").path, bytes = 100)))
        open(deck(germanNotes(1)))
        await("Not enough space")
        compose.onNodeWithText("There is nothing wrong with the file", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Nothing was changed.").assertIsDisplayed()
    }

    @Test
    fun `an import can be cancelled before the first note, and nothing has changed`() {
        open(deck(germanNotes(1)))
        tap("Check the cards")
        tap("Next")
        await("What is on these cards?")
        // Something else has the media, so the import has to wait.
        runBlocking {
            importing.withLock {
                tap("Add")
                await("Adding your cards…")
                tap("Cancel")
                await("Cancelled. Nothing was changed.")
            }
        }
        items().shouldBeEmpty()
        deckNames().shouldBeEmpty()
        leftFiles().shouldBeEmpty()
    }

    @Test
    fun `the import goes on without its screen, with a notification`() {
        open(deck(germanNotes(1)))
        tap("Check the cards")
        tap("Next")
        await("What is on these cards?")
        runBlocking {
            importing.withLock {
                tap("Add")
                await("You can leave this screen, or study. Kurt carries on.")
                tap("Back to Kurt")
                hasLeft shouldBe true
                val store = ViewModelStore().also { it.put("import", model!!) }
                compose.runOnUiThread {
                    model = null
                    store.clear()
                }
            }
        }
        compose.waitUntil(timeoutMillis = 10_000) { job.state.value is ImportState.Done }
        items() shouldHaveSize 8
        // Whoever comes back sees how it ended.
        model = newModel()
        await("8 added")
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notificationChannels.map { it.name.toString() } shouldContainExactly listOf("Adding decks")
        // The launcher's own picture has wide margins, and is too small to see in the status bar.
        val started = generateSequence { shadowOf(context as AnkimApp).nextStartedService }
        val shown = started.firstNotNullOf { it.getParcelableExtra("KEY_NOTIFICATION", Notification::class.java) }
        shown.smallIcon.resId shouldBe R.drawable.ic_kurt
    }

    @Test
    fun `an import that was killed goes on when the app starts again, unless it was cancelled`() {
        val directory = File(context.cacheDir, "import/job")

        fun wasKilled() {
            directory.mkdirs()
            File(directory, "deck").writeText("Q: What is a gap?\nA: a hole")
            File(directory, "plan").writeText("""{"decks":[{"name":"Rules","ids":[]}],"mappings":[]}""")
            job = ImportJob(context, study.db, { Fsrs() }, mediaDir)
            job.resume()
        }
        runBlocking {
            importing.withLock {
                wasKilled()
                job.state.value shouldBe ImportState.Running(0f)
                job.cancel()
                compose.waitUntil(timeoutMillis = 10_000) { job.state.value == ImportState.Cancelled }
            }
        }
        leftFiles().shouldBeEmpty()
        ImportJob(context, study.db, { Fsrs() }, mediaDir).state.value shouldBe ImportState.Idle
        wasKilled()
        compose.waitUntil(timeoutMillis = 10_000) { job.state.value is ImportState.Done }
        items() shouldHaveSize 1
    }

    /** As after a start of the app, with an import that isn't done. */
    private fun leftJob(): ImportJob {
        val directory = File(context.cacheDir, "import/job").apply { mkdirs() }
        File(directory, "deck").writeText("Q: What is a gap?\nA: a hole")
        File(directory, "plan").writeText("""{"decks":[{"name":"Rules","ids":[]}],"mappings":[]}""")
        return ImportJob(context, study.db, { Fsrs() }, mediaDir)
    }

    private fun ImportJob.isOverForGood() {
        compose.waitUntil(timeoutMillis = 5_000) { state.value == ImportState.Cancelled }
        leftFiles().shouldBeEmpty()
        job = ImportJob(context, study.db, { Fsrs() }, mediaDir).also { it.resume() }
        job.state.value shouldBe ImportState.Idle
        items().shouldBeEmpty()
    }

    @Test
    fun `an import that Android has stopped can be cancelled`() {
        val job = leftJob()
        runBlocking {
            importing.withLock {
                val worker = launch(Dispatchers.IO) { job.run() }
                delay(200)
                worker.cancelAndJoin()
            }
        }
        job.state.value shouldBe ImportState.Running(0f)
        job.cancel()
        job.isOverForGood()
    }

    @Test
    fun `an import can be cancelled while Android stops it`() {
        val job = leftJob()
        runBlocking {
            importing.withLock {
                val worker = launch(Dispatchers.IO) { job.run() }
                delay(200)
                job.cancel()
                worker.cancelAndJoin()
            }
        }
        job.isOverForGood()
    }

    @Test
    fun `an app that is killed right after a cancel doesn't import later`() {
        val job = leftJob()
        runBlocking {
            importing.withLock {
                val worker = launch(Dispatchers.IO) { job.run() }
                delay(200)
                job.cancel()
                // What the next start would find, before the worker has cleaned up.
                ImportJob(context, study.db, { Fsrs() }, mediaDir).state.value shouldBe ImportState.Idle
                worker.cancelAndJoin()
            }
        }
    }

    @Test
    fun `an import can be cancelled while its file is moved`() {
        val plan = ImportPlan(listOf(DeckChoice("Rules", emptySet(), null)), emptyList())
        val file = temp.newFile().apply { writeText("Q: What is a gap?\nA: a hole") }
        runBlocking {
            val starting = launch(start = CoroutineStart.UNDISPATCHED) { job.start(file, plan) }
            job.cancel()
            starting.join()
        }
        job.isOverForGood()
    }

    @Test
    fun `a cancel while the file is moved leaves nothing for a later start`() {
        val plan = ImportPlan(listOf(DeckChoice("Rules", emptySet(), null)), emptyList())
        val file =
            object : File(temp.newFile().path) {
                override fun renameTo(target: File) = super.renameTo(target).also { job.cancel() }
            }
        file.writeText("Q: What is a gap?\nA: a hole")
        runBlocking {
            val starting = launch(start = CoroutineStart.UNDISPATCHED) { job.start(file, plan) }
            // Keeps start() from cleaning up, which needs this thread. The app could be killed now.
            Thread.sleep(500)
            job.state.value shouldBe ImportState.Running(0f, isCancelling = true)
            ImportJob(context, study.db, { Fsrs() }, mediaDir).state.value shouldBe ImportState.Idle
            starting.join()
        }
        job.isOverForGood()
    }

    @Test
    fun `the notification cancels like the screen`() {
        val old = leftJob()
        old.state.value shouldBe ImportState.Running(0f)
        val app = context as AnkimApp
        ImportCancelReceiver().onReceive(context, Intent())
        app.container.importJob.isOverForGood()
    }

    @Test
    fun `a file that is opened during an import comes after it`() {
        open(deck(germanNotes(1)))
        tap("Check the cards")
        tap("Next")
        await("What is on these cards?")
        runBlocking {
            importing.withLock {
                tap("Add")
                await("Adding your cards…")
                open(deck(listOf(InventedNote("gap", sentences, 1, "Das {{c1::ist}} gut.")), 1L to "Sätze"))
            }
        }
        await("8 added")
        tap("Back to Kurt")
        await("Sätze")
        hasLeft shouldBe false
    }

    @Test
    fun `a text file with cards becomes a deck, whatever its name tries`() {
        open(file({ writeText("Q: What is a gap?\nA: a hole\n\nC: Der Hund [ist] müde.") }, "../../databases/Meine Regeln.md"))
        await("What language does this deck teach?")
        compose.onNode(hasText("Meine Regeln") and hasText("German")).assertIsDisplayed()
        tap("Add")
        await("2 added")
        deckNames() shouldContainExactly listOf("Meine Regeln" to "de")
    }

    @Test
    fun `Back goes page by page and keeps what was chosen`() {
        open(deck(germanNotes(1)))
        tap("Check the cards")
        tap("Next")
        scrollAndTap("Swap")
        tap("Back")
        await("What language does this deck teach?")
        tap("Next")
        compose.onNode(hasText("Word") and hasText("Bedeutung")).assertExists()
        repeat(2) { tap("Back") }
        await("Which decks do you want?")
        tap("Back")
        await("Add a deck")
        hasLeft shouldBe false
        tap("Back")
        hasLeft shouldBe true
        compose.waitUntil(timeoutMillis = 5_000) { leftFiles().isEmpty() }
    }

    @Test
    fun `the pages never sort cards into vocabulary and grammar`() {
        val forbidden = Regex("vocabulary|grammar", RegexOption.IGNORE_CASE)

        fun check() {
            val texts =
                compose
                    .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
                    .fetchSemanticsNodes()
                    .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
            texts.filter { forbidden in it.text }.shouldBeEmpty()
        }
        check()
        open(deck(germanNotes(1)))
        for (page in listOf("Which decks do you want?", "What language does this deck teach?", "What is on these cards?")) {
            await(page)
            check()
            if (page == "Which decks do you want?") {
                tap("Check the cards")
            } else if (page != "What is on these cards?") {
                tap("Next")
            }
        }
    }
}

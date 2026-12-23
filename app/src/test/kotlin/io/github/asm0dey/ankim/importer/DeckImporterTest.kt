package io.github.asm0dey.ankim.importer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.ExtraField
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.data.Review
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.PastReview
import io.github.asm0dey.ankim.fsrs.Rating
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeSorted
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

// All decks are made up.

private const val DAY = 86_400_000L
private const val START = 1_750_000_000_000L

private const val WORDS = 1L
private const val CLOZE = 2L
private const val PAIRS = 3L

private class Note(
    val guid: String,
    val type: Long,
    vararg val fields: String,
    val deck: Long = 1,
    /** Of the second card. */
    val otherDeck: Long = deck,
    /** By card, times and ratings. */
    val reviews: Map<Int, List<Pair<Long, Int>>> = emptyMap(),
)

private fun word(
    guid: String,
    word: String,
    meaning: String,
    article: String = "",
    plural: String = "",
    example: String = "",
    sound: String = "",
    note: String = "",
    deck: Long = 1,
    reviews: Map<Int, List<Pair<Long, Int>>> = emptyMap(),
) = Note(guid, WORDS, word, meaning, article, plural, example, sound, note, deck = deck, reviews = reviews)

private fun type(
    id: Long,
    isCloze: Boolean,
    fields: List<String>,
    vararg templates: Pair<String, String>,
) = JSONObject()
    .put("name", "Type $id")
    .put("type", if (isCloze) 1 else 0)
    .put("flds", JSONArray(fields.map { JSONObject().put("name", it) }))
    .put("tmpls", JSONArray(templates.map { (question, answer) -> JSONObject().put("qfmt", question).put("afmt", answer) }))

private val types =
    JSONObject()
        .put(
            "$WORDS",
            type(
                WORDS,
                false,
                listOf("Word", "Meaning", "Article", "Plural", "Example", "Sound", "Note"),
                "{{Article}} {{Word}}" to "{{Meaning}} {{Plural}} {{Example}} {{Sound}} {{Note}}",
                "{{Meaning}}" to "{{Article}} {{Word}}",
            ),
        ).put("$CLOZE", type(CLOZE, true, listOf("Text"), "{{cloze:Text}}" to "{{cloze:Text}}"))
        .put("$PAIRS", type(PAIRS, false, listOf("One", "Two"), "{{One}}" to "{{Two}}"))

private fun mappings(articles: List<String>): List<NoteMapping> {
    val none = NoteMapping("", false, "", null, emptyList(), null, null, null, null)
    val extras = listOf(ExtraField("Article", articles, true, emptyList()), ExtraField("Plural", emptyList(), false, emptyList()))
    return listOf(
        none.copy(
            noteTypeKey = "$WORDS",
            isWords = true,
            wordField = "Word",
            meaningField = "Meaning",
            extraFields = extras,
            exampleField = "Example",
            noteField = "Note",
            audioField = "Sound",
        ),
        none.copy(noteTypeKey = "$CLOZE", wordField = "Text"),
        none.copy(noteTypeKey = "$PAIRS", wordField = "One", meaningField = "Two"),
    )
}

@RunWith(AndroidJUnit4::class)
class DeckImporterTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val db =
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AnkimDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    private val dao = db.dao()
    private val mediaDir by lazy { File(temp.root, "media") }
    private val fsrs = Fsrs()

    @After
    fun tearDown() = db.close()

    private fun deckFile(
        notes: Sequence<Note>,
        decks: Map<Long, String> = mapOf(1L to "Words"),
        media: Map<String, ByteArray> = emptyMap(),
        damaged: String? = null,
    ): File {
        val database = temp.newFile()
        SQLiteDatabase.openDatabase(database.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.fill(notes, decks) }
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("collection.anki21"))
            database.inputStream().use { it.copyTo(zip) }
            zip.putNextEntry(ZipEntry("media"))
            val names = JSONObject()
            media.keys.forEachIndexed { at, name -> names.put("$at", name) }
            zip.write("$names".toByteArray())
            media.values.forEachIndexed { at, content ->
                zip.putNextEntry(ZipEntry("$at"))
                zip.write(content)
            }
        }
        if (damaged != null) {
            // The data come after a header of 30 bytes and the entry's name. A compressed block of type 3 doesn't exist, so
            // reading it throws an IOException.
            val bytes = file.readBytes()
            val name = "${media.keys.indexOf(damaged)}"
            val header = Regex("(?s)PK\u0003\u0004.{22}\u0001\u0000.{2}$name").find(bytes.toString(Charsets.ISO_8859_1))
            bytes[header.shouldNotBeNull().range.last + 1] = 7
            file.writeBytes(bytes)
        }
        return file
    }

    private fun SQLiteDatabase.fill(
        notes: Sequence<Note>,
        decks: Map<Long, String>,
    ) {
        beginTransaction()
        execSQL("CREATE TABLE col (models TEXT, decks TEXT)")
        execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY, guid TEXT, mid INTEGER, flds TEXT)")
        execSQL("CREATE TABLE cards (id INTEGER PRIMARY KEY, nid INTEGER, did INTEGER, odid INTEGER, ord INTEGER)")
        execSQL("CREATE TABLE revlog (id INTEGER PRIMARY KEY, cid INTEGER, ease INTEGER, type INTEGER)")
        execSQL("CREATE INDEX card_note ON cards (nid)")
        execSQL("CREATE INDEX review_card ON revlog (cid)")
        val deckJson = JSONObject()
        decks.forEach { (id, name) -> deckJson.put("$id", JSONObject().put("name", name)) }
        execSQL("INSERT INTO col VALUES (?, ?)", arrayOf("$types", "$deckJson"))
        var card = 0L
        notes.forEachIndexed { at, note ->
            execSQL("INSERT INTO notes VALUES (?, ?, ?, ?)", arrayOf<Any>(at + 1, note.guid, note.type, note.fields.joinToString("\u001f")))
            for (ord in 0..(if (note.type == WORDS) 1 else 0)) {
                execSQL(
                    "INSERT INTO cards VALUES (?, ?, ?, 0, ?)",
                    arrayOf<Any>(
                        ++card,
                        at + 1,
                        if (ord ==
                            0
                        ) {
                            note.deck
                        } else {
                            note.otherDeck
                        },
                        ord,
                    ),
                )
                for ((time, rating) in note.reviews[ord].orEmpty()) {
                    execSQL("INSERT INTO revlog VALUES (?, ?, ?, 1)", arrayOf<Any>(time, card, rating))
                }
            }
        }
        setTransactionSuccessful()
        endTransaction()
    }

    private suspend fun import(
        file: File,
        vararg decks: DeckChoice = arrayOf(DeckChoice("Words", setOf(1), null)),
        importer: DeckImporter = DeckImporter(db, fsrs, mediaDir),
        onProgress: (Float) -> Unit = {},
    ): ImportSummary =
        AnkiPackage.open(file, File(temp.root, "work")).use { pkg ->
            val words = pkg.notes(decks.flatMap { it.ankiDeckIds }.toSet()).filter { it.noteTypeId == WORDS }
            val articles =
                words
                    .map { it.fields[2] }
                    .filter(String::isNotEmpty)
                    .toSet()
                    .sorted()
            importer.import(pkg, decks.toList(), mappings(articles), onProgress)
        }

    private suspend fun import(vararg notes: Note) = import(deckFile(notes.asSequence()))

    private suspend fun items(): List<Item> = dao.items(dao.itemKeys().map { it.id }).sortedWith(compareBy({ it.deckId }, { it.position }))

    private suspend fun item(key: String) = items().single { it.sourceKey == key }

    private suspend fun Item.tracks() = dao.tracks(id)

    private suspend fun kinds(key: String) = item(key).tracks().map { it.kind to it.field }

    /** Every row of every table, and all media. */
    private fun everything(): List<Any?> =
        listOf("Deck", "NoteMapping", "Item", "Track", "MergedNote", "Review", "Session", "KurtRow").flatMap { table ->
            db.query("SELECT * FROM $table ORDER BY rowid", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(table to List(cursor.columnCount, cursor::getString)) }
            }
        } + mediaFiles()

    /** Answers one question about the item, as a session does. */
    private suspend fun study(
        key: String,
        kind: TrackKind,
    ): Track {
        val track = item(key).tracks().single { it.kind == kind }.studied()
        dao.recordAnswer(Review(trackId = track.id, at = 5, rating = Rating.GOOD, durationMs = 1, sessionId = 1), track)
        return track
    }

    private fun mediaFiles() =
        mediaDir
            .walk()
            .filter { it.isFile }
            .map { it.name to it.length() }
            .sortedBy { it.first }
            .toList()

    private val german =
        listOf(
            word("g1", "Garten", "garden", "der", "Gärten"),
            word("g2", "Lampe", "lamp", "die", "Lampen"),
            word("g3", "Messer", "knife", "das", "Messer"),
            word("g4", "Tisch", "table", "der", "Tische"),
            word("g5", "Wolke", "cloud", "die", "Wolken"),
            word("g6", "Fenster", "window", "das", "Fenster"),
            word("g7", "Hafen", "harbour", "der", "Häfen"),
            word("g8", "Tasse", "cup", "die", "Tassen"),
            word("g9", "schnell", "fast"),
            Note("gap", CLOZE, "Ich helfe {{c1::dem::der}} Mann."),
        )

    private val spanish =
        listOf(
            word("g1", "libro", "book", "el", "libros"),
            word("g2", "mesa", "table", "la", "mesas"),
            word("g3", "coche", "car", "el", "coches"),
            word("g4", "silla", "chair", "la", "sillas"),
            word("g5", "vaso", "glass", "el", "vasos"),
            word("g6", "puerta", "door", "la", "puertas"),
            word("g7", "plato", "plate", "el", "platos"),
            word("g8", "ventana", "window", "la", "ventanas"),
            word("g9", "rápido", "fast"),
            Note("gap", CLOZE, "Vivo en {{c1::las::la}} casas."),
        )

    private fun `words get their tracks`(
        deck: List<Note>,
        language: String?,
        front: String,
    ) = runBlocking<Unit> {
        import(deckFile(deck.asSequence()), DeckChoice("Words", setOf(1), language)) shouldBe ImportSummary(10, 0, 0)

        item("g1").front shouldBe front
        item("g1").extras.map { it.name } shouldBe listOf("Article", "Plural")
        kinds("g1") shouldContainExactlyInAnyOrder
            listOf(
                TrackKind.UNDERSTAND to "",
                TrackKind.RECALL to "",
                TrackKind.FIELD to "Article",
                TrackKind.FIELD to "Plural",
            )
        kinds("g9") shouldContainExactlyInAnyOrder listOf(TrackKind.UNDERSTAND to "", TrackKind.RECALL to "")
        kinds("gap:0") shouldBe listOf(TrackKind.GAP to "")
        dao.deck("Words") shouldBe Deck(item("g1").deckId, "Words", enabled = true, language = language)

        val queued = items().flatMap { item -> item.tracks().filter { it.queuedAt != null }.map { item.kind to it.kind } }.toSet()
        queued shouldBe setOf(ItemKind.WORD to TrackKind.UNDERSTAND, ItemKind.GAP to TrackKind.GAP)
        items().flatMap { it.tracks() }.filter { it.startedAt != null || it.memory != null || it.dueAt != null }.shouldBeEmpty()
    }

    @Test
    fun `a German deck arrives with its tracks`() = `words get their tracks`(german, "de", "der Garten")

    @Test
    fun `a Spanish deck arrives with its tracks`() = `words get their tracks`(spanish, "es", "el libro")

    @Test
    fun `a deck without a language arrives the same`() = `words get their tracks`(spanish, null, "el libro")

    /** The words whose sentences show that "den" and "der" are lead words come last. */
    private fun sentences() =
        listOf(word("first", "Kampf", "fight", "der", example = "Ich sehe den Kampf.<br>I see the fight.")) +
            listOf("Tisch", "Garten", "Mantel", "Koffer", "Hafen", "Ofen").mapIndexed { at, word ->
                word("w$at", word, "meaning $at", "der", example = "Wir sehen den $word.<br>We see it.")
            } +
            listOf("Lampe", "Tasse", "Wolke", "Katze").mapIndexed { at, word ->
                word("d$at", word, "other $at", "die", example = "Hier ist $word.<br>Here it is.")
            }

    @Test
    fun `gaps come from everything the deck teaches, and a removed track stays removed`() =
        runBlocking<Unit> {
            val file = deckFile(sentences().asSequence())
            import(file)

            item("first").gap?.answer shouldBe "den"
            val track = item("first").tracks().single { it.kind == TrackKind.GAP }
            track.queuedAt shouldBe null
            kinds("d0").map { it.first } shouldBe listOf(TrackKind.UNDERSTAND, TrackKind.RECALL, TrackKind.FIELD)

            dao.updateTracks(listOf(track.copy(removed = true)))
            import(file) shouldBe ImportSummary(0, 0, 0)
            item("first").tracks().single { it.kind == TrackKind.GAP } shouldBe track.copy(removed = true)
        }

    @Test
    fun `equal words become one, with what each of them has and the longest history`() =
        runBlocking<Unit> {
            val once = listOf(START to 3)
            val twice = listOf(START + 1 to 3, START + DAY to 3)
            val notes =
                listOf(
                    word("a", "leise", "quiet", reviews = mapOf(0 to once, 1 to once.map { (at, _) -> at + 5 to 1 })),
                    word("other", "laut", "loud"),
                    word("b", "leise", "quiet", sound = "[sound:b.mp3]", note = "a note", reviews = mapOf(0 to twice)),
                    word("c", "leise", "quiet", sound = "[sound:c.mp3]", plural = "x"),
                    word("d", "leise", "silent"),
                )
            val sounds = mapOf("b.mp3" to ByteArray(10) { 1 }, "c.mp3" to ByteArray(20) { 2 })
            val file = deckFile(notes.asSequence(), media = sounds)
            import(file) shouldBe ImportSummary(3, 0, 0)

            items().map { it.sourceKey } shouldContainExactlyInAnyOrder listOf("a", "other", "d")
            item("a").note shouldBe "a note"
            // Only the sound that is used was copied.
            mediaFiles() shouldBe listOf(item("a").audio.shouldNotBeNull() to 10L)
            val (understand, recall) = item("a").tracks()
            understand.lastReviewAt shouldBe START + DAY
            recall.lastReviewAt shouldBe START + 5

            val before = everything()
            import(file) shouldBe ImportSummary(0, 0, 0)
            everything() shouldBe before

            // Neither when the first of them is gone, nor when only that one has changed.
            import(deckFile(notes.drop(1).asSequence(), media = sounds)) shouldBe ImportSummary(0, 0, 0)
            import(deckFile((listOf(word("a", "leise", "quiet, soft")) + notes.drop(1)).asSequence(), media = sounds)) shouldBe
                ImportSummary(0, 1, 0)
            items() shouldHaveSize 3
            item("a").back shouldBe "quiet, soft"
            import(deckFile((listOf(word("a", "leise", "quiet, soft")) + notes.drop(1)).asSequence(), media = sounds)) shouldBe
                ImportSummary(0, 0, 0)
            // The new back is fine, too, and then the old one is over.
            val both = listOf(word("a", "leise", "quiet, soft"), word("b", "leise", "quiet, soft", note = "a note"))
            import(*both.toTypedArray()).added shouldBe 0
            import(both[0], word("b", "leise", "quiet", note = "a note")) shouldBe ImportSummary(1, 0, 0)
        }

    @Test
    fun `a merged note that becomes another word is an item of its own`() =
        runBlocking<Unit> {
            import(word("a", "leise", "quiet"), word("b", "leise", "quiet"), word("t", "Stuhl", "chair"))
            val studied = study("a", TrackKind.UNDERSTAND)
            val changed = arrayOf(word("a", "leise", "quiet"), word("b", "Tisch", "table", plural = "Tische"), word("t", "Stuhl", "chair"))
            import(*changed) shouldBe ImportSummary(1, 0, 0)

            item("a").extras.shouldBeEmpty()
            item("a").tracks() shouldHaveSize 2
            item("a").tracks().first() shouldBe studied
            item("b").run { front to extras.map { it.value } } shouldBe ("Tisch" to listOf("Tische"))
            item("b").tracks().filter { it.memory != null }.shouldBeEmpty()
            dao.mergedNotes().shouldBeEmpty()
            import(*changed) shouldBe ImportSummary(0, 0, 0)
        }

    @Test
    fun `when the leading note becomes another word, the merged ones keep the old word together`() =
        runBlocking<Unit> {
            val names = mapOf(1L to "All::1", 2L to "All::2")
            val choice = DeckChoice("All", setOf(1, 2), null)
            val old = listOf(word("b", "leise", "quiet", note = "b's"), word("c", "leise", "quiet", plural = "x", deck = 2))
            import(deckFile((listOf(word("a", "leise", "quiet")) + old).asSequence(), names), choice) shouldBe ImportSummary(1, 0, 0)
            val studied = study("a", TrackKind.RECALL)

            // Only one of the merged notes is there.
            val changed = word("a", "Tisch", "table")
            import(deckFile(sequenceOf(changed, old[0]), names), DeckChoice("All", setOf(1), null)) shouldBe ImportSummary(1, 1, 0)
            item("a").run { listOf(front, back, note) } shouldBe listOf("Tisch", "table", null)
            item("a").extras.shouldBeEmpty()
            item("a").tracks().single { it.kind == TrackKind.RECALL } shouldBe studied
            item("b").note shouldBe "b's"

            import(deckFile((listOf(changed) + old).asSequence(), names), choice) shouldBe ImportSummary(0, 1, 0)
            item("b").extras.map { it.value } shouldBe listOf("x")
            dao.mergedNotes().map { it.sourceKey to it.itemId } shouldBe listOf("c" to item("b").id)
        }

    @Test
    fun `a merged note that becomes a word that is there joins it`() =
        runBlocking<Unit> {
            import(word("a", "rojo", "red"), word("b", "rojo", "red"), word("c", "verde", "green"))
            import(word("a", "rojo", "red"), word("b", "verde", "green", note = "b's"), word("c", "verde", "green")) shouldBe
                ImportSummary(0, 1, 0)
            item("c").note shouldBe "b's"
            dao.mergedNotes().map { it.sourceKey to it.itemId } shouldBe listOf("b" to item("c").id)
        }

    private val withMedia =
        listOf(
            word(
                "first",
                "Kampf<img src=\"p.jpg\">",
                "fight",
                "der",
                example = "Ich sehe den Kampf.<br>I see the fight.<br>[sound:s.mp3]",
                sound = "[sound:w.mp3]",
            ),
            Note("pair", PAIRS, "Yo ___ alto. [sound:w.mp3]", "soy"),
        ) + sentences().drop(1)

    @Test
    fun `a file without its media leaves the media alone`() =
        runBlocking<Unit> {
            val media = mapOf("p.jpg" to ByteArray(10), "s.mp3" to ByteArray(20), "w.mp3" to ByteArray(30))
            import(deckFile(withMedia.asSequence(), media = media))
            item("first").run { listOf(audio, image, gap?.audio) }.filterNotNull() shouldHaveSize 3
            mediaFiles() shouldHaveSize 3

            val before = everything()
            repeat(2) {
                import(deckFile(withMedia.asSequence())) shouldBe ImportSummary(0, 0, 0)
                everything() shouldBe before
            }
            // One that the note doesn't name any more goes, also when the others are missing.
            val silent = word("first", "Kampf<img src=\"p.jpg\">", "fight", "der", example = "Ich sehe den Kampf.<br>I see the fight.")
            import(deckFile((listOf(silent) + withMedia.drop(1)).asSequence())) shouldBe ImportSummary(0, 1, 0)
            item("first").run { listOf(audio, image != null, gap?.audio, gap?.answer) } shouldBe listOf(null, true, null, "den")
        }

    @Test
    fun `adding a deck again brings back media that the phone has lost`() =
        runBlocking<Unit> {
            val media = mapOf("p.jpg" to ByteArray(10), "s.mp3" to ByteArray(20), "w.mp3" to ByteArray(30))
            import(deckFile(withMedia.asSequence(), media = media))
            val before = everything()
            val files = mediaFiles()
            // As after a restore by Android, which leaves media out.
            mediaDir.deleteRecursively()
            import(deckFile(withMedia.asSequence(), media = media)) shouldBe ImportSummary(0, 0, 0)
            mediaFiles() shouldBe files
            everything() shouldBe before
        }

    @Test
    fun `a card that changes its kind keeps its progress`() =
        runBlocking<Unit> {
            val gap = Note("n", PAIRS, "Ich ___ müde.", "bin")
            val plain = Note("n", PAIRS, "Ich ___ müde.", "bin, oder ich war es")
            for ((from, to) in listOf(gap to plain, plain to gap)) {
                import(from)
                val old = item("n:0")
                val studied = study("n:0", TrackKind.valueOf(old.kind.name)).copy(removed = true)
                dao.updateTracks(listOf(studied))

                import(to) shouldBe ImportSummary(0, 1, 0)
                val new = item("n:0")
                new.kind shouldNotBe old.kind
                new.tracks() shouldBe listOf(studied.copy(kind = TrackKind.valueOf(new.kind.name)))
                dao.reviews(studied.id) shouldHaveSize 1
                import(to) shouldBe ImportSummary(0, 0, 0)
                dao.deleteDeck(new.deckId)
            }
        }

    @Test
    fun `a part of a deck, which teaches less, takes no gap away`() =
        runBlocking<Unit> {
            val notes = sentences()
            import(*notes.toTypedArray())
            val gap = item("first").gap.shouldNotBeNull()
            import(notes.first(), notes.last()) shouldBe ImportSummary(0, 0, 0)
            item("first").gap shouldBe gap
            // It isn't about another word.
            import(word("first", "Streit", "quarrel", "der"))
            item("first").gap shouldBe null
        }

    @Test
    fun `a word like one that is already there becomes a part of it`() =
        runBlocking<Unit> {
            import(word("a", "rojo", "red"), word("b", "verde", "green"))
            val notes = arrayOf(word("c", "rojo", "red", note = "a note"), word("d", "azul", "blue"))
            import(*notes) shouldBe ImportSummary(1, 1, 0)
            item("a").note shouldBe "a note"
            items() shouldHaveSize 3
            import(*notes) shouldBe ImportSummary(0, 0, 0)

            // What it has already stays.
            import(word("e", "rojo", "red", note = "another note", sound = "[sound:missing.mp3]")) shouldBe ImportSummary(0, 0, 0)
            item("a").run { note to audio } shouldBe ("a note" to null)
        }

    @Test
    fun `a new word with the old text of a changed one is a word of its own`() =
        runBlocking<Unit> {
            import(word("a", "banco", "bench"))
            val notes = arrayOf(word("a", "banco", "bank"), word("b", "banco", "bench"))
            import(*notes) shouldBe ImportSummary(1, 1, 0)
            import(*notes) shouldBe ImportSummary(0, 0, 0)
            items().map { it.back } shouldBe listOf("bank", "bench")
        }

    @Test
    fun `a part of a file imported later updates the items where they are`() =
        runBlocking<Unit> {
            val names = mapOf(1L to "German", 2L to "German::A1", 3L to "German::A2")
            val notes =
                listOf(
                    word("a", "leise", "quiet", deck = 2),
                    word("b", "leise", "quiet", note = "a note", deck = 3),
                    word("c", "laut", "loud", deck = 3),
                )
            val file = deckFile(notes.asSequence(), names)
            import(file, DeckChoice("German", setOf(1, 2, 3), "de")) shouldBe ImportSummary(2, 0, 0)
            val before = everything()

            import(file, DeckChoice("German A1", setOf(2), "de")) shouldBe ImportSummary(0, 0, 0)
            import(file, DeckChoice("German A2", setOf(3), "de")) shouldBe ImportSummary(0, 0, 0)
            everything() shouldBe before
            dao.deck("German A1") shouldBe null
        }

    @Test
    fun `decks ticked apart stay apart, and a note in both is one item with both histories`() =
        runBlocking<Unit> {
            val names = mapOf(1L to "A1", 2L to "A2")
            val notes = listOf(word("a", "leise", "quiet", deck = 1), word("b", "leise", "quiet", deck = 2))
            import(deckFile(notes.asSequence(), names), DeckChoice("A1", setOf(1), "de"), DeckChoice("A2", setOf(2), "en")) shouldBe
                ImportSummary(2, 0, 0)
            item("a").deckId shouldBe dao.deck("A1")?.id
            item("b").deckId shouldBe dao.deck("A2")?.id
            dao.deck("A2")?.language shouldBe "en"

            val split =
                Note(
                    "split",
                    WORDS,
                    "laut",
                    "loud",
                    "",
                    "",
                    "",
                    "",
                    "",
                    deck = 2,
                    otherDeck = 1,
                    reviews = mapOf(0 to listOf(START to 3), 1 to listOf(START + 1 to 3)),
                )
            import(deckFile(sequenceOf(split), names), DeckChoice("A1", setOf(1), "de"), DeckChoice("A2", setOf(2), "en")) shouldBe
                ImportSummary(1, 0, 0)
            item("split").tracks().map { it.lastReviewAt } shouldBe listOf(START, START + 1)
        }

    @Test
    fun `positions follow the names of the decks, then the file`() =
        runBlocking<Unit> {
            val names = mapOf(1L to "B1::01", 2L to "A1::10", 3L to "A1::02", 4L to "A1", 5L to "A1::9 x")
            val notes =
                listOf(1L, 2, 3, 4, 5).flatMap { deck ->
                    listOf("z", "a").map { Note("$it$deck", PAIRS, "7 + $deck $it", "$deck", deck = deck) }
                }
            val file = deckFile(notes.asSequence(), names)
            import(file, DeckChoice("All", names.keys, null))
            items().map { it.sourceKey.dropLast(2) } shouldBe listOf("z4", "a4", "z3", "a3", "z5", "a5", "z2", "a2", "z1", "a1")
            items().map { it.position } shouldBe List(10) { it }

            val later = notes + Note("new", PAIRS, "a new question", "1", deck = 4)
            import(deckFile(later.asSequence(), names), DeckChoice("All", names.keys, null)) shouldBe ImportSummary(1, 0, 0)
            items().last().sourceKey shouldBe "new:0"
        }

    private val alphabet = List(40) { "${'a' + it / 2}${"mz"[it % 2]}ol" }

    @Test
    fun `alphabetical words are shuffled, the same on every run`() =
        runBlocking<Unit> {
            fun notes(order: List<String>) =
                order.mapIndexed { at, text -> word(text, text, "meaning $text", if (at % 2 == 0) "el" else "la") }.asSequence()

            val file = deckFile(notes(alphabet))
            import(file)
            val shuffled = items().map { it.sourceKey }
            shuffled shouldNotBe alphabet
            shuffled shouldContainExactlyInAnyOrder alphabet
            dao.deleteDeck(items().first().deckId)
            import(file)
            items().map { it.sourceKey } shouldBe shuffled

            dao.deleteDeck(items().first().deckId)
            val mixed = alphabet.shuffled(java.util.Random(3))
            import(deckFile(notes(mixed)))
            items().map { it.sourceKey } shouldBe mixed
        }

    @Test
    fun `chapters in alphabetical order stay together, unless they go on with the alphabet`() =
        runBlocking<Unit> {
            val names = mapOf(1L to "All::1", 2L to "All::2")
            val choice = DeckChoice("All", setOf(1, 2), null)

            suspend fun import(chapterOf: (Int) -> Long) =
                import(
                    deckFile(
                        alphabet
                            .mapIndexed {
                                at,
                                text,
                                ->
                                word(text, text, "meaning", deck = chapterOf(at))
                            }.asSequence(),
                        names,
                    ),
                    choice,
                )

            import { if (it % 2 == 0) 1 else 2 }
            items().take(20).map { it.sourceKey }.run {
                this shouldContainExactlyInAnyOrder alphabet.filterIndexed { at, _ -> at % 2 == 0 }
                this shouldNotBe sorted()
            }
            dao.deleteDeck(items().first().deckId)

            import { if (it < 20) 1 else 2 }
            (items().take(20).map { it.sourceKey } intersect alphabet.drop(20).toSet()).shouldNotBeEmpty()
        }

    @Test
    fun `history becomes the memory of its track`() =
        runBlocking<Unit> {
            val reviews = mapOf(0 to listOf(START to 3, START + 2 * DAY to 1, START + 5 * DAY to 4), 1 to listOf(START + 7 to 2))
            import(word("a", "leise", "quiet", reviews = reviews))

            val (understand, recall) = item("a").tracks()
            val expected = fsrs.replay(listOf(PastReview(3, 0f), PastReview(1, 2f), PastReview(4, 3f)))
            understand.memory shouldBe expected.memory
            understand.s90 shouldBe expected.s90
            understand.lastReviewAt shouldBe START + 5 * DAY
            understand.dueAt shouldBe START + 5 * DAY + (expected.intervalDays * DAY.toDouble()).toLong()
            understand.startedAt shouldBe START
            recall.startedAt shouldBe START + 7
            item("a").tracks().map { it.imported } shouldBe listOf(true, true)
            recall.memory.shouldNotBeNull()
        }

    @Test
    fun `history with impossible times does no harm`() =
        runBlocking<Unit> {
            val future = 9_000_000_000_000_000_000L
            import(word("a", "leise", "quiet", reviews = mapOf(0 to listOf(5L to 3, future to 1), 1 to listOf(-future to 1, START to 3))))
            val now = System.currentTimeMillis()
            for (track in item("a").tracks()) {
                track.memory.shouldNotBeNull()
                track.lastReviewAt.shouldNotBeNull() shouldBeLessThan now + 1
                track.dueAt.shouldNotBeNull() shouldBeLessThan now + 200 * 365 * DAY
            }
        }

    @Test
    fun `a review from the future counts as one from today`() =
        runBlocking<Unit> {
            val future = 4_070_908_800_000L // 2099
            import(
                word("a", "leise", "quiet", reviews = mapOf(0 to listOf(START to 3, START + 2 * DAY to 3, future to 3, future + DAY to 3))),
            )
            val track = item("a").tracks().first()
            val today = track.lastReviewAt.shouldNotBeNull()
            val days = (today - START - 2 * DAY).toFloat() / DAY
            val expected = fsrs.replay(listOf(PastReview(3, 0f), PastReview(3, 2f), PastReview(3, days), PastReview(3, 0f)))
            track.s90 shouldBe (expected.s90 plusOrMinus expected.s90 / 1000)
            track.startedAt.shouldNotBeNull() shouldBeLessThan START + 600_000
        }

    @Test
    fun `history that comes later is taken only for what was never studied`() =
        runBlocking<Unit> {
            import(word("a", "leise", "quiet"), word("b", "laut", "loud"))
            val studied = item("b").tracks().first()
            dao.recordAnswer(Review(trackId = studied.id, at = 5, rating = Rating.GOOD, durationMs = 1, sessionId = 1), studied.studied())

            val history = mapOf(0 to listOf(START to 3))
            import(
                word("a", "leise", "quiet", reviews = history),
                word(
                    "b",
                    "laut",
                    "loud",
                    reviews =
                        history.mapValues {
                            listOf(START + 1 to 3)
                        },
                ),
            ) shouldBe
                ImportSummary(0, 1, 0)
            item("a").tracks().first().lastReviewAt shouldBe START
            item("b").tracks().first() shouldBe studied.studied()
            (item("a").tracks() + item("b").tracks()).map { it.imported } shouldBe listOf(true, false, false, false)
        }

    private fun Track.studied() =
        fsrs.next(null, 0f, Rating.GOOD).let {
            copy(memory = it.memory, s90 = it.s90, lastReviewAt = 5, dueAt = 9, startedAt = 5)
        }

    @Test
    fun `importing again updates the text, never the progress, and deletes nothing`() =
        runBlocking<Unit> {
            val notes = german.dropLast(1)
            import(*notes.toTypedArray())
            val tracks = item("g1").tracks()
            val studied = tracks.first().studied()
            dao.recordAnswer(Review(trackId = studied.id, at = 5, rating = Rating.GOOD, durationMs = 1, sessionId = 1), studied)
            val position = item("g1").position

            // The plural is gone, g9 gets one, and g2 is missing.
            val changed =
                listOf(word("g1", "Garten", "garden, yard", "der")) + notes.drop(2).dropLast(1) +
                    word("g9", "schnell", "fast", plural = "schnelle")
            import(*changed.toTypedArray()) shouldBe ImportSummary(0, 2, 0)

            item("g1").run {
                back shouldBe "garden, yard"
                this.position shouldBe position
                extras.map { it.name } shouldBe listOf("Article")
                tracks() shouldContainExactlyInAnyOrder tracks.drop(1) + studied
            }
            dao.reviews(studied.id) shouldHaveSize 1
            kinds("g9") shouldContainExactlyInAnyOrder
                listOf(TrackKind.UNDERSTAND to "", TrackKind.RECALL to "", TrackKind.FIELD to "Plural")
            item("g2").tracks() shouldHaveSize 4
        }

    private val sound = ByteArray(200_000) { (it % 251).toByte() }

    private fun withSounds(damaged: String? = null) =
        deckFile(
            (
                List(1200) { word("new$it", "word$it", "meaning$it") } + word("x", "leise", "quiet", sound = "[sound:x.mp3]") +
                    word("y", "laut", "loud", sound = "[sound:y.mp3]")
            ).asSequence(),
            media = mapOf("x.mp3" to sound, "y.mp3" to sound.reversedArray(), "../unused.mp3" to ByteArray(5)),
            damaged = damaged,
        )

    /** Imports a word with a sound that later files have too. */
    private suspend fun importFirst() =
        import(
            deckFile(
                sequenceOf(word("old", "rojo", "red", sound = "[sound:o.mp3]")),
                media =
                    mapOf("o.mp3" to sound),
            ),
        )

    @Test
    fun `a damaged sound leaves everything as it was`() =
        runBlocking<Unit> {
            importFirst()
            val before = everything()
            mediaFiles() shouldHaveSize 1
            shouldThrow<BadDeckFile> { import(withSounds(damaged = "y.mp3")) }
            everything() shouldBe before
            import(withSounds()) shouldBe ImportSummary(1202, 0, 0)
            mediaFiles() shouldHaveSize 2
        }

    @Test
    fun `a failure while the media move into place leaves everything as it was`() =
        runBlocking<Unit> {
            importFirst()
            val sounds = List(8) { ByteArray(100) { byte -> (it + byte).toByte() } }
            val hash = MessageDigest.getInstance("SHA-256").digest(sounds[5]).toHexString()
            File(mediaDir, "$hash/in the way").mkdirs()
            val before = everything()
            val notes = sounds.indices.map { word("s$it", "word$it", "meaning", sound = "[sound:$it.mp3]") }
            val file = deckFile(notes.asSequence(), media = sounds.withIndex().associate { (at, sound) -> "$at.mp3" to sound })
            shouldThrow<IOException> { import(file) }
            everything() shouldBe before
        }

    @Test
    fun `reading can be stopped before the first note`() {
        AnkiPackage.open(deckFile(german.asSequence()), File(temp.root, "work")).use { pkg ->
            shouldThrow<CancellationException> { pkg.notes(emptySet()) { throw CancellationException() }.count() }
        }
    }

    @Test
    fun `cancelling at any moment leaves everything as it was`() =
        runBlocking<Unit> {
            importFirst()
            val before = everything()
            val file = withSounds()
            for (moment in listOf(0f, 0.1f, 0.5f, 0.85f, 0.97f)) {
                val import =
                    async {
                        val context = this
                        import(file) { if (it >= moment) context.cancel() }
                    }
                shouldThrow<CancellationException> { import.await() }
                everything() shouldBe before
            }
            // Too late: everything is there, and stays.
            shouldThrow<CancellationException> { async { import(file) { if (it == 1f) cancel() } }.await() }
            items() shouldHaveSize 1203
            mediaFiles() shouldHaveSize 2
        }

    /** Whoever asks it for the job, as a check for cancelling does, first gets [look] called. */
    private class Watching(
        private val job: Job,
        private val look: () -> Unit,
    ) : CoroutineContext {
        override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>): E? {
            if (key === Job) look()
            return job[key]
        }

        override fun <R> fold(
            initial: R,
            operation: (R, CoroutineContext.Element) -> R,
        ): R = job.fold(initial, operation)

        override fun minusKey(key: CoroutineContext.Key<*>) = job.minusKey(key)
    }

    @Test
    fun `cancelling while the media move into place leaves everything as it was`() =
        runBlocking<Unit> {
            importFirst()
            val before = everything()
            val file =
                deckFile(
                    (0..9).asSequence().map { word("s$it", "word$it", "meaning", sound = "[sound:$it.mp3]") },
                    media = (0..9).associate { "$it.mp3" to ByteArray(100) { byte -> (it + byte).toByte() } },
                )
            var placed = 0
            val job = Job()
            val watching =
                Watching(job) {
                    placed = maxOf(placed, mediaDir.listFiles { it.isFile }.orEmpty().size - 1)
                    if (placed == 3) job.cancel()
                }
            val result = CompletableDeferred<Result<ImportSummary>>()
            suspend { import(file) }.startCoroutine(Continuation(watching) { result.complete(it) })
            shouldThrow<CancellationException> { result.await().getOrThrow() }
            placed shouldBe 3
            everything() shouldBe before
        }

    @Test
    fun `two imports at once don't disturb each other`() =
        runBlocking<Unit> {
            fun file(name: String) =
                deckFile(
                    List(300) { word("$name$it", "$name$it", "meaning", sound = "[sound:$it.mp3]") }.asSequence(),
                    media = List(300) { "$it.mp3" to "$name$it".toByteArray() }.toMap(),
                )

            val files = listOf("one", "two", "one").map { it to file(it) }
            val summaries =
                files.map { (name, file) -> async(Dispatchers.IO) { import(file, DeckChoice(name, setOf(1), null)) } }.awaitAll()
            summaries.map { it.added }.sorted() shouldBe listOf(0, 300, 300)
            items() shouldHaveSize 600
            mediaFiles().map { it.first } shouldBe items().mapNotNull { it.audio }.sorted()
        }

    @Test
    fun `answers given during an import are kept`() =
        runBlocking<Unit> {
            importFirst()
            val scope = this
            val answers = mutableListOf<Job>()
            val track = item("old").tracks().first()
            var isAsked = false

            suspend fun answer(at: Long) =
                dao.recordAnswer(
                    Review(trackId = track.id, at = at, rating = Rating.GOOD, durationMs = 1, sessionId = 1),
                    track.studied().copy(lastReviewAt = at),
                )
            val notes = List(1200) { word("new$it", "word$it", "meaning$it") } + word("old", "rojo", "red, ruddy")
            import(deckFile(notes.asSequence())) { progress ->
                // Before the writing starts, an answer doesn't have to wait.
                if (progress in 0.4f..0.7f && !isAsked) {
                    isAsked = true
                    runBlocking { withTimeout(10.seconds) { answer(1) } }
                }
                if (progress in 0.85f..0.99f && answers.isEmpty()) answers += scope.launch(Dispatchers.IO) { answer(2) }
            } shouldBe ImportSummary(1200, 1, 0)
            answers.single().join()
            dao.reviews(track.id).map { it.at } shouldBe listOf(1L, 2L)
            item("old").tracks().first() shouldBe track.studied().copy(lastReviewAt = 2)
            item("old").back shouldBe "red, ruddy"
        }

    @Test
    fun `a full phone is not a damaged file`() =
        runBlocking<Unit> {
            importFirst()
            val before = everything()
            val small =
                object : File(mediaDir.path) {
                    override fun getUsableSpace() = (32L shl 20) + 300_000
                }
            val large = withSounds()
            shouldThrow<NotEnoughSpace> {
                import(
                    deckFile(
                        sequenceOf(
                            word("x", "leise", "quiet", sound = "[sound:x.mp3]"),
                            word("y", "laut", "loud", sound = "[sound:y.mp3]"),
                        ),
                        media = mapOf("x.mp3" to sound.map { (it + 1).toByte() }.toByteArray(), "y.mp3" to sound.reversedArray()),
                    ),
                    importer = DeckImporter(db, fsrs, small),
                )
            }
            everything() shouldBe before

            val database = db.openHelper.writableDatabase
            database.setMaximumSize(database.pageSize * 40)
            shouldThrow<NotEnoughSpace> { import(large) }
            everything() shouldBe before
            database.setMaximumSize(1L shl 30)
            import(large) shouldBe ImportSummary(1202, 0, 0)
        }

    @Test
    fun `leftovers of a killed import are cleared, and nothing else`() =
        runBlocking<Unit> {
            importFirst()
            val used = item("old").audio.shouldNotBeNull()
            File(mediaDir, "staging").mkdirs()
            File(mediaDir, "staging/copy").writeText("half")
            File(mediaDir, "0".repeat(64)).writeText("never used")
            File(mediaDir, "readme").writeText("not ours")
            DeckImporter(db, fsrs, mediaDir).importMarkdown("Cards", "Q: 1 + 1\nA: 2", null)
            mediaDir.list().orEmpty().toList() shouldContainExactlyInAnyOrder listOf(used, "readme")
        }

    @Test
    fun `Markdown cards arrive once`() =
        runBlocking<Unit> {
            val importer = DeckImporter(db, fsrs, mediaDir)
            val text = "Q: 2 + 2\nA: 4\n---\nC: Yo [soy] alto.\n---\nQ: no answer"
            importer.importMarkdown("Cards", text, "es") shouldBe ImportSummary(2, 0, 1)
            items().map { it.kind } shouldContainExactly listOf(ItemKind.PLAIN, ItemKind.GAP)
            items().flatMap { it.tracks() }.map { it.kind to (it.queuedAt != null) } shouldBe
                listOf(TrackKind.PLAIN to true, TrackKind.GAP to true)
            importer.importMarkdown("Cards", text, "es") shouldBe ImportSummary(0, 0, 1)
            shouldThrow<BadDeckFile> { importer.importMarkdown("Cards", "ä".repeat(600_000), null) }
        }

    @Test
    fun `counts notes that give nothing`() =
        runBlocking<Unit> {
            import(word("a", "leise", "quiet"), word("b", "laut", "loud"), word("c", "rot", "")) shouldBe ImportSummary(2, 0, 1)
        }

    @Test
    fun `20,000 notes take little time and memory`() =
        runBlocking<Unit> {
            val filler = "Lorem ipsum dolor sit amet. ".repeat(100)
            val file =
                deckFile(
                    generateSequence(0) { it + 1 }.take(20_000).map {
                        val number = it % 19_000
                        word(
                            "n$it",
                            "wort$number",
                            "meaning $number",
                            "der",
                            "x$it",
                            "Ich sehe den wort$number.<br>I see it.",
                            note = "$filler$it",
                        )
                    },
                )
            val progress = mutableListOf<Float>()
            measureTime { import(file) { progress += it } shouldBe ImportSummary(19_000, 0, 0) } shouldBeLessThan 60.seconds
            progress.shouldNotBeEmpty()
            progress.shouldBeSorted()
            progress.last() shouldBe 1f
        }
}

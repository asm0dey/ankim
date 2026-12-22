package io.github.asm0dey.ankim.importer

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdOutputStreamNoFinalizer
import io.github.asm0dey.ankim.fsrs.PastReview
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class AnkiPackageTest {
    @get:Rule
    val temp = TemporaryFolder()
    private val workDir by lazy { temp.newFolder("work") }

    private fun fixture(name: String) =
        File(temp.root, name).also { file ->
            javaClass.getResourceAsStream("/decks/$name")!!.use { file.writeBytes(it.readBytes()) }
        }

    private fun <T> read(
        file: File,
        block: (AnkiPackage) -> T,
    ): T = AnkiPackage.open(file, workDir).use(block)

    private fun inBothFormats(block: (AnkiPackage) -> Unit) =
        listOf("legacy.apkg", "current.apkg").forEach { withClue(it) { read(fixture(it), block) } }

    private fun entries(file: File): Map<String, ByteArray> =
        ZipFile(file).use { zip ->
            zip.entries().asSequence().associate { it.name to zip.getInputStream(it).readBytes() }
        }

    private fun zipOf(entries: Map<String, ByteArray>) = zipOfStreams(entries.mapValues { it.value.inputStream() })

    private fun zipOfStreams(entries: Map<String, InputStream>) =
        File(temp.root, "made.apkg").also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, content) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    content.use { it.copyTo(zip) }
                }
            }
        }

    /** The legacy fixture after [change] to its database. */
    private fun changedDatabase(change: (SQLiteDatabase) -> Unit): File {
        val entries = entries(fixture("legacy.apkg"))
        val database = changed(entries.getValue("collection.anki21"), change)
        return zipOfStreams(entries.mapValues { it.value.inputStream() } + ("collection.anki21" to database.inputStream()))
    }

    /** The current fixture after [change] to its database. */
    private fun changedCurrentDatabase(change: (SQLiteDatabase) -> Unit): File {
        val entries = entries(fixture("current.apkg"))
        val database = Zstd.decompress(entries.getValue("collection.anki21b"), 1 shl 20)
        return zipOf(entries + ("collection.anki21b" to Zstd.compress(changed(database, change).readBytes())))
    }

    private fun changed(
        database: ByteArray,
        change: (SQLiteDatabase) -> Unit,
    ): File {
        val file = temp.newFile().apply { writeBytes(database) }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(change)
        return file
    }

    /** Lets every column of [table] hold anything, any number of times. */
    private fun SQLiteDatabase.dropConstraints(table: String) {
        execSQL("CREATE TABLE loose AS SELECT * FROM $table")
        execSQL("DROP TABLE $table")
        execSQL("ALTER TABLE loose RENAME TO $table")
    }

    private fun AnkiPackage.allNotes() = notes(decks.map { it.id }.toSet()).toList()

    private fun reasonFor(file: File): String = shouldThrow<BadDeckFile> { read(file) { it.allNotes() } }.reason

    private fun openFiles() =
        File("/proc/self/fd")
            .listFiles()
            .orEmpty()
            .map { it.canonicalPath }
            .filter { it.startsWith(temp.root.canonicalPath) }

    @Test
    fun `finds the decks with their note counts`() =
        inBothFormats { pkg ->
            pkg.decks.map { it.name to it.noteCount } shouldContainExactlyInAnyOrder
                listOf("Default" to 0, "German" to 0, "German::Nouns" to 3, "Maths" to 1)
        }

    @Test
    fun `finds fields and templates and marks the cloze type`() =
        inBothFormats { pkg ->
            val reversed = pkg.noteTypes.single { it.name == "Basic (and reversed card)" }
            reversed.fields shouldBe listOf("Front", "Back")
            reversed.templates shouldBe
                listOf(
                    AnkiTemplate(0, "{{Front}}", "{{FrontSide}}\n\n<hr id=answer>\n\n{{Back}}"),
                    AnkiTemplate(1, "{{Back}}", "{{FrontSide}}\n\n<hr id=answer>\n\n{{Front}}"),
                )
            pkg.noteTypes.filter { it.isCloze }.map { it.name } shouldBe listOf("Cloze")
        }

    @Test
    fun `reads a note with both cards and their histories`() =
        inBothFormats { pkg ->
            val nouns = pkg.decks.single { it.name == "German::Nouns" }.id
            val hund = pkg.notes(setOf(nouns)).first()
            hund.fields shouldBe listOf("<b>der Hund</b>&nbsp;[sound:hund.mp3]", "dog")
            hund.noteTypeId shouldBe pkg.noteTypes.single { it.name == "Basic (and reversed card)" }.id
            hund.cards shouldBe
                listOf(
                    AnkiCard(
                        ord = 0,
                        deckId = nouns,
                        history = listOf(PastReview(3, 0f), PastReview(1, 2f), PastReview(4, 0.5f)),
                        lastReviewAt = 1_750_216_000_000,
                    ),
                    AnkiCard(1, nouns, listOf(PastReview(2, 0f)), 1_750_086_400_000),
                )
        }

    @Test
    fun `reads only the notes of the chosen decks`() =
        inBothFormats { pkg ->
            val maths = pkg.decks.single { it.name == "Maths" }.id
            val note = pkg.notes(setOf(maths)).single()
            note.fields shouldBe listOf("7 × 8", "56")
            note.cards shouldBe listOf(AnkiCard(0, maths, emptyList(), null))
            pkg.notes(emptySet()).toList().shouldBeEmpty()
            pkg.allNotes().map { it.guid }.distinct() shouldHaveSize 4
        }

    @Test
    fun `opens media by name only`() =
        inBothFormats { pkg ->
            pkg.openMedia("hund.mp3").shouldNotBeNull().use { it.readBytes() } shouldBe "woof ".repeat(100).toByteArray()
            pkg.openMedia("0") shouldBe null
            pkg.openMedia("../hund.mp3") shouldBe null
        }

    @Test
    fun `opens a whole collection`() =
        read(fixture("collection.colpkg")) { pkg ->
            pkg.allNotes() shouldHaveSize 4
            pkg.openMedia("hund.mp3").shouldNotBeNull().close()
        }

    @Test
    fun `falls back to the oldest database`() {
        val old = entries(fixture("legacy.apkg"))
        val file = zipOf(mapOf("collection.anki2" to old.getValue("collection.anki21"), "media" to old.getValue("media")))
        read(file) { it.allNotes() shouldHaveSize 4 }
    }

    @Test
    fun `a card in a filtered deck belongs to its home deck`() {
        val file =
            changedDatabase { db ->
                db.execSQL("UPDATE cards SET odid = did, did = 1 WHERE nid = (SELECT max(id) FROM notes)")
            }
        read(file) { pkg ->
            val maths = pkg.decks.single { it.name == "Maths" }
            maths.noteCount shouldBe 1
            pkg
                .notes(setOf(maths.id))
                .single()
                .cards
                .single()
                .deckId shouldBe maths.id
        }
    }

    @Test
    fun `reads every note of a long deck, once and in order`() {
        val file =
            changedDatabase { db ->
                db.execSQL(
                    """
                    WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 1201)
                    INSERT INTO notes SELECT i, 'made' || i, mid, mod, usn, tags, 'word ' || i || x'1f' || 'meaning', 0, 0, 0, ''
                    FROM n, (SELECT * FROM notes LIMIT 1)
                    """,
                )
                db.execSQL(
                    """
                    INSERT INTO cards SELECT n.id, n.id, did, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, ''
                    FROM notes n, (SELECT did FROM cards LIMIT 1) WHERE n.id < 2000
                    """,
                )
                // Longer than the 2 MB that Android's cursor holds.
                db.execSQL("UPDATE notes SET flds = ? WHERE id = 700", arrayOf("ä".repeat(1_500_000) + "\u001fend"))
            }
        read(file) { pkg ->
            val notes = pkg.allNotes()
            notes.take(1201).map { it.guid } shouldBe (1..1201).map { "made$it" }
            notes shouldHaveSize 1205
            notes[0].fields shouldBe listOf("word 1", "meaning")
            notes[699].fields.map { it.length } shouldBe listOf(1_500_000, 3)
        }
    }

    @Test
    fun `a note with too few fields gets empty ones`() {
        val file = changedDatabase { it.execSQL("UPDATE notes SET flds = 'alone'") }
        read(file) { pkg -> pkg.allNotes().map { it.fields }.distinct() shouldBe listOf(listOf("alone", "")) }
    }

    @Test
    fun `says why a file is no good`() {
        val good = fixture("current.apkg")
        val entries = entries(good)

        reasonFor(File(temp.root, "notes.txt").apply { writeText("der Hund, dog") }) shouldContain "isn't an Anki deck"
        reasonFor(File(temp.root, "empty.apkg").apply { writeText("") }) shouldContain "isn't an Anki deck"
        reasonFor(File(temp.root, "missing.apkg")) shouldContain "damaged"
        val truncated = File(temp.root, "half.apkg").apply { writeBytes(good.readBytes().let { it.copyOf(it.size / 2) }) }
        reasonFor(truncated) shouldContain "damaged"
        reasonFor(zipOf(mapOf("holiday.jpg" to ByteArray(9)))) shouldContain "no Anki deck"
        reasonFor(zipOf(entries - "collection.anki21b")) shouldContain "no Anki deck"
        reasonFor(zipOf(entries + ("meta" to byteArrayOf(8, 4)))) shouldContain "newer version"
        reasonFor(zipOf(entries + ("collection.anki21b" to Zstd.compress("not a database".toByteArray())))) shouldContain "damaged"

        workDir.list()!!.toList().shouldBeEmpty()
        openFiles().shouldBeEmpty()
    }

    @Test
    fun `leaves nothing behind, even when reading stops halfway`() {
        val pkg = AnkiPackage.open(fixture("current.apkg"), workDir)
        pkg.notes(pkg.decks.map { it.id }.toSet()).first()
        pkg.openMedia("hund.mp3").shouldNotBeNull().read()
        // Proves that openFiles() sees what it should.
        openFiles().shouldNotBeEmpty()
        pkg.close()
        workDir.list()!!.toList().shouldBeEmpty()
        openFiles().shouldBeEmpty()
    }

    @Test
    fun `stops unpacking what is far too large`() {
        val entries = entries(fixture("current.apkg"))
        val zeros =
            ByteArrayOutputStream()
                .also { out ->
                    ZstdOutputStreamNoFinalizer(out).use { zstd -> repeat(600) { zstd.write(ByteArray(1 shl 20)) } }
                }.toByteArray()

        reasonFor(zipOf(entries + ("collection.anki21b" to zeros))) shouldContain "too large"
        reasonFor(zipOf(entries + ("media" to zeros))) shouldContain "too large"
        workDir.list()!!.toList().shouldBeEmpty()
        read(zipOf(entries + ("0" to zeros))) { pkg ->
            val copy = shouldThrow<BadDeckFile> { pkg.openMedia("hund.mp3")!!.use { it.copyTo(OutputStream.nullOutputStream()) } }
            copy.reason shouldContain "too large"
        }
    }

    @Test
    fun `refuses a table that is really a query`() {
        val file =
            changedDatabase { db ->
                db.execSQL("DROP TABLE revlog")
                db.execSQL(
                    """
                    CREATE VIEW revlog AS WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n)
                    SELECT i AS id, (SELECT min(id) FROM cards) AS cid, 1 AS ease, 1 AS type FROM n
                    """,
                )
            }
        reasonFor(file) shouldContain "damaged"
    }

    @Test
    fun `refuses note ids that are not whole numbers, instead of reading them forever`() {
        for (id in listOf("'abc'", "0.5")) {
            val file =
                changedDatabase { db ->
                    db.dropConstraints("notes")
                    // Alone and with a card, so that reading it again and again would give endless notes.
                    db.execSQL("DELETE FROM notes WHERE id > (SELECT min(id) FROM notes)")
                    db.execSQL("UPDATE notes SET id = $id")
                    db.execSQL("UPDATE cards SET nid = 0")
                }
            withClue(id) {
                val reason =
                    shouldThrow<BadDeckFile> {
                        read(file) { pkg -> pkg.notes(pkg.decks.map { it.id }.toSet()).take(1000).toList() }
                    }.reason
                reason shouldContain "damaged"
            }
        }
    }

    @Test
    fun `refuses review times that are not whole numbers`() {
        val file =
            changedDatabase { db ->
                db.dropConstraints("revlog")
                db.execSQL("UPDATE revlog SET id = 'abc' WHERE id = (SELECT max(id) FROM revlog WHERE ease > 0)")
            }
        reasonFor(file) shouldContain "damaged"
    }

    @Test
    fun `sorts reviews by time and accepts two at the same time`() {
        val day = 86_400_000L
        val file =
            changedDatabase { db ->
                db.dropConstraints("revlog")
                db.execSQL("DELETE FROM revlog")
                for ((at, ease) in listOf(5 * day to 4, 2 * day to 3, 1 * day to 1, 2 * day to 3)) {
                    db.execSQL("INSERT INTO revlog SELECT $at, min(id), 0, $ease, 1, 1, 0, 0, 1 FROM cards")
                }
            }
        val card = read(file) { it.allNotes() }.first().cards.first()
        card.history shouldBe listOf(PastReview(1, 0f), PastReview(3, 1f), PastReview(3, 0f), PastReview(4, 3f))
        card.lastReviewAt shouldBe 5 * day
    }

    @Test
    fun `small files cannot fill the memory`() {
        val separators =
            changedDatabase { it.execSQL("UPDATE notes SET flds = replace(hex(zeroblob(7500000)), '0', x'1f')") }
        reasonFor(separators) shouldContain "damaged"

        val longGuids =
            changedDatabase { db ->
                db.execSQL(
                    """
                    WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 400)
                    INSERT INTO notes SELECT i, hex(zeroblob(500000)), mid, mod, usn, tags, 'a', 0, 0, 0, ''
                    FROM n, (SELECT * FROM notes LIMIT 1)
                    """,
                )
            }
        reasonFor(longGuids) shouldContain "damaged"

        val hiddenNames =
            changedCurrentDatabase { db ->
                db.execSQL("DROP INDEX idx_decks_name")
                db.execSQL(
                    """
                    WITH RECURSIVE n(i) AS (SELECT 10 UNION ALL SELECT i + 1 FROM n WHERE i < 30)
                    INSERT INTO decks SELECT i, 'a' || char(0) || hex(zeroblob(250000)), 0, 0, x'', x'' FROM n
                    """,
                )
            }
        reasonFor(hiddenNames) shouldContain "too large"

        val template = """{"qfmt":"","afmt":""}"""
        val templates = "[" + "$template,".repeat(600_000) + template + "]"
        val manyTemplates =
            changedDatabase { db ->
                db.execSQL("UPDATE col SET models = ?", arrayOf("""{"1":{"name":"a","flds":[],"tmpls":$templates}}"""))
            }
        reasonFor(manyTemplates) shouldContain "too large"

        val names = (1..300_000).joinToString(",", "{", "}") { "\"$it\":\"$it\"" }
        val manyNames = zipOf(entries(fixture("legacy.apkg")) + ("media" to names.toByteArray()))
        read(manyNames) { it.openMedia("7") shouldBe null }
    }

    @Test
    fun `refuses columns that SQLite computes`() {
        // SQLite takes the byte order mark for a space.
        for (space in listOf("", " \uFEFF", "/**/")) {
            val file =
                changedDatabase { db ->
                    db.execSQL("DROP TABLE revlog")
                    db.execSQL("CREATE TABLE revlog (id, cid, type, ease AS$space(length(hex(zeroblob(400000000)))))")
                    db.execSQL("INSERT INTO revlog SELECT 1, id, 1 FROM cards")
                }
            withClue("AS$space(") { reasonFor(file) shouldContain "damaged" }
        }
    }

    /** What an Android without computed columns makes of a file that has them. */
    @Test
    fun `refuses a schema that SQLite cannot parse`() {
        val file =
            changedDatabase { db ->
                db.execSQL("PRAGMA writable_schema = ON")
                db.execSQL("UPDATE sqlite_master SET sql = 'CREATE TABLE revlog (id, ease FUTURE (1) (2))' WHERE name = 'revlog'")
            }
        reasonFor(file) shouldContain "damaged"
    }

    @Test
    fun `refuses a note type with too many fields`() {
        fun withFields(count: Int) =
            changedDatabase { db ->
                val fields = List(count) { """{"name":"f$it"}""" }
                db.execSQL("UPDATE col SET models = ?", arrayOf("""{"1":{"name":"a","flds":$fields,"tmpls":[]}}"""))
            }
        read(withFields(1000)) { it.noteTypes.single().fields shouldHaveSize 1000 }
        reasonFor(withFields(1001)) shouldContain "too large"
    }

    @Test
    fun `reads many note types and templates without searching for each`() {
        val file =
            changedCurrentDatabase { db ->
                listOf("notetypes", "templates").forEach { db.execSQL("DROP TABLE $it") }
                db.execSQL("CREATE TABLE notetypes (id, name, mtime_secs, usn, config)")
                db.execSQL("CREATE TABLE templates (ntid, ord, name, mtime_secs, usn, config)")
                val numbers = "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 50000)"
                db.execSQL("$numbers INSERT INTO notetypes SELECT i, 'a', 0, 0, x'0801' FROM n")
                db.execSQL("$numbers INSERT INTO templates SELECT i, 0, 'a', 0, 0, x'0a0171' FROM n")
            }
        val start = System.nanoTime()
        read(file) { pkg ->
            pkg.noteTypes.single { it.id == 50_000L } shouldBe
                AnkiNoteType(50_000, "a", true, emptyList(), listOf(AnkiTemplate(0, "q", "")))
        }
        (System.nanoTime() - start) / 1_000_000_000 shouldBeLessThan 10
    }

    @Test
    fun `reads settings of note types and templates longer than Android's cursor holds`() {
        val length = 3_000_000
        // Protobuf: the field's tag, the length in groups of 7 bits, the text.
        val text = byteArrayOf(0xc0.toByte(), 0x8d.toByte(), 0xb7.toByte(), 1) + ByteArray(length) { 'x'.code.toByte() }
        val file =
            changedCurrentDatabase { db ->
                db.execSQL(
                    "UPDATE notetypes SET config = ? WHERE id = (SELECT min(id) FROM notetypes)",
                    arrayOf(byteArrayOf(8, 1, 0x1a) + text),
                )
                db.execSQL(
                    "UPDATE templates SET config = ? WHERE ntid = (SELECT min(id) FROM notetypes)",
                    arrayOf(byteArrayOf(0x0a) + text),
                )
            }
        read(file) { pkg ->
            val type = pkg.noteTypes.minBy { it.id }
            type.isCloze shouldBe true
            type.templates.map { it.question.length }.distinct() shouldBe listOf(length)
        }
    }

    @Test
    fun `random damage never causes anything but BadDeckFile`() {
        val random = Random(5)
        for (name in listOf("legacy.apkg", "current.apkg")) {
            val whole = fixture(name).readBytes()
            val entries = entries(fixture(name))
            // Damage to the unpacked database too: compression would hide most of it from SQLite.
            val database =
                entries["collection.anki21b"]?.let { Zstd.decompress(it, 1 shl 20) } ?: entries.getValue("collection.anki21")
            repeat(150) { round ->
                val bad =
                    when (round % 3) {
                        0 -> {
                            File(temp.root, "bad.apkg").apply { writeBytes(whole.damaged(random)) }
                        }

                        1 -> {
                            val entry = entries.keys.filter { it != "collection.anki2" }.random(random)
                            zipOf(entries + (entry to entries.getValue(entry).damaged(random)))
                        }

                        else -> {
                            val bytes = database.damaged(random)
                            zipOf(
                                if ("collection.anki21b" in entries) {
                                    entries + ("collection.anki21b" to Zstd.compress(bytes))
                                } else {
                                    entries + ("collection.anki21" to bytes)
                                },
                            )
                        }
                    }
                withClue("$name, round $round") {
                    try {
                        read(bad) { pkg ->
                            pkg.allNotes()
                            pkg.openMedia("hund.mp3")?.use { it.readBytes() }
                        }
                    } catch (_: BadDeckFile) {
                    }
                    workDir.list()!!.toList().shouldBeEmpty()
                    openFiles().shouldBeEmpty()
                }
            }
        }
    }

    private fun ByteArray.damaged(random: Random) =
        copyOf().also { bytes -> repeat(random.nextInt(1, 40)) { bytes[random.nextInt(size)] = random.nextInt().toByte() } }
}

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
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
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

    private fun zipOf(entries: Map<String, ByteArray>) =
        File(temp.root, "made.apkg").also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                }
            }
        }

    /** The legacy fixture after [change] to its database. */
    private fun changedDatabase(change: (SQLiteDatabase) -> Unit): File {
        val entries = entries(fixture("legacy.apkg"))
        val file = temp.newFile().apply { writeBytes(entries.getValue("collection.anki21")) }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(change)
        return zipOf(entries + ("collection.anki21" to file.readBytes()))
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

@file:OptIn(ExperimentalSerializationApi::class)

package io.github.asm0dey.ankim.importer

import android.annotation.SuppressLint
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import com.github.luben.zstd.ZstdInputStreamNoFinalizer
import io.github.asm0dey.ankim.fsrs.PastReview
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.coroutines.cancellation.CancellationException

/** [reason] is a sentence to show to the user. */
class BadDeckFile(
    val reason: String,
) : Exception(reason)

/** [name] has `::` between levels, as in "Languages::Words". [noteCount] leaves out the notes of subdecks. */
data class AnkiDeck(
    val id: Long,
    val name: String,
    val noteCount: Int,
)

data class AnkiNoteType(
    val id: Long,
    val name: String,
    val isCloze: Boolean,
    val fields: List<String>,
    val templates: List<AnkiTemplate>,
)

data class AnkiTemplate(
    val ord: Int,
    val question: String,
    val answer: String,
)

/** The type [noteTypeId] always exists, and [fields] has at least as many entries as that type. */
data class AnkiNote(
    val guid: String,
    val noteTypeId: Long,
    val fields: List<String>,
    val cards: List<AnkiCard>,
)

/** [lastReviewAt] is in epoch milliseconds, null for a card without reviews. */
data class AnkiCard(
    val ord: Int,
    val deckId: Long,
    val history: List<PastReview>,
    val lastReviewAt: Long?,
)

/**
 * An `.apkg` or `.colpkg` file. The file is untrusted: whatever is wrong with it surfaces as [BadDeckFile], from
 * [open], from [notes] and from reading the stream of [openMedia]. [open] throws [NotEnoughSpace] when the phone is full.
 */
class AnkiPackage private constructor(
    private val zip: ZipFile,
    private val directory: File,
    private val database: SQLiteDatabase,
    private val isCurrent: Boolean,
    /** Media name to zip entry name. */
    private val media: Map<String, String>,
    val decks: List<AnkiDeck>,
    val noteTypes: List<AnkiNoteType>,
) : Closeable {
    /**
     * Notes with a card in one of these decks, oldest first, each with only its cards in these decks. [onPage] is called
     * now and then, also while there are no such notes, and can stop the reading with an exception.
     */
    fun notes(
        deckIds: Set<Long>,
        onPage: () -> Unit = {},
    ): Sequence<AnkiNote> =
        sequence {
            val fieldCounts = noteTypes.associate { it.id to it.fields.size }
            var after = Long.MIN_VALUE
            while (true) {
                onPage()
                // No cursor stays open while the caller works: one who stops halfway would never close it.
                val page = readable { database.notePage(after) }
                if (page.isEmpty()) break
                val cards = readable { database.cards(page.first().id, page.last().id, deckIds) }
                for (row in page) {
                    val noteCards = cards[row.id] ?: continue
                    val fieldCount = fieldCounts[row.typeId] ?: throw BadDeckFile(DAMAGED)
                    if (row.fields.count { it == LEVEL } > fieldCount + MAX_EXTRA_FIELDS) throw BadDeckFile(DAMAGED)
                    val fields = row.fields.split(LEVEL)
                    yield(AnkiNote(row.guid, row.typeId, fields + List(maxOf(0, fieldCount - fields.size)) { "" }, noteCards))
                }
                after = page.last().id
            }
        }

    fun hasMedia(name: String): Boolean = name in media

    /** Null when the file has no media called [name]. */
    fun openMedia(name: String): InputStream? =
        media[name]?.let { zip.unpack(it, isCurrent, MAX_MEDIA) { BadDeckFile("A picture or sound in this deck is too large: $name") } }

    override fun close() {
        try {
            zip.use { database.close() }
        } finally {
            directory.deleteRecursively()
        }
    }

    companion object {
        /**
         * Unpacks into a new directory inside [workDir], which [close] removes. [check] is called often meanwhile, and can
         * stop it with a [CancellationException].
         */
        fun open(
            file: File,
            workDir: File,
            check: () -> Unit = {},
        ): AnkiPackage =
            readable {
                val isZip = file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }
                if (!isZip) throw BadDeckFile("This isn't an Anki deck file.")
                val opened = ArrayDeque<Closeable>()
                try {
                    val zip = ZipFile(file).also(opened::addFirst)
                    workDir.mkdirs()
                    val directory = Files.createTempDirectory(workDir.toPath(), "anki").toFile()
                    opened.addFirst { directory.deleteRecursively() }

                    val version = zip.version()
                    val isCurrent = version == CURRENT
                    val database = zip.openDatabase(isCurrent, directory, check).also(opened::addFirst)
                    val hasTables = database.checkTables()
                    val noteTypes = if (hasTables) database.noteTypes() else database.oldNoteTypes()
                    if (noteTypes.any { type ->
                            type.fields.size > MAX_FIELDS || type.fields.any { it.length > MAX_FIELD_NAME }
                        }
                    ) {
                        throw BadDeckFile(TOO_LARGE)
                    }
                    AnkiPackage(
                        zip,
                        directory,
                        database,
                        isCurrent,
                        zip.media(isCurrent),
                        database.decks(if (hasTables) database.deckNames() else database.oldDeckNames()),
                        noteTypes,
                    )
                } catch (e: Throwable) {
                    opened.forEach(Closeable::close)
                    throw e
                }
            }
    }
}

internal const val DAMAGED = "This deck file is damaged or incomplete. Try to download or export it again."
internal const val TOO_LARGE = "This deck is too large."

/** What Anki writes between deck levels and between fields. */
private const val LEVEL = '\u001f'

/** The version that introduced `collection.anki21b` and zstd. */
private const val CURRENT = 3

// AnkiWeb takes collections up to 300 MB and media files up to 100 MB.
private const val MAX_DATABASE = 512L shl 20
private const val MAX_MEDIA = 100L shl 20

/** For lists that are held in memory as a whole: the media list, the decks, the note types. */
private const val MAX_LIST = 8L shl 20

/** For one value of the database: a note, or all note types as JSON. */
private const val MAX_VALUE = 16 shl 20
private const val MAX_ROWS = 100_000
private const val MAX_PAGE_REVIEWS = 1_000_000

private const val PAGE_NOTES = 500
private const val PAGE_CHARS = 1_000_000

/** Longer texts might not fit into Android's 2 MB cursor window. */
private const val CURSOR_BYTES = 800_000

/** Anki's own guids have 10 characters. */
private const val MAX_GUID_BYTES = 1000
private const val MAX_EXTRA_FIELDS = 100

/** Notes are filled up to the number of fields of their type. */
private const val MAX_FIELDS = 1000

/** They are stored with the user's choices, which have to be readable again. */
private const val MAX_FIELD_NAME = 1000

/** With less than this left, a failed write is the phone's fault. */
private const val NO_SPACE = 1L shl 16

private const val CHUNK_BYTES = 1 shl 20

private const val MILLIS_PER_DAY = 86_400_000.0

/** Everything that reads the file runs in here: SQLite, zip, zstd, JSON and protobuf each have their own exceptions. */
private inline fun <T> readable(block: () -> T): T =
    try {
        block()
    } catch (e: BadDeckFile) {
        throw e
    } catch (e: NotEnoughSpace) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw BadDeckFile(DAMAGED).apply { initCause(e) }
    }

@Serializable
private class PackageMetadata(
    @ProtoNumber(1) val version: Int = 0,
)

@Serializable
private class MediaEntries(
    @ProtoNumber(1) val entries: List<MediaEntry> = emptyList(),
)

@Serializable
private class MediaEntry(
    @ProtoNumber(1) val name: String = "",
)

@Serializable
private class NoteTypeConfig(
    @ProtoNumber(1) val kind: Int = 0,
)

@Serializable
private class TemplateConfig(
    @ProtoNumber(1) val question: String = "",
    @ProtoNumber(2) val answer: String = "",
)

private inline fun <reified T> ByteArray.decode(): T = ProtoBuf.decodeFromByteArray(this)

/** Gives out at most [limit] bytes, so that a small archive can't unpack into something huge. */
private class LimitedInput(
    private val source: InputStream,
    private val limit: Long,
    private val onTooMuch: () -> Exception,
) : InputStream() {
    private var count = 0L

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val read = readable { source.read(buffer, offset, length) }
        if (read > 0) count += read
        if (count > limit) throw onTooMuch()
        return read
    }

    override fun close() = source.close()
}

/** Null when there is no such entry. */
private fun ZipFile.unpack(
    entryName: String,
    isZstd: Boolean,
    limit: Long,
    onTooMuch: () -> Exception,
): InputStream? =
    readable {
        val packed = getEntry(entryName)?.let(::getInputStream) ?: return null
        // Not ZstdInputStream: Robolectric's Android 17 has a stub with that very name, which hides the library's.
        LimitedInput(if (isZstd) ZstdInputStreamNoFinalizer(packed) else packed, limit, onTooMuch)
    }

/** Calls [check] with the size of each piece before writing it, which can stop it with an exception. */
internal inline fun InputStream.copyChecked(
    output: OutputStream,
    check: (Int) -> Unit,
) {
    val buffer = ByteArray(COPY_BYTES)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        check(count)
        output.write(buffer, 0, count)
    }
}

internal const val COPY_BYTES = 1 shl 16

private fun ZipFile.version(): Int {
    val bytes = unpack("meta", false, MAX_LIST) { BadDeckFile(DAMAGED) }?.use { it.readBytes() } ?: return 0
    val version = bytes.decode<PackageMetadata>().version
    if (version > CURRENT) throw BadDeckFile("This deck was made by a newer version of Anki, which Ankim can't read yet.")
    return version
}

// The suggested StorageManager also counts other apps' caches, which nobody clears for this unpacking.
@SuppressLint("UsableSpace")
private fun ZipFile.openDatabase(
    isCurrent: Boolean,
    directory: File,
    check: () -> Unit,
): SQLiteDatabase {
    val free = directory.usableSpace / 2
    val onTooMuch = { if (free < MAX_DATABASE) NotEnoughSpace() else BadDeckFile(TOO_LARGE) }
    // Current files also have a `collection.anki2`, but its only note says to update Anki.
    val names = if (isCurrent) listOf("collection.anki21b") else listOf("collection.anki21", "collection.anki2")
    val packed =
        names.firstNotNullOfOrNull { unpack(it, isCurrent, minOf(MAX_DATABASE, free), onTooMuch) }
            ?: throw BadDeckFile("There is no Anki deck in this file.")
    val file = File(directory, "collection.db")
    packed.use { input ->
        try {
            file.outputStream().use { output -> input.copyChecked(output) { check() } }
        } catch (e: IOException) {
            // Reading only throws BadDeckFile, so this is the phone.
            throw if (directory.usableSpace > NO_SPACE) e else NotEnoughSpace(e)
        }
    }
    val flags = SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
    // The default handler for corrupt files deletes them and logs. This one leaves it to the exception.
    return SQLiteDatabase.openDatabase(file.path, null, flags) {}
}

private fun ZipFile.media(isCurrent: Boolean): Map<String, String> {
    val list = unpack("media", isCurrent, MAX_LIST) { BadDeckFile(TOO_LARGE) }?.use { it.readBytes() } ?: return emptyMap()
    return buildMap {
        if (isCurrent) {
            list.decode<MediaEntries>().entries.forEachIndexed { index, entry -> putMedia(this, entry.name, "$index") }
        } else {
            list.json().forEachKey { putMedia(this@buildMap, nextString(), it) }
        }
    }
}

/** Keeps only names of files that are really there, and no more names than files. */
private fun ZipFile.putMedia(
    media: MutableMap<String, String>,
    name: String,
    entryName: String,
) {
    if (getEntry(entryName) == null) return
    media[name] = entryName
    if (media.size > size()) throw BadDeckFile(DAMAGED)
}

private fun ByteArray.json() = JsonReader(inputStream().reader())

private inline fun JsonReader.forEachKey(block: JsonReader.(String) -> Unit) {
    beginObject()
    while (hasNext()) block(nextName())
    endObject()
}

private inline fun <T> JsonReader.list(element: JsonReader.() -> T): List<T> =
    buildList {
        beginArray()
        while (hasNext()) {
            add(element())
            if (size > MAX_ROWS) throw BadDeckFile(TOO_LARGE)
        }
        endArray()
    }

/** The rows of a query whose result has to fit in memory. */
private inline fun <T> SQLiteDatabase.rows(
    sql: String,
    limit: Int = MAX_ROWS,
    row: (Cursor) -> T,
): List<T> =
    rawQuery("$sql LIMIT ${limit + 1}", null).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(row(cursor))
            if (size > limit) throw BadDeckFile(TOO_LARGE)
        }
    }

/** One value of any length, in pieces that fit into a cursor window. [from] is the query after FROM, for one row. */
private fun SQLiteDatabase.value(
    column: String,
    from: String,
): ByteArray {
    val bytes = ByteArrayOutputStream()
    do {
        val sql = "SELECT substr(CAST($column AS BLOB), ${bytes.size() + 1}, $CHUNK_BYTES) FROM $from"
        val chunk = rows(sql, limit = 1) { it.getBlob(0) }.single() ?: ByteArray(0)
        bytes.write(chunk)
        if (bytes.size() > MAX_VALUE) throw BadDeckFile(TOO_LARGE)
    } while (chunk.size == CHUNK_BYTES)
    return bytes.toByteArray()
}

/**
 * A computed column can make gigabytes out of nothing. SQLite before 3.26 doesn't know this pragma and returns no rows,
 * but there, as in everything before 3.31, a table with such a column is a syntax error.
 */
private fun SQLiteDatabase.hasComputedColumns(table: String): Boolean =
    rawQuery("PRAGMA table_xinfo($table)", null).use { cursor ->
        // 2 is a column computed when read, 3 is one computed when written.
        generateSequence { if (cursor.moveToNext()) cursor.getInt(cursor.getColumnIndexOrThrow("hidden")) else null }.any { it >= 2 }
    }

/** Tells whether decks and note types have tables of their own, as in current files. */
private fun SQLiteDatabase.checkTables(): Boolean {
    val always = listOf("col", "notes", "cards", "revlog")
    val current = listOf("notetypes", "fields", "templates", "decks")
    val names = (always + current).joinToString { "'$it'" }
    // A view could be an endless query, so only real tables will do. Those have a root page.
    val tables = rows("SELECT name FROM sqlite_master WHERE type = 'table' AND rootpage > 0 AND name IN ($names)") { it.getString(0) }
    if (tables.any(::hasComputedColumns)) throw BadDeckFile(DAMAGED)
    if (!tables.containsAll(always)) throw BadDeckFile(DAMAGED)
    return tables.containsAll(current)
}

// Android doesn't have the `unicase` collation that the names in these tables use. An index on a name would need it,
// hence NOT INDEXED, and nothing here may sort, compare or filter by name.

/**
 * For the table `fields`. In a table without row ids, the SQLite of Android 8 takes an index that has all columns of the
 * query in spite of NOT INDEXED. No index has this one.
 */
private const val NO_INDEX = "WHERE typeof(config) != ''"

private fun SQLiteDatabase.checkSize(
    table: String,
    column: String,
    limit: Long = MAX_LIST,
    where: String = "",
) {
    val size = rows("SELECT total(length(CAST($column AS BLOB))) FROM $table NOT INDEXED $where", limit = 1) { it.getLong(0) }.single()
    if (size > limit) throw BadDeckFile(TOO_LARGE)
}

private fun SQLiteDatabase.deckNames(): Map<Long, String> {
    checkSize("decks", "name")
    return rows("SELECT id, name FROM decks NOT INDEXED") { it.getLong(0) to it.getString(1).replace("$LEVEL", "::") }.toMap()
}

private fun SQLiteDatabase.noteTypes(): List<AnkiNoteType> {
    checkSize("notetypes", "name")
    // Styles, which can have whole fonts in them. Old files have the same limit.
    checkSize("notetypes", "config", MAX_VALUE.toLong())
    checkSize("fields", "name", where = NO_INDEX)
    checkSize("templates", "config")
    val fields =
        rows("SELECT ntid, name FROM fields NOT INDEXED $NO_INDEX ORDER BY ntid, ord") { it.getLong(0) to it.getString(1) }
            .groupBy({ it.first }, { it.second })
    val templates =
        rows("SELECT ntid, ord, $CONFIG FROM templates NOT INDEXED ORDER BY ntid, ord") {
            val type = it.getLong(0)
            val ord = it.getInt(1)
            val config = config(it, 2, "templates WHERE ntid = $type AND ord = $ord").decode<TemplateConfig>()
            type to AnkiTemplate(ord, config.question, config.answer)
        }.groupBy({ it.first }, { it.second })
    return rows("SELECT id, name, $CONFIG FROM notetypes NOT INDEXED") {
        val id = it.getLong(0)
        val isCloze = config(it, 2, "notetypes WHERE id = $id").decode<NoteTypeConfig>().kind == 1
        AnkiNoteType(id, it.getString(1), isCloze, fields[id].orEmpty(), templates[id].orEmpty())
    }
}

/** Whether the column `config` is too long for a cursor, and the column itself if it isn't. For [config]. */
private const val CONFIG =
    "length(CAST(config AS BLOB)) > $CURSOR_BYTES, CASE WHEN length(CAST(config AS BLOB)) <= $CURSOR_BYTES THEN config END"

/** The two columns of [CONFIG] from [index] on. Only a long one takes a query of its own, with [from] as in [value]. */
private fun SQLiteDatabase.config(
    cursor: Cursor,
    index: Int,
    from: String,
): ByteArray = if (cursor.getInt(index) == 1) value("config", from) else cursor.getBlob(index + 1) ?: ByteArray(0)

private fun SQLiteDatabase.oldDeckNames(): Map<Long, String> =
    buildMap {
        value("decks", "col").json().forEachKey { id ->
            forEachKey { key -> if (key == "name") put(id.toLong(), nextString()) else skipValue() }
            if (size > MAX_ROWS) throw BadDeckFile(TOO_LARGE)
        }
    }

private fun SQLiteDatabase.oldNoteTypes(): List<AnkiNoteType> =
    buildList {
        value("models", "col").json().forEachKey {
            add(oldNoteType(it.toLong()))
            if (size > MAX_ROWS) throw BadDeckFile(TOO_LARGE)
        }
    }

private fun JsonReader.oldNoteType(id: Long): AnkiNoteType {
    var name = ""
    var isCloze = false
    var fields = emptyList<String>()
    var templates = emptyList<Map<String, String>>()
    forEachKey { key ->
        when (key) {
            "name" -> name = nextString()
            "type" -> isCloze = nextInt() == 1
            "flds" -> fields = list { strings("name").getValue("name") }
            "tmpls" -> templates = list { strings("qfmt", "afmt") }
            else -> skipValue()
        }
    }
    return AnkiNoteType(
        id,
        name,
        isCloze,
        fields,
        templates.mapIndexed { ord, it -> AnkiTemplate(ord, it.getValue("qfmt"), it.getValue("afmt")) },
    )
}

private fun JsonReader.strings(vararg keys: String): Map<String, String> =
    buildMap { forEachKey { if (it in keys && peek() == JsonToken.STRING) put(it, nextString()) else skipValue() } }

/** A card in a filtered deck belongs to the deck it came from. */
private const val HOME_DECK = "CASE WHEN odid != 0 THEN odid ELSE did END"

private fun SQLiteDatabase.decks(names: Map<Long, String>): List<AnkiDeck> {
    val counts =
        rows("SELECT $HOME_DECK, count(DISTINCT nid) FROM cards GROUP BY 1") { it.getLong(0) to it.getInt(1) }.toMap()
    return names.map { (id, name) -> AnkiDeck(id, name, counts[id] ?: 0) }
}

private class NoteRow(
    val id: Long,
    val guid: String,
    val typeId: Long,
    val fields: String,
)

/** The next notes after the one with the id [after], fewer than [PAGE_NOTES] when they are long. */
private fun SQLiteDatabase.notePage(after: Long): List<NoteRow> {
    val sql =
        "SELECT id, CASE WHEN length(CAST(guid AS BLOB)) <= $MAX_GUID_BYTES THEN guid END, mid, " +
            "CASE WHEN length(CAST(flds AS BLOB)) <= $CURSOR_BYTES THEN flds END FROM notes " +
            "WHERE id > $after ORDER BY id LIMIT $PAGE_NOTES"
    return rawQuery(sql, null).use { cursor ->
        buildList {
            var chars = 0
            var previous = after
            while (chars < PAGE_CHARS && cursor.moveToNext()) {
                val id = cursor.getLong(0)
                // The file declares its own columns, so an id can be a text or a fraction. Paging would never end.
                if (id <= previous) throw BadDeckFile(DAMAGED)
                previous = id
                val guid = cursor.getString(1) ?: throw BadDeckFile(DAMAGED)
                val fields = cursor.getString(3) ?: value("flds", "notes WHERE id = $id").decodeToString()
                add(NoteRow(id, guid, cursor.getLong(2), fields))
                chars += fields.length
            }
        }
    }
}

/** The cards in [deckIds] of the notes from [first] to [last], by note. */
private fun SQLiteDatabase.cards(
    first: Long,
    last: Long,
    deckIds: Set<Long>,
): Map<Long, List<AnkiCard>> {
    val range = "nid BETWEEN $first AND $last"
    // Before the reviews, because each card with reviews takes far more memory than a review.
    val count = rows("SELECT count(*) FROM cards WHERE $range", limit = 1) { it.getLong(0) }.single()
    if (count > MAX_ROWS) throw BadDeckFile(TOO_LARGE)
    val histories = HashMap<Long, MutableList<PastReview>>()
    val lastReviews = HashMap<Long, Long>()
    // Ease 0 and the types from 4 up are cards moved or reset by hand, not reviews.
    val reviews =
        "SELECT cid, id, ease FROM revlog WHERE cid IN (SELECT id FROM cards WHERE $range) " +
            "AND ease BETWEEN 1 AND 4 AND type < 4 ORDER BY id"
    rows(reviews, MAX_PAGE_REVIEWS) {
        val card = it.getLong(0)
        val at = it.getLong(1)
        val previous = lastReviews.put(card, at) ?: at
        // Sorted, so only a time that isn't a whole number can go back.
        if (at < previous) throw BadDeckFile(DAMAGED)
        val days = (at.toDouble() - previous.toDouble()) / MILLIS_PER_DAY
        histories.getOrPut(card, ::mutableListOf) += PastReview(it.getInt(2), days.toFloat())
    }
    return rows("SELECT id, nid, ord, $HOME_DECK FROM cards WHERE $range ORDER BY nid, ord") {
        val id = it.getLong(0)
        it.getLong(1) to AnkiCard(it.getInt(2), it.getLong(3), histories[id].orEmpty(), lastReviews[id])
    }.filter { (_, card) -> card.deckId in deckIds }.groupBy({ it.first }, { it.second })
}

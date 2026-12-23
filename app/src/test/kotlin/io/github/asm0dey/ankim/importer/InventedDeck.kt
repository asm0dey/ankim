package io.github.asm0dey.ankim.importer

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A note type with one card for each of the [cards], given as question and answer. */
class InventedType(
    val id: Long,
    val fields: List<String>,
    vararg val cards: Pair<String, String>,
    val isCloze: Boolean = false,
)

class InventedNote(
    val guid: String,
    val type: InventedType,
    val deck: Long,
    vararg val fields: String,
)

/** Writes a deck file as Anki does, with made-up decks. */
fun File.writeDeck(
    decks: Map<Long, String>,
    notes: List<InventedNote>,
    media: Map<String, ByteArray> = emptyMap(),
): File {
    val database = File("$path.db")
    val types = JSONObject()
    for (type in notes.map { it.type }.distinct()) {
        types.put(
            "${type.id}",
            JSONObject()
                .put("name", "Type ${type.id}")
                .put("type", if (type.isCloze) 1 else 0)
                .put("flds", JSONArray(type.fields.map { JSONObject().put("name", it) }))
                .put("tmpls", JSONArray(type.cards.map { (question, answer) -> JSONObject().put("qfmt", question).put("afmt", answer) })),
        )
    }
    val names = JSONObject()
    decks.forEach { (id, name) -> names.put("$id", JSONObject().put("name", name)) }
    SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
        db.beginTransaction()
        db.execSQL("CREATE TABLE col (models TEXT, decks TEXT)")
        db.execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY, guid TEXT, mid INTEGER, flds TEXT)")
        db.execSQL("CREATE TABLE cards (id INTEGER PRIMARY KEY, nid INTEGER, did INTEGER, odid INTEGER, ord INTEGER)")
        db.execSQL("CREATE TABLE revlog (id INTEGER PRIMARY KEY, cid INTEGER, ease INTEGER, type INTEGER)")
        db.execSQL("INSERT INTO col VALUES (?, ?)", arrayOf("$types", "$names"))
        notes.forEachIndexed { at, note ->
            val id = at + 1
            db.execSQL(
                "INSERT INTO notes VALUES (?, ?, ?, ?)",
                arrayOf<Any>(id, note.guid, note.type.id, note.fields.joinToString("\u001f")),
            )
            for (ord in note.type.cards.indices) {
                db.execSQL("INSERT INTO cards (nid, did, odid, ord) VALUES (?, ?, 0, ?)", arrayOf<Any>(id, note.deck, ord))
            }
        }
        db.setTransactionSuccessful()
        db.endTransaction()
    }
    ZipOutputStream(outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry("collection.anki21"))
        database.inputStream().use { it.copyTo(zip) }
        zip.putNextEntry(ZipEntry("media"))
        val list = JSONObject()
        media.keys.forEachIndexed { at, name -> list.put("$at", name) }
        zip.write("$list".toByteArray())
        media.values.forEachIndexed { at, content ->
            zip.putNextEntry(ZipEntry("$at"))
            zip.write(content)
        }
    }
    database.delete()
    return this
}

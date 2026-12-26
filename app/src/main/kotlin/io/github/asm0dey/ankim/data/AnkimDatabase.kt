package io.github.asm0dey.ankim.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import org.json.JSONArray
import org.json.JSONObject

/** The version of the tables. Each step up needs a migration in [ankimDatabase], which also serves older backups. */
const val SCHEMA = 3

/** The database called [name], which can also be a path. */
fun ankimDatabase(
    context: Context,
    name: String,
): RoomDatabase.Builder<AnkimDatabase> =
    Room.databaseBuilder(context, AnkimDatabase::class.java, name).addMigrations(DECK_TYPES, UNASKED_FORMS)

private val DECK_TYPES =
    object : Migration(1, 2) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "CREATE TABLE `DeckType` (`deckId` INTEGER NOT NULL, `noteTypeKey` TEXT NOT NULL, PRIMARY KEY(`deckId`, `noteTypeKey`), " +
                    "FOREIGN KEY(`deckId`) REFERENCES `Deck`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            // Nobody knows which deck has which. With too many, a type is only asked about again when all these decks are gone.
            connection.execSQL("INSERT INTO DeckType SELECT Deck.id, NoteMapping.noteTypeKey FROM Deck, NoteMapping")
        }
    }

/**
 * "I know this" was once said for all tracks of a word. It was meant for the translation, and so the others are new again, unless
 * they were asked since. Those that weren't asked have no duration. The tables stay as they are.
 */
private val UNASKED_FORMS =
    object : Migration(2, 3) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                UPDATE Track SET stability = NULL, difficulty = NULL, stabilityFast = NULL, s90 = 0, lastReviewAt = NULL, dueAt = NULL,
                    queuedAt = NULL, startedAt = NULL
                WHERE kind IN ('FIELD', 'GAP') AND NOT imported AND itemId IN (SELECT id FROM Item WHERE kind = 'WORD') AND (
                    SELECT count(*) = 1 AND max(rating = 'EASY' AND durationMs = 0) FROM Review WHERE trackId = Track.id
                )
                """,
            )
            connection.execSQL(
                "DELETE FROM Review WHERE trackId IN (SELECT id FROM Track WHERE kind IN ('FIELD', 'GAP') AND startedAt IS NULL)",
            )
        }
    }

// No destructive migration fallback: progress must survive app updates.
@Database(
    entities = [
        Deck::class,
        NoteMapping::class,
        DeckType::class,
        Item::class,
        Track::class,
        MergedNote::class,
        Review::class,
        Session::class,
        KurtRow::class,
    ],
    version = SCHEMA,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AnkimDatabase : RoomDatabase() {
    abstract fun dao(): AnkimDao
}

class Converters {
    @TypeConverter
    fun fromExtras(extras: List<Extra>): String =
        JSONArray(extras.map { JSONObject().put("name", it.name).put("value", it.value).put("options", JSONArray(it.options)) }).toString()

    @TypeConverter
    fun toExtras(json: String): List<Extra> =
        JSONArray(json).map { Extra(it.getString("name"), it.getString("value"), it.strings("options")) }

    @TypeConverter
    fun fromExtraFields(fields: List<ExtraField>): String =
        JSONArray(
            fields.map {
                JSONObject()
                    .put("name", it.name)
                    .put("options", JSONArray(it.options))
                    .put("beforeWord", it.beforeWord)
                    .put("ignored", JSONArray(it.ignored))
            },
        ).toString()

    @TypeConverter
    fun toExtraFields(json: String): List<ExtraField> =
        JSONArray(json).map { ExtraField(it.getString("name"), it.strings("options"), it.getBoolean("beforeWord"), it.strings("ignored")) }

    private fun <T> JSONArray.map(element: (JSONObject) -> T): List<T> = List(length()) { element(getJSONObject(it)) }

    private fun JSONObject.strings(name: String): List<String> = getJSONArray(name).let { array -> List(array.length(), array::getString) }
}

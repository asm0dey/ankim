package io.github.asm0dey.ankim.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import org.json.JSONArray
import org.json.JSONObject

/** The version of the tables. Each step up needs a migration in [ankimDatabase], which also serves older backups. */
const val SCHEMA = 1

/** The database called [name], which can also be a path. */
fun ankimDatabase(
    context: Context,
    name: String,
): RoomDatabase.Builder<AnkimDatabase> = Room.databaseBuilder(context, AnkimDatabase::class.java, name)

// No destructive migration fallback: progress must survive app updates.
@Database(
    entities = [
        Deck::class,
        NoteMapping::class,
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

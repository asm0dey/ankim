package io.github.asm0dey.ankim.data

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import org.json.JSONArray

// No destructive migration fallback: progress must survive app updates.
@Database(
    entities = [Deck::class, NoteMapping::class, Item::class, Track::class, Review::class, Session::class, KurtRow::class],
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class AnkimDatabase : RoomDatabase() {
    abstract fun dao(): AnkimDao
}

class Converters {
    @TypeConverter
    fun fromStrings(strings: List<String>): String = JSONArray(strings).toString()

    @TypeConverter
    fun toStrings(json: String): List<String> = JSONArray(json).let { array -> List(array.length()) { array.getString(it) } }
}

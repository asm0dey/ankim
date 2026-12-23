package io.github.asm0dey.ankim.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.asm0dey.ankim.fsrs.Memory
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.kurt.Kurt
import java.time.LocalDate

// Times are epoch milliseconds.

enum class ItemKind { WORD, GAP, PLAIN }

enum class TrackKind { UNDERSTAND, RECALL, FIELD, GAP, PLAIN }

enum class Mode { PRACTICE, FLIP }

@Entity
data class Deck(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val enabled: Boolean,
    /** A BCP 47 tag. It only chooses the voice that reads the deck aloud. Null for no language. */
    val language: String?,
)

/** Something a deck says about a word besides its meaning, to be asked on its own. */
data class Extra(
    /** The name of the deck's field. */
    val name: String,
    val value: String,
    /** What to choose from, the most frequent first. Empty when [value] is typed. */
    val options: List<String>,
)

/** A field that gives [Extra]s. */
data class ExtraField(
    val name: String,
    val options: List<String>,
    /** Whether cards show the value right before the word, as a part of it. */
    val beforeWord: Boolean,
    /** Values that many words share, such as one for "has none". They are never asked. */
    val ignored: List<String>,
)

/** Which fields of an imported note type hold what. */
@Entity
data class NoteMapping(
    @PrimaryKey val noteTypeKey: String,
    val isWords: Boolean,
    /** For a cloze type, the field with the gaps. */
    val wordField: String,
    val meaningField: String?,
    val extraFields: List<ExtraField>,
    val exampleField: String?,
    /** Explanations. */
    val noteField: String?,
    val audioField: String?,
    val imageField: String?,
)

/** That a deck has cards made from notes of a type. As long as it does, the type's [NoteMapping] must stay as it is. */
@Entity(
    primaryKeys = ["deckId", "noteTypeKey"],
    foreignKeys = [ForeignKey(entity = Deck::class, parentColumns = ["id"], childColumns = ["deckId"], onDelete = ForeignKey.CASCADE)],
)
data class DeckType(
    val deckId: Long,
    val noteTypeKey: String,
)

/** A sentence with a missing form. */
data class Gap(
    /** Has [io.github.asm0dey.ankim.importer.GAP] where [answer] belongs. */
    val sentence: String,
    val answer: String,
    val hint: String?,
    /** Shown with the question. */
    val meaning: String?,
    /** The sentence, read aloud. */
    val audio: String?,
)

@Entity(
    foreignKeys = [
        ForeignKey(entity = Deck::class, parentColumns = ["id"], childColumns = ["deckId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("sourceKey", unique = true), Index("deckId")],
)
data class Item(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceKey: String,
    val deckId: Long,
    val kind: ItemKind,
    /** The order in which new items are studied. */
    val position: Int,
    val front: String,
    val back: String,
    val audio: String? = null,
    val image: String? = null,
    val extras: List<Extra> = emptyList(),
    /** An explanation, shown after the answer. The cells of a table are separated by tabs. */
    val note: String? = null,
    @Embedded(prefix = "gap_") val gap: Gap? = null,
)

@Entity(
    foreignKeys = [
        ForeignKey(entity = Item::class, parentColumns = ["id"], childColumns = ["itemId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("itemId", "kind", "field", unique = true), Index("dueAt")],
)
data class Track(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemId: Long = 0,
    val kind: TrackKind,
    /** The [Extra.name] this asks for, empty for other kinds. */
    val field: String = "",
    /** Null until the first review. */
    @Embedded val memory: Memory? = null,
    val s90: Float = 0f,
    val lastReviewAt: Long? = null,
    val dueAt: Long? = null,
    /** When the track became available to start. */
    val queuedAt: Long? = null,
    /** When the track was first studied. */
    val startedAt: Long? = null,
    /** Taken out of study for good, also when the deck is imported again. */
    val removed: Boolean = false,
    /** Whether [memory] began with a history from the deck file, whose reviews aren't stored as [Review]s. */
    val imported: Boolean = false,
)

/** A note that became a part of an item made from another note, because both say the same. */
@Entity(
    foreignKeys = [
        ForeignKey(entity = Item::class, parentColumns = ["id"], childColumns = ["itemId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("itemId")],
)
data class MergedNote(
    /** What would be the [Item.sourceKey] if the note had an item of its own. */
    @PrimaryKey val sourceKey: String,
    val itemId: Long,
    /** A hash of the note's own text. It can differ from the item's, whose text comes from the other note. */
    val text: String,
)

/** History the scheduler is tuned from: never updated, and deleted only along with its deck. */
@Entity(
    foreignKeys = [
        ForeignKey(entity = Track::class, parentColumns = ["id"], childColumns = ["trackId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("trackId")],
)
data class Review(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val trackId: Long,
    val at: Long,
    val rating: Rating,
    val durationMs: Long,
    val sessionId: Long,
)

@Entity
data class Session(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Epoch day. */
    val day: Long,
    val startedAt: Long,
    val finishedAt: Long?,
    val mode: Mode,
    /** JSON. */
    val plan: String,
)

/** The single row of Kurt's state. */
@Entity
data class KurtRow(
    @PrimaryKey val id: Long = 1,
    val length: Int,
    val streak: Int,
    val bestStreak: Int,
    val cubes: Int,
    /** Epoch day. */
    val lastDay: Long?,
) {
    constructor(kurt: Kurt) : this(
        length = kurt.length,
        streak = kurt.streak,
        bestStreak = kurt.bestStreak,
        cubes = kurt.cubes,
        lastDay = kurt.lastDay?.toEpochDay(),
    )

    fun toKurt() = Kurt(length, streak, bestStreak, cubes, lastDay?.let(LocalDate::ofEpochDay))
}

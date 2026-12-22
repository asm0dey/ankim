package io.github.asm0dey.ankim.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.asm0dey.ankim.fsrs.Memory
import io.github.asm0dey.ankim.fsrs.Rating

// Times are epoch milliseconds.

enum class ItemKind { WORD, GAP, PLAIN }

enum class TrackKind { UNDERSTAND, RECALL, ARTICLE, PLURAL, GAP, PLAIN }

enum class Gender(
    val article: String,
) {
    M("der"),
    F("die"),
    N("das"),
}

enum class Mode { PRACTICE, FLIP }

@Entity
data class Deck(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val enabled: Boolean,
    /** What the deck teaches, as a BCP 47 tag such as `de`. Null for no language. */
    val language: String?,
)

/** Which fields of an imported note type hold what. */
@Entity
data class NoteMapping(
    @PrimaryKey val noteTypeKey: String,
    val isWords: Boolean,
    val wordField: String,
    val meaningField: String,
    val articleField: String?,
    val pluralField: String?,
    val exampleField: String?,
    val audioField: String?,
    val imageField: String?,
)

/** A sentence with a missing form. */
data class Gap(
    /** Has [io.github.asm0dey.ankim.importer.GAP] where [answer] belongs. */
    val sentence: String,
    val answer: String,
    val hint: String?,
    /** Shown with the question. */
    val meaning: String?,
    /** Shown after the answer. */
    val note: String?,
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
    val gender: Gender? = null,
    val plurals: List<String> = emptyList(),
    @Embedded(prefix = "gap_") val gap: Gap? = null,
)

@Entity(
    foreignKeys = [
        ForeignKey(entity = Item::class, parentColumns = ["id"], childColumns = ["itemId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("itemId", "kind", unique = true), Index("dueAt")],
)
data class Track(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemId: Long = 0,
    val kind: TrackKind,
    /** Null until the first review. */
    @Embedded val memory: Memory? = null,
    val s90: Float = 0f,
    val lastReviewAt: Long? = null,
    val dueAt: Long? = null,
    /** When the track became available to start. */
    val queuedAt: Long? = null,
    /** When the track was first studied. */
    val startedAt: Long? = null,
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
)

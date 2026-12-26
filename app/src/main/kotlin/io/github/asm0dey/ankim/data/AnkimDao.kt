package io.github.asm0dey.ankim.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomWarnings
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import io.github.asm0dey.ankim.fsrs.Rating
import kotlinx.coroutines.flow.Flow

data class ItemKey(
    val id: Long,
    val sourceKey: String,
)

data class ItemText(
    val id: Long,
    val front: String,
    val back: String,
)

/** A track with what a session has to know about its item. */
data class StudyTrack(
    @Embedded val track: Track,
    val deckId: Long,
    /** Of the deck. */
    val language: String?,
    val front: String,
    /** Whether it is a further track of an item, which waits until the first one is known. */
    val isFollowUp: Boolean,
    /** Empty unless the track asks for one of them. */
    val extras: List<Extra>,
) {
    /** An import can take away the extra that a track asks for. */
    val hasQuestion get() = track.kind != TrackKind.FIELD || extras.any { it.name == track.field }
}

data class Started(
    val newItems: Int,
    val followUps: Int,
)

/** When a deck last began a new item or a follow-up. */
data class LastStart(
    val deckId: Long,
    val isFollowUp: Boolean,
    val at: Long,
)

/** Both count tracks, without those of known items. [missed] are those that were wrong at least once. */
data class Score(
    val answered: Int,
    val missed: Int,
)

/**
 * How many words of a deck are how strong: the longer Ankim waits until it asks again, the stronger. A word is as strong as the
 * weaker direction of its translation. A flip card counts as a word.
 */
data class DeckProgress(
    val deckId: Long,
    val name: String,
    /** For three months or longer. */
    val veryStrong: Int,
    /** For [KNOWN_MS] or longer. */
    val strong: Int,
    /** For a week or longer. */
    val growing: Int,
    val weak: Int,
    val unseen: Int,
    val gaps: Int,
    val knownGaps: Int,
    /** What a deck says about words besides their meaning, such as articles. */
    val forms: Int,
    val knownForms: Int,
) {
    val known get() = veryStrong + strong
}

data class DeckTrack(
    @Embedded val track: Track,
    val deckId: Long,
)

private const val DAY_MS = 86_400_000L

/** What Ankim waits at least until it asks again for something that is known: a month. */
const val KNOWN_MS = 30 * DAY_MS

data class GivenAnswer(
    val trackId: Long,
    val at: Long,
    val rating: Rating,
)

/** Of a Track with its Item. The gap of a gap card is the card itself. */
private const val IS_FOLLOW_UP = "(Track.kind IN ('RECALL', 'FIELD') OR (Track.kind = 'GAP' AND Item.kind = 'WORD'))"

/**
 * Whether a Track was started here to learn it. Without those that began in another app, and those of items that the user knew
 * already.
 */
private const val IS_LEARNED = "(NOT Track.imported AND Track.id NOT IN (SELECT trackId FROM Review WHERE rating = 'EASY'))"

/** Of a Track: whether it asks for the translation, or is a flip card. */
private const val IS_WORD = "Track.kind IN ('UNDERSTAND', 'RECALL', 'PLAIN')"

/** How long Ankim waits after the last review of a Track until the next. */
private const val WAIT = "coalesce(Track.dueAt - Track.lastReviewAt, 0)"

/** The tracks of enabled decks that weren't removed and whose item still has their gap. To be continued with AND. */
private const val STUDY_TRACKS = """
    SELECT Track.*, Item.deckId, Deck.language, Item.front, $IS_FOLLOW_UP AS isFollowUp,
        CASE Track.kind WHEN 'FIELD' THEN Item.extras ELSE '[]' END AS extras
    FROM Track
    JOIN Item ON Item.id = Track.itemId
    JOIN Deck ON Deck.id = Item.deckId
    WHERE Deck.enabled AND NOT Track.removed AND (Track.kind != 'GAP' OR Item.gap_sentence IS NOT NULL)
"""

/** Whether the first track of a word has opened this one, which isn't queued yet. */
private const val IS_UNLOCKED = """
    Track.queuedAt IS NULL AND Track.startedAt IS NULL AND Track.kind IN ('RECALL', 'FIELD', 'GAP') AND EXISTS (
        SELECT 1 FROM Track opener
        WHERE opener.itemId = Track.itemId AND opener.kind = 'UNDERSTAND'
        AND opener.s90 >= CASE Track.kind WHEN 'RECALL' THEN 3 ELSE 7 END
    )
"""

/**
 * For [AnkimDao.freshTracks]. To be continued with AND. Like all that asks for today, it needs the end of the day, too: the
 * clock may have been ahead once.
 */
private const val FRESH_TRACKS = """
    $STUDY_TRACKS AND Track.startedAt IS NULL AND (Track.queuedAt IS NOT NULL OR ($IS_UNLOCKED))
    AND Track.itemId NOT IN (SELECT itemId FROM Track WHERE startedAt >= :dayStart AND startedAt < :dayEnd AND NOT imported)
    AND Track.itemId NOT IN (SELECT itemId FROM Track WHERE lastReviewAt >= :dayStart AND lastReviewAt < :dayEnd)
"""

/**
 * Mixes a deck, always in the same way: cards that follow each other in it are often alike, and one gives away the next. The
 * number is 2^32 divided by the golden ratio, which spreads ids that follow each other as far as possible.
 */
private const val MIXED = "Item.id * 2654435761 % 4294967296"

@Dao
abstract class AnkimDao {
    @Insert
    abstract suspend fun insertDeck(deck: Deck): Long

    /** The deck's items, tracks and reviews go with it. */
    @Query("DELETE FROM Deck WHERE id = :id")
    abstract suspend fun deleteDeck(id: Long)

    @Query("SELECT * FROM Item WHERE id = :id")
    abstract suspend fun item(id: Long): Item?

    @Insert
    abstract suspend fun insertTracks(tracks: List<Track>)

    @Query("SELECT * FROM Track WHERE itemId = :itemId ORDER BY id")
    abstract suspend fun tracks(itemId: Long): List<Track>

    /** Takes it out of study for good, also when the deck is imported again. */
    @Query("UPDATE Track SET removed = 1 WHERE id = :id")
    abstract suspend fun removeTrack(id: Long)

    /** Studied tracks whose time has come. */
    @Query("$STUDY_TRACKS AND Track.dueAt <= :now")
    abstract suspend fun dueTracks(now: Long): List<StudyTrack>

    /** Studied tracks whose time hasn't come yet, without those answered on this day, or known and not asked since. */
    @Query(
        """
        $STUDY_TRACKS AND Track.dueAt > :now AND Track.lastReviewAt < :dayStart
        AND NOT EXISTS (SELECT 1 FROM Review WHERE trackId = Track.id AND rating = 'EASY' AND at = Track.lastReviewAt)
        """,
    )
    abstract suspend fun earlyTracks(
        now: Long,
        dayStart: Long,
    ): List<StudyTrack>

    /** Queued tracks that were never studied, without those of items that were already asked on this day. */
    @Query("$FRESH_TRACKS ORDER BY $MIXED, Track.id")
    abstract suspend fun freshTracks(
        dayStart: Long,
        dayEnd: Long,
    ): List<StudyTrack>

    /** Those of the tracks that can still be studied, in any order. */
    @Query("$STUDY_TRACKS AND Track.id IN (:ids)")
    abstract suspend fun studyTracks(ids: List<Long>): List<StudyTrack>

    /** Queues what the first track of a word has opened: of all items, or of one. */
    @Query("UPDATE Track SET queuedAt = :now WHERE (:itemId IS NULL OR itemId = :itemId) AND $IS_UNLOCKED")
    abstract suspend fun queueUnlocked(
        now: Long,
        itemId: Long?,
    )

    @Query(
        """
        SELECT Item.deckId, $IS_FOLLOW_UP AS isFollowUp, max(Track.startedAt) AS at
        FROM Track JOIN Item ON Item.id = Track.itemId
        WHERE Track.startedAt < :before AND $IS_LEARNED GROUP BY Item.deckId, isFollowUp
        """,
    )
    abstract suspend fun lastStarts(before: Long): List<LastStart>

    @Query(
        """
        SELECT coalesce(sum(NOT $IS_FOLLOW_UP), 0) AS newItems, coalesce(sum($IS_FOLLOW_UP), 0) AS followUps
        FROM Track JOIN Item ON Item.id = Track.itemId
        WHERE Track.startedAt >= :from AND Track.startedAt < :until AND $IS_LEARNED
        """,
    )
    abstract suspend fun startedBetween(
        from: Long,
        until: Long,
    ): Started

    /** Whether the last two tracks that were started before then are follow-ups, the latest first. */
    @Query(
        """
        SELECT $IS_FOLLOW_UP FROM Track JOIN Item ON Item.id = Track.itemId
        WHERE Track.startedAt < :before AND $IS_LEARNED ORDER BY Track.startedAt DESC LIMIT 2
        """,
    )
    abstract suspend fun lastWereFollowUps(before: Long): List<Boolean>

    /** Among the last 200 reviews, without the first answers for each track and those for known items. Null for under 50. */
    @Query(
        """
        SELECT CASE WHEN count(*) >= 50 THEN avg(rating != 'AGAIN') END FROM (
            SELECT Review.rating FROM Review JOIN Track ON Track.id = Review.trackId
            WHERE Review.rating != 'EASY' AND Review.at > Track.startedAt ORDER BY Review.id DESC LIMIT 200
        )
        """,
    )
    abstract suspend fun rightShare(): Float?

    /** How often a track was asked in a session, from the last 200 answers. */
    @Query(
        """
        SELECT count(*) * 1.0 / max(count(DISTINCT sessionId || ' ' || trackId), 1) + (count(*) = 0) FROM (
            SELECT sessionId, trackId FROM Review WHERE rating != 'EASY' ORDER BY id DESC LIMIT 200
        )
        """,
    )
    abstract suspend fun answersPerVisit(): Float

    /** How many tracks were started on each of the last [days] before [today] that have answers. 0 without any. */
    @Query(
        """
        WITH Answer AS (
            SELECT Review.trackId, Session.day, Review.at = Track.startedAt AND NOT Track.imported AS isFirst
            FROM Review JOIN Session ON Session.id = Review.sessionId JOIN Track ON Track.id = Review.trackId
            WHERE Session.day < :today AND Review.rating != 'EASY'
        ), Day AS (SELECT DISTINCT day FROM Answer ORDER BY day DESC LIMIT :days)
        SELECT coalesce(count(DISTINCT CASE WHEN isFirst THEN trackId END) * 1.0 / count(DISTINCT day), 0)
        FROM Answer WHERE day IN (SELECT day FROM Day)
        """,
    )
    abstract suspend fun startedPerDay(
        today: Long,
        days: Int,
    ): Float

    /**
     * How many reviews are expected until then: a track that is due counts once for each time that it comes back in [days],
     * but at least once.
     */
    @Query(
        """
        SELECT coalesce(sum(min(max(1.0 * :days / max(s90, 1), 1), :days)), 0) FROM ($STUDY_TRACKS AND Track.dueAt <= :until)
        """,
    )
    abstract suspend fun plannedReviews(
        until: Long,
        days: Int,
    ): Float

    /** The words of a deck, as wrong options are made from them: without media, notes and gaps. */
    @SuppressWarnings(RoomWarnings.QUERY_MISMATCH)
    @Query("SELECT id, sourceKey, deckId, kind, position, front, back, extras FROM Item WHERE deckId = :deckId AND kind = 'WORD'")
    abstract suspend fun words(deckId: Long): List<Item>

    @Query("SELECT * FROM Session ORDER BY id DESC LIMIT 1")
    abstract suspend fun lastSession(): Session?

    @Query("SELECT * FROM Session WHERE id = :id")
    abstract suspend fun session(id: Long): Session?

    @Insert
    abstract suspend fun insertSession(session: Session): Long

    @Update
    abstract suspend fun updateSession(session: Session)

    @Query("SELECT count(*) FROM Session WHERE finishedAt >= :from AND finishedAt < :until")
    abstract suspend fun sessionsFinishedBetween(
        from: Long,
        until: Long,
    ): Int

    @Query(
        """
        SELECT count(DISTINCT trackId) AS answered, count(DISTINCT CASE rating WHEN 'AGAIN' THEN trackId END) AS missed
        FROM Review WHERE sessionId = :sessionId AND rating != 'EASY'
        """,
    )
    abstract suspend fun score(sessionId: Long): Score

    /** Like [score], for all answers of a time. */
    @Query(
        """
        SELECT count(DISTINCT trackId) AS answered, count(DISTINCT CASE rating WHEN 'AGAIN' THEN trackId END) AS missed
        FROM Review WHERE at >= :from AND at < :until AND rating != 'EASY'
        """,
    )
    abstract suspend fun scoreBetween(
        from: Long,
        until: Long,
    ): Score

    /** Those that are on come first. */
    @Query(
        """
        WITH Word AS (
            SELECT Item.deckId, max(Track.startedAt IS NOT NULL) AS isStarted, min($WAIT) AS wait
            FROM Track JOIN Item ON Item.id = Track.itemId WHERE NOT Track.removed AND $IS_WORD GROUP BY Item.id
        ), Other AS (
            SELECT Item.deckId, Track.kind, count(*) AS total, sum($WAIT >= $KNOWN_MS) AS known
            FROM Track JOIN Item ON Item.id = Track.itemId
            WHERE NOT Track.removed AND (Track.kind = 'FIELD' OR (Track.kind = 'GAP' AND Item.gap_sentence IS NOT NULL))
            GROUP BY Item.deckId, Track.kind
        )
        SELECT Deck.id AS deckId, Deck.name, coalesce(sum(wait >= 90 * $DAY_MS), 0) AS veryStrong,
            coalesce(sum(wait >= $KNOWN_MS AND wait < 90 * $DAY_MS), 0) AS strong,
            coalesce(sum(wait >= 7 * $DAY_MS AND wait < $KNOWN_MS), 0) AS growing,
            coalesce(sum(isStarted AND wait < 7 * $DAY_MS), 0) AS weak, coalesce(sum(NOT isStarted), 0) AS unseen,
            coalesce(gap.total, 0) AS gaps, coalesce(gap.known, 0) AS knownGaps,
            coalesce(form.total, 0) AS forms, coalesce(form.known, 0) AS knownForms
        FROM Deck LEFT JOIN Word ON Word.deckId = Deck.id
        LEFT JOIN Other gap ON gap.deckId = Deck.id AND gap.kind = 'GAP'
        LEFT JOIN Other form ON form.deckId = Deck.id AND form.kind = 'FIELD'
        GROUP BY Deck.id ORDER BY NOT Deck.enabled, Deck.id
        """,
    )
    abstract suspend fun deckProgress(): List<DeckProgress>

    /** The tracks that make up words, of those words where all of them were started. The others can't be known yet. */
    @Query(
        """
        SELECT Track.*, Item.deckId FROM Track JOIN Item ON Item.id = Track.itemId
        WHERE NOT Track.removed AND $IS_WORD AND Item.id NOT IN (
            SELECT Item.id FROM Track JOIN Item ON Item.id = Track.itemId
            WHERE NOT Track.removed AND $IS_WORD AND Track.startedAt IS NULL
        )
        """,
    )
    abstract suspend fun startedWords(): List<DeckTrack>

    /** When the first session of each day began, of those from [since] on. Only finished ones, as for Kurt. */
    @Query(
        """
        SELECT min(startedAt) FROM Session WHERE finishedAt IS NOT NULL AND day BETWEEN :from AND :until
        GROUP BY day HAVING min(startedAt) >= :since
        """,
    )
    abstract suspend fun firstStarts(
        from: Long,
        until: Long,
        since: Long,
    ): List<Long>

    @Query("SELECT * FROM KurtRow")
    abstract suspend fun kurt(): KurtRow?

    @Query("SELECT * FROM KurtRow")
    abstract fun kurtChanges(): Flow<KurtRow?>

    @Upsert
    abstract suspend fun saveKurt(kurt: KurtRow)

    /** The time of the first answer ever given here. */
    @Query("SELECT at FROM Review ORDER BY id LIMIT 1")
    abstract suspend fun firstReviewAt(): Long?

    /** The latest first, without those for known items, which take no time. */
    @Query("SELECT durationMs FROM Review WHERE rating != 'EASY' ORDER BY id DESC LIMIT :count")
    abstract suspend fun lastDurations(count: Int): List<Long>

    /** No answer counts for more than [longest]. */
    @Query("SELECT coalesce(sum(min(durationMs, :longest)), 0) FROM Review WHERE at >= :from AND at < :until")
    abstract suspend fun studiedMs(
        from: Long,
        until: Long,
        longest: Long,
    ): Long

    // For tuning. Tracks with an imported history are left out, because a part of their reviews isn't here.

    /** Without those for known items: a hundred of them say nothing about how the user learns. */
    @Query("SELECT count(*) FROM Review JOIN Track ON Track.id = Review.trackId WHERE NOT Track.imported AND rating != 'EASY'")
    abstract suspend fun tunableReviewCount(): Int

    /** Track by track, in the order in which the answers were given. */
    @Query(
        """
        SELECT Review.trackId, Review.at, Review.rating FROM Review JOIN Track ON Track.id = Review.trackId
        WHERE NOT Track.imported ORDER BY Review.trackId, Review.id
        """,
    )
    abstract suspend fun tunableReviews(): List<GivenAnswer>

    @Query("SELECT * FROM Track WHERE NOT imported AND id IN (SELECT trackId FROM Review)")
    abstract suspend fun tunableTracks(): List<Track>

    @Query("SELECT * FROM Review WHERE trackId = :trackId ORDER BY at, id")
    abstract suspend fun reviews(trackId: Long): List<Review>

    /** For an answer that turned out to be one for a known item. */
    @Query("UPDATE Review SET rating = 'EASY' WHERE id = :id")
    abstract suspend fun markKnown(id: Long)

    @Query("SELECT EXISTS (SELECT 1 FROM Deck)")
    abstract suspend fun hasDeck(): Boolean

    // For imports. Lists of ids must stay under 1000, the limit of older SQLite versions.

    @Query("SELECT * FROM Deck WHERE name = :name ORDER BY id LIMIT 1")
    abstract suspend fun deck(name: String): Deck?

    @Query("SELECT * FROM Deck ORDER BY id")
    abstract suspend fun decks(): List<Deck>

    @Query("UPDATE Deck SET enabled = :enabled WHERE id = :id")
    abstract suspend fun setEnabled(
        id: Long,
        enabled: Boolean,
    )

    @Query("UPDATE Deck SET language = :language WHERE id = :id")
    abstract suspend fun setLanguage(
        id: Long,
        language: String?,
    )

    @Upsert
    abstract suspend fun saveMappings(mappings: List<NoteMapping>)

    @Query("SELECT * FROM NoteMapping")
    abstract suspend fun mappings(): List<NoteMapping>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun saveDeckTypes(types: List<DeckType>)

    /** The note types that cards here were made from. */
    @Query("SELECT DISTINCT noteTypeKey FROM DeckType")
    abstract suspend fun typesInUse(): List<String>

    @Query("SELECT id, sourceKey FROM Item")
    abstract suspend fun itemKeys(): List<ItemKey>

    @Query("SELECT * FROM MergedNote")
    abstract suspend fun mergedNotes(): List<MergedNote>

    /** The next words of a deck after the item with the id [after]. */
    @Query("SELECT id, front, back FROM Item WHERE deckId = :deckId AND kind = 'WORD' AND id > :after ORDER BY id LIMIT 500")
    abstract suspend fun wordPage(
        deckId: Long,
        after: Long,
    ): List<ItemText>

    @Query("SELECT id, front, back FROM Item WHERE id IN (:ids)")
    abstract suspend fun texts(ids: List<Long>): List<ItemText>

    /** -1 for a deck without items. */
    @Query("SELECT coalesce(max(position), -1) FROM Item WHERE deckId = :deckId")
    abstract suspend fun lastPosition(deckId: Long): Int

    @Query("SELECT * FROM Item WHERE id IN (:ids)")
    abstract suspend fun items(ids: List<Long>): List<Item>

    @Query("SELECT * FROM Track WHERE itemId IN (:itemIds)")
    abstract suspend fun tracksOf(itemIds: List<Long>): List<Track>

    /** The ids, in the order of [items]. */
    @Insert
    abstract suspend fun insertItems(items: List<Item>): List<Long>

    @Upsert
    abstract suspend fun saveMergedNotes(notes: List<MergedNote>)

    /** For notes that have become items of their own. */
    @Query("DELETE FROM MergedNote WHERE sourceKey IN (SELECT sourceKey FROM Item)")
    abstract suspend fun deleteSeparatedNotes()

    @Update
    abstract suspend fun updateItems(items: List<Item>)

    @Update
    abstract suspend fun updateTracks(tracks: List<Track>)

    /** The names of all media files that items use. */
    @Query(
        """
        SELECT audio FROM Item WHERE audio IS NOT NULL
        UNION SELECT image FROM Item WHERE image IS NOT NULL
        UNION SELECT gap_audio FROM Item WHERE gap_audio IS NOT NULL
        """,
    )
    abstract suspend fun usedMedia(): List<String>

    @Transaction
    open suspend fun recordAnswer(
        review: Review,
        track: Track,
    ) {
        require(review.trackId == track.id) { "A review of track ${review.trackId} for track ${track.id}" }
        check(updateTrack(track) == 1) { "No track ${track.id}" }
        insertReview(review)
    }

    /** All of them or none. */
    @Transaction
    open suspend fun recordAnswers(
        reviews: List<Review>,
        tracks: List<Track>,
    ) {
        updateTracks(tracks)
        insertReviews(reviews)
    }

    @Insert
    protected abstract suspend fun insertReviews(reviews: List<Review>)

    @Update
    protected abstract suspend fun updateTrack(track: Track): Int

    @Insert
    protected abstract suspend fun insertReview(review: Review)
}

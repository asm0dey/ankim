package io.github.asm0dey.ankim.data

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RoomWarnings
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import io.github.asm0dey.ankim.fsrs.Rating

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

/** Both count tracks. [missed] are those that were wrong at least once. */
data class Score(
    val answered: Int,
    val missed: Int,
)

data class GivenAnswer(
    val trackId: Long,
    val at: Long,
    val rating: Rating,
)

/** Of a Track with its Item. The gap of a gap card is the card itself. */
private const val IS_FOLLOW_UP = "(Track.kind IN ('RECALL', 'FIELD') OR (Track.kind = 'GAP' AND Item.kind = 'WORD'))"

/** The tracks of enabled decks that weren't removed and whose item still has their gap. To be continued with AND. */
private const val STUDY_TRACKS = """
    SELECT Track.*, Item.deckId, Deck.language, Item.front, $IS_FOLLOW_UP AS isFollowUp,
        CASE Track.kind WHEN 'FIELD' THEN Item.extras ELSE '[]' END AS extras
    FROM Track
    JOIN Item ON Item.id = Track.itemId
    JOIN Deck ON Deck.id = Item.deckId
    WHERE Deck.enabled AND NOT Track.removed AND (Track.kind != 'GAP' OR Item.gap_sentence IS NOT NULL)
"""

@Dao
abstract class AnkimDao {
    @Insert
    abstract suspend fun insertDeck(deck: Deck): Long

    /** The deck's items, tracks and reviews go with it. */
    @Query("DELETE FROM Deck WHERE id = :id")
    abstract suspend fun deleteDeck(id: Long)

    @Insert
    abstract suspend fun insertItem(item: Item): Long

    @Query("SELECT * FROM Item WHERE id = :id")
    abstract suspend fun item(id: Long): Item?

    @Insert
    abstract suspend fun insertTracks(tracks: List<Track>)

    @Query("SELECT * FROM Track WHERE itemId = :itemId ORDER BY id")
    abstract suspend fun tracks(itemId: Long): List<Track>

    /** Studied tracks whose time has come. */
    @Query("$STUDY_TRACKS AND Track.dueAt <= :now")
    abstract suspend fun dueTracks(now: Long): List<StudyTrack>

    /** Studied tracks whose time hasn't come yet. */
    @Query("$STUDY_TRACKS AND Track.dueAt > :now")
    abstract suspend fun earlyTracks(now: Long): List<StudyTrack>

    /** Queued tracks that were never studied, without those of items that already began one since [dayStart]. */
    @Query(
        """
        $STUDY_TRACKS AND Track.startedAt IS NULL AND Track.queuedAt IS NOT NULL
        AND Track.itemId NOT IN (SELECT itemId FROM Track WHERE startedAt >= :dayStart AND NOT imported)
        ORDER BY Item.position, Track.id
        """,
    )
    abstract suspend fun freshTracks(dayStart: Long): List<StudyTrack>

    /** Those of the tracks that can still be studied, in any order. */
    @Query("$STUDY_TRACKS AND Track.id IN (:ids)")
    abstract suspend fun studyTracks(ids: List<Long>): List<StudyTrack>

    /** Queues what the first track of a word has opened: of all items, or of one. */
    @Query(
        """
        UPDATE Track SET queuedAt = :now
        WHERE queuedAt IS NULL AND startedAt IS NULL AND kind IN ('RECALL', 'FIELD', 'GAP') AND (:itemId IS NULL OR itemId = :itemId)
        AND EXISTS (
            SELECT 1 FROM Track opener
            WHERE opener.itemId = Track.itemId AND opener.kind = 'UNDERSTAND'
            AND opener.s90 >= CASE Track.kind WHEN 'RECALL' THEN 3 ELSE 7 END
        )
        """,
    )
    abstract suspend fun queueUnlocked(
        now: Long,
        itemId: Long?,
    )

    @Query(
        """
        SELECT Item.deckId, $IS_FOLLOW_UP AS isFollowUp, max(Track.startedAt) AS at
        FROM Track JOIN Item ON Item.id = Track.itemId
        WHERE Track.startedAt < :before AND NOT Track.imported GROUP BY Item.deckId, isFollowUp
        """,
    )
    abstract suspend fun lastStarts(before: Long = Long.MAX_VALUE): List<LastStart>

    @Query(
        """
        SELECT coalesce(sum(NOT $IS_FOLLOW_UP), 0) AS newItems, coalesce(sum($IS_FOLLOW_UP), 0) AS followUps
        FROM Track JOIN Item ON Item.id = Track.itemId
        WHERE Track.startedAt >= :since AND NOT Track.imported
        """,
    )
    abstract suspend fun startedSince(since: Long): Started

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

    @Query("SELECT count(*) FROM Session WHERE finishedAt >= :since")
    abstract suspend fun sessionsFinishedSince(since: Long): Int

    @Query(
        """
        SELECT count(DISTINCT trackId) AS answered, count(DISTINCT CASE rating WHEN 'AGAIN' THEN trackId END) AS missed
        FROM Review WHERE sessionId = :sessionId
        """,
    )
    abstract suspend fun score(sessionId: Long): Score

    @Query("SELECT * FROM KurtRow")
    abstract suspend fun kurt(): KurtRow?

    @Upsert
    abstract suspend fun saveKurt(kurt: KurtRow)

    /** The time of the first answer ever given here. */
    @Query("SELECT at FROM Review ORDER BY id LIMIT 1")
    abstract suspend fun firstReviewAt(): Long?

    /** The latest first. */
    @Query("SELECT durationMs FROM Review ORDER BY id DESC LIMIT :count")
    abstract suspend fun lastDurations(count: Int): List<Long>

    /** No answer counts for more than [longest]. */
    @Query("SELECT coalesce(sum(min(durationMs, :longest)), 0) FROM Review WHERE at >= :from AND at < :until")
    abstract suspend fun studiedMs(
        from: Long,
        until: Long,
        longest: Long,
    ): Long

    // For tuning. Tracks with an imported history are left out, because a part of their reviews isn't here.

    @Query("SELECT count(*) FROM Review JOIN Track ON Track.id = Review.trackId WHERE NOT Track.imported")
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

    // For imports. Lists of ids must stay under 1000, the limit of older SQLite versions.

    @Query("SELECT * FROM Deck WHERE name = :name ORDER BY id LIMIT 1")
    abstract suspend fun deck(name: String): Deck?

    @Query("UPDATE Deck SET language = :language WHERE id = :id")
    abstract suspend fun setLanguage(
        id: Long,
        language: String?,
    )

    @Upsert
    abstract suspend fun saveMappings(mappings: List<NoteMapping>)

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

    @Update
    protected abstract suspend fun updateTrack(track: Track): Int

    @Insert
    protected abstract suspend fun insertReview(review: Review)
}

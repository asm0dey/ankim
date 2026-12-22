package io.github.asm0dey.ankim.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert

data class ItemKey(
    val id: Long,
    val sourceKey: String,
)

data class ItemText(
    val id: Long,
    val front: String,
    val back: String,
)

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

    /** Tracks of enabled decks that are due, the longest waiting first. */
    @Query(
        """
        SELECT Track.* FROM Track
        JOIN Item ON Item.id = Track.itemId
        JOIN Deck ON Deck.id = Item.deckId
        WHERE Deck.enabled AND Track.dueAt <= :now
        ORDER BY Track.dueAt
        """,
    )
    abstract suspend fun dueTracks(now: Long): List<Track>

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
        check(updateTrack(track) == 1) { "No track ${track.id}" }
        insertReview(review)
    }

    @Update
    protected abstract suspend fun updateTrack(track: Track): Int

    @Insert
    protected abstract suspend fun insertReview(review: Review)
}

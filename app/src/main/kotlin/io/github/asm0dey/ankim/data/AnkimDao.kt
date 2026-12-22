package io.github.asm0dey.ankim.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update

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

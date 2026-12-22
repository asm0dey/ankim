package io.github.asm0dey.ankim.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnkimDaoTest {
    private val db =
        Room
            .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AnkimDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    private val dao = db.dao()

    @After
    fun tearDown() = db.close()

    private suspend fun item(
        deck: String = "A1",
        enabled: Boolean = true,
    ): Item {
        val item =
            Item(
                sourceKey = "$deck/Haus",
                deckId = dao.insertDeck(Deck(name = deck, enabled = enabled)),
                kind = ItemKind.WORD,
                front = "Haus",
                back = "house",
                audio = "haus.mp3",
                gender = Gender.N,
                plurals = listOf("Häuser", "a, \"b\"\nc"),
            )
        return item.copy(id = dao.insertItem(item))
    }

    private suspend fun tracks(
        item: Item,
        vararg tracks: Track,
    ): List<Track> {
        dao.insertTracks(tracks.map { it.copy(itemId = item.id) })
        return dao.tracks(item.id)
    }

    private fun review(trackId: Long) = Review(trackId = trackId, at = 100, rating = Rating.GOOD, durationMs = 1200, sessionId = 1)

    @Test
    fun `an item with its tracks comes back unchanged`() =
        runBlocking {
            val item = item()
            val first = Fsrs().next(null, 0f, Rating.GOOD)
            val reviewed =
                Track(
                    kind = TrackKind.UNDERSTAND,
                    memory = first.memory,
                    s90 = first.s90,
                    lastReviewAt = 1,
                    dueAt = 2,
                    queuedAt = 3,
                    startedAt = 4,
                )
            val new = Track(kind = TrackKind.ARTICLE)

            val (storedReviewed, storedNew) = tracks(item, reviewed, new)

            assertEquals(item, dao.item(item.id))
            assertEquals(reviewed.copy(id = storedReviewed.id, itemId = item.id), storedReviewed)
            assertEquals(new.copy(id = storedNew.id, itemId = item.id), storedNew)
            assertNull(storedNew.memory)
        }

    @Test
    fun `recordAnswer saves the review and the track together, or neither`() =
        runBlocking {
            val (track) = tracks(item(), Track(kind = TrackKind.RECALL))
            val answered = track.copy(dueAt = 500, lastReviewAt = 100)

            // The review's insert fails on its foreign key after the track was already updated.
            assertThrows(SQLiteConstraintException::class.java) {
                runBlocking { dao.recordAnswer(review(trackId = track.id + 1), answered) }
            }
            // A track that isn't there must not leave its review behind.
            assertThrows(IllegalStateException::class.java) {
                runBlocking { dao.recordAnswer(review(track.id), answered.copy(id = track.id + 1)) }
            }
            assertEquals(listOf(track), dao.tracks(track.itemId))
            assertEquals(emptyList<Review>(), dao.reviews(track.id))

            dao.recordAnswer(review(track.id), answered)

            assertEquals(listOf(answered), dao.tracks(track.itemId))
            val saved = dao.reviews(track.id).single()
            assertEquals(review(track.id).copy(id = saved.id), saved)
        }

    @Test
    fun `tracks of a disabled deck are not returned as due`() =
        runBlocking {
            val (due) =
                tracks(
                    item("on"),
                    Track(kind = TrackKind.UNDERSTAND, dueAt = 100),
                    Track(kind = TrackKind.RECALL, dueAt = 101),
                    Track(kind = TrackKind.PLURAL),
                )
            tracks(item("off", enabled = false), Track(kind = TrackKind.UNDERSTAND, dueAt = 100))

            assertEquals(listOf(due), dao.dueTracks(now = 100))
        }

    @Test
    fun `deleting a deck deletes its items, tracks and reviews`() =
        runBlocking {
            val gone = item("gone")
            val kept = item("kept")
            val (goneTrack) = tracks(gone, Track(kind = TrackKind.PLAIN))
            val (keptTrack) = tracks(kept, Track(kind = TrackKind.PLAIN))
            dao.recordAnswer(review(goneTrack.id), goneTrack)
            dao.recordAnswer(review(keptTrack.id), keptTrack)

            dao.deleteDeck(gone.deckId)

            assertNull(dao.item(gone.id))
            assertEquals(emptyList<Track>(), dao.tracks(gone.id))
            assertEquals(emptyList<Review>(), dao.reviews(goneTrack.id))
            assertEquals(kept, dao.item(kept.id))
            assertEquals(1, dao.reviews(keptTrack.id).size)
        }
}

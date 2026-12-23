package io.github.asm0dey.ankim.data

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.After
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
                deckId = dao.insertDeck(Deck(name = deck, enabled = enabled, language = "de")),
                kind = ItemKind.WORD,
                position = 7,
                front = "Haus",
                back = "house",
                audio = "haus.mp3",
                extras = listOf(Extra("Article", "das", listOf("die", "das")), Extra("Plural", "a, \"b\"\nc", emptyList())),
                note = "m\tf\nder\tdie",
            )
        return item.copy(id = dao.insertItems(listOf(item)).single())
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
        runBlocking<Unit> {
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
            val new = Track(kind = TrackKind.FIELD, field = "Plural")

            val (storedReviewed, storedNew) = tracks(item, reviewed, new)

            dao.item(item.id) shouldBe item
            storedReviewed shouldBe reviewed.copy(id = storedReviewed.id, itemId = item.id)
            storedNew shouldBe new.copy(id = storedNew.id, itemId = item.id)
            storedNew.memory shouldBe null
        }

    @Test
    fun `a gap comes back whole, and a word without one has none`() =
        runBlocking<Unit> {
            val word = item()
            val gap = Gap("Ich habe […] Katze.", "eine", hint = null, meaning = null, audio = null)
            val gapCard = word.copy(id = 0, sourceKey = "gap", kind = ItemKind.GAP, gap = gap)

            dao.item(dao.insertItems(listOf(gapCard)).single())?.gap shouldBe gap
            dao.item(word.id)?.gap shouldBe null
        }

    @Test
    fun `an item has one track per kind and field`() =
        runBlocking<Unit> {
            val item = item()
            val plural = Track(kind = TrackKind.FIELD, field = "Plural")
            tracks(item, Track(kind = TrackKind.FIELD, field = "Article"), plural) shouldHaveSize 2
            shouldThrow<SQLiteConstraintException> { tracks(item, plural) }
        }

    @Test
    fun `the fields of a mapping come back unchanged`() {
        val fields =
            listOf(
                ExtraField("Article", listOf("der", "die"), beforeWord = true, ignored = emptyList()),
                ExtraField("Plural", emptyList(), beforeWord = false, ignored = listOf("–")),
            )
        Converters().run { toExtraFields(fromExtraFields(fields)) } shouldBe fields
    }

    @Test
    fun `recordAnswer saves the review and the track together, or neither`() =
        runBlocking<Unit> {
            val (track) = tracks(item(), Track(kind = TrackKind.RECALL))
            val answered = track.copy(dueAt = 500, lastReviewAt = 100)

            val (other) = tracks(item("A2"), Track(kind = TrackKind.RECALL))
            dao.recordAnswer(review(other.id).copy(id = 7), other)

            // The review's insert fails on its id after the track was already updated.
            shouldThrow<SQLiteConstraintException> {
                dao.recordAnswer(review(track.id).copy(id = 7), answered)
            }
            shouldThrow<IllegalArgumentException> {
                dao.recordAnswer(review(other.id), answered)
            }
            // A track that isn't there must not leave its review behind.
            shouldThrow<IllegalStateException> {
                dao.recordAnswer(review(trackId = 99), answered.copy(id = 99))
            }
            dao.tracks(track.itemId) shouldBe listOf(track)
            dao.reviews(track.id).shouldBeEmpty()

            dao.recordAnswer(review(track.id), answered)

            dao.tracks(track.itemId) shouldBe listOf(answered)
            val saved = dao.reviews(track.id).single()
            saved shouldBe review(track.id).copy(id = saved.id)
        }

    @Test
    fun `tracks of a disabled deck are not returned as due`() =
        runBlocking<Unit> {
            val (due) =
                tracks(
                    item("on"),
                    Track(kind = TrackKind.UNDERSTAND, dueAt = 100),
                    Track(kind = TrackKind.RECALL, dueAt = 101),
                    Track(kind = TrackKind.FIELD, field = "Plural"),
                )
            tracks(item("off", enabled = false), Track(kind = TrackKind.UNDERSTAND, dueAt = 100))

            dao.dueTracks(now = 100).map { it.track } shouldBe listOf(due)
        }

    @Test
    fun `deleting a deck deletes its items, tracks and reviews`() =
        runBlocking<Unit> {
            val gone = item("gone")
            val kept = item("kept")
            val (goneTrack) = tracks(gone, Track(kind = TrackKind.PLAIN))
            val (keptTrack) = tracks(kept, Track(kind = TrackKind.PLAIN))
            dao.recordAnswer(review(goneTrack.id), goneTrack)
            dao.recordAnswer(review(keptTrack.id), keptTrack)

            dao.deleteDeck(gone.deckId)

            dao.item(gone.id) shouldBe null
            dao.tracks(gone.id).shouldBeEmpty()
            dao.reviews(goneTrack.id).shouldBeEmpty()
            dao.item(kept.id) shouldBe kept
            dao.reviews(keptTrack.id) shouldHaveSize 1
        }
}

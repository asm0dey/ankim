package io.github.asm0dey.ankim.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.session.after
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun `what was known without being asked is new again, except the translation`() =
        runBlocking<Unit> {
            val old = ankimDatabase(context, "old").build()
            val dao = old.dao()
            val deck = dao.insertDeck(Deck(name = "German", enabled = true, language = "de"))

            suspend fun known(
                item: Item,
                kinds: List<TrackKind>,
            ): List<Track> {
                val id = dao.insertItems(listOf(item)).single()
                dao.insertTracks(kinds.map { Track(itemId = id, kind = it, queuedAt = 0) })
                val easy = Fsrs().next(null, 0f, Rating.EASY)
                val tracks = dao.tracks(id).map { it.after(easy, 5, Rating.EASY).copy(startedAt = 5) }
                dao.recordAnswers(tracks.map { Review(0, it.id, 5, Rating.EASY, durationMs = 0, sessionId = 1) }, tracks)
                return tracks
            }

            val word = Item(sourceKey = "a", deckId = deck, kind = ItemKind.WORD, position = 0, front = "Hund", back = "dog")
            val (understand, recall, article, gap) =
                known(word, listOf(TrackKind.UNDERSTAND, TrackKind.RECALL, TrackKind.FIELD, TrackKind.GAP))
            val gapCard = known(word.copy(sourceKey = "b", kind = ItemKind.GAP), listOf(TrackKind.GAP)).single()
            // This one was asked since.
            dao.recordAnswer(Review(0, gap.id, 9, Rating.GOOD, durationMs = 1_000, sessionId = 2), gap)
            old.close()
            SQLiteDatabase
                .openDatabase(context.getDatabasePath("old").path, null, SQLiteDatabase.OPEN_READWRITE)
                .use { it.version = 2 }

            val new = ankimDatabase(context, "old").build()
            new.dao().tracks(understand.itemId) shouldBe
                listOf(understand, recall, Track(id = article.id, itemId = article.itemId, kind = TrackKind.FIELD), gap)
            new.dao().tracks(gapCard.itemId) shouldBe listOf(gapCard)
            listOf(understand, recall, article, gap, gapCard).map { new.dao().reviews(it.id).size } shouldBe listOf(1, 1, 0, 2, 1)
            new.close()
        }
}

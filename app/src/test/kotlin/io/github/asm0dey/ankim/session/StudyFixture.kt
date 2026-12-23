package io.github.asm0dey.ankim.session

import android.content.Context
import android.database.sqlite.SQLiteFullException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Review
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import kotlinx.coroutines.flow.first
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class TestClock(
    var now: Instant = Instant.parse("2026-03-02T18:00:00Z"),
    var place: ZoneId = ZoneOffset.UTC,
) : Clock() {
    override fun instant() = now

    override fun getZone() = place

    override fun withZone(zone: ZoneId) = error("Not needed")

    fun pass(time: Duration) {
        now += time
    }
}

/** An empty database with settings and a clock, and invented decks to put in. */
class StudyFixture : ExternalResource() {
    private val temp = TemporaryFolder()
    val clock = TestClock()
    lateinit var db: AnkimDatabase
    lateinit var settings: Settings
    val dao get() = db.dao()

    override fun before() {
        temp.create()
        db =
            Room
                .inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AnkimDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        settings = Settings(PreferenceDataStoreFactory.create { File(temp.root, "test.preferences_pb") })
    }

    override fun after() {
        db.close()
        temp.delete()
    }

    fun runner(canSpeak: (String?) -> Boolean = { false }) =
        SessionRunner(db, { Fsrs(settings.fsrsParameters.first()) }, settings, clock) { item, language ->
            item.audio != null ||
                canSpeak(language)
        }

    /** Nothing can be saved in the settings any more: something is in the way of the new file. */
    fun blockSettings() = File(temp.root, "test.preferences_pb.tmp/in the way").mkdirs()

    /** Makes the phone full, with the last answers that fit. Returns what frees it again. */
    suspend fun fillPhone(track: Track): () -> Unit {
        val database = db.openHelper.writableDatabase
        database.setMaximumSize(database.pageSize)
        val session = dao.lastSession()!!.id
        try {
            while (true) dao.recordAnswer(Review(0, track.id, clock.millis(), Rating.GOOD, 100_000, session), track)
        } catch (_: SQLiteFullException) {
            return { database.setMaximumSize(1L shl 30) }
        }
    }

    /** SQLite refuses this [change] from now on, such as "INSERT ON Review". Returns what allows it again. */
    fun refuse(change: String): () -> Unit {
        val database = db.openHelper.writableDatabase
        database.execSQL("CREATE TEMP TRIGGER refused BEFORE $change BEGIN SELECT RAISE(ABORT, 'refused'); END")
        return { database.execSQL("DROP TRIGGER refused") }
    }

    suspend fun deck(
        name: String,
        language: String? = null,
    ): Long = dao.insertDeck(Deck(name = name, enabled = true, language = language))

    suspend fun add(
        item: Item,
        tracks: List<Track>,
    ): Item {
        val saved = item.copy(id = dao.insertItems(listOf(item)).single())
        dao.insertTracks(tracks.map { it.copy(itemId = saved.id) })
        return saved
    }

    /** As the importer writes a word: only the first track is queued. */
    suspend fun word(
        deckId: Long,
        front: String,
        position: Int = 0,
        extras: List<Extra> = emptyList(),
        gap: Gap? = null,
        change: (Track) -> Track = { it },
    ): Item =
        add(
            Item(
                sourceKey = "$deckId/$front/$position",
                deckId = deckId,
                kind = ItemKind.WORD,
                position = position,
                front = front,
                back = "meaning of $front",
                extras = extras,
                gap = gap,
            ),
            listOf(Track(kind = TrackKind.UNDERSTAND, queuedAt = 0), Track(kind = TrackKind.RECALL))
                .plus(
                    extras.map { Track(kind = TrackKind.FIELD, field = it.name) } + listOfNotNull(gap?.let { Track(kind = TrackKind.GAP) }),
                ).map(change),
        )

    suspend fun words(
        deckId: Long,
        count: Int,
        change: (Track) -> Track = { it },
    ): List<Item> = List(count) { word(deckId, "word$it", it, change = change) }

    /** A deck that took all the new cards of today, and was switched off then. */
    suspend fun useUpNewCards() {
        val deck = deck("Used up")
        words(deck, 9) { if (it.kind == TrackKind.UNDERSTAND) it.copy(startedAt = clock.millis()) else it }
        dao.setEnabled(deck, false)
    }

    suspend fun gapCard(
        deckId: Long,
        position: Int,
    ): Item =
        add(
            Item(
                sourceKey = "$deckId/gap/$position",
                deckId = deckId,
                kind = ItemKind.GAP,
                position = position,
                front = "Veo […] casa $position",
                back = "la",
                gap = Gap("Veo […] casa $position", "la", null, null, null),
            ),
            listOf(Track(kind = TrackKind.GAP, queuedAt = 0)),
        )

    suspend fun track(
        item: Item,
        kind: TrackKind,
        field: String = "",
    ) = dao.tracks(item.id).single { it.kind == kind && it.field == field }
}

/** Marks the next [count] items as known, in as many sessions as it takes. The last one stays open. */
suspend fun SessionRunner.know(count: Int) {
    var state = startOrResume(Mode.PRACTICE)
    repeat(count) {
        if (state.exercise == null) {
            finish()
            state = startOrResume(Mode.PRACTICE)
        }
        state = know()
    }
}

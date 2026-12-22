package io.github.asm0dey.ankim.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Review
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.fsrs.Rating.AGAIN
import io.github.asm0dey.ankim.fsrs.Rating.GOOD
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import kotlin.random.Random

private const val DAY = 86_400_000L
private val articles = listOf("der", "die", "das")

@RunWith(AndroidJUnit4::class)
class SessionRunnerTest {
    @get:Rule
    val study = StudyFixture()
    private val clock = study.clock
    private val dao get() = study.dao
    private val now get() = clock.millis()

    private val SessionState.trackId get() = exercise.shouldNotBeNull().trackId

    private suspend fun SessionRunner.right() = answer(GOOD, 12_000).also { clock.pass(Duration.ofSeconds(12)) }

    private suspend fun SessionRunner.wrong() = answer(AGAIN, 12_000).also { clock.pass(Duration.ofSeconds(12)) }

    /** The items asked, in order. */
    private suspend fun SessionRunner.finishAll(
        start: SessionState,
        rating: () -> Rating = { GOOD },
    ): List<Item> {
        val asked = mutableListOf<Item>()
        var state = start
        while (state.exercise != null) {
            asked += state.item.shouldNotBeNull()
            state = answer(rating(), 12_000)
            clock.pass(Duration.ofSeconds(12))
        }
        return asked
    }

    /** A track studied [days] ago that was due [late] days ago. */
    private fun Track.studied(
        days: Int = 10,
        late: Int = 1,
        s90: Float = 9f,
    ): Track {
        val memory = Fsrs().next(null, 0f, GOOD).memory
        return copy(memory = memory, s90 = s90, lastReviewAt = now - days * DAY, startedAt = now - days * DAY, dueAt = now - late * DAY)
    }

    @Test
    fun `a wrong answer comes back until it is right, and every answer counts`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 3)
            val runner = study.runner()
            val first = runner.startOrResume(Mode.PRACTICE)
            first.done to first.total shouldBe (0 to 3)

            val second = runner.wrong()
            second.trackId shouldNotBe first.trackId
            second.done to second.total shouldBe (0 to 3)
            val afterOne = dao.studyTracks(listOf(first.trackId)).single().track

            runner.right().done shouldBe 1
            val last = runner.right()
            last.trackId shouldBe first.trackId
            last.done to last.total shouldBe (2 to 3)

            // The only one left may come right again.
            runner.wrong().trackId shouldBe first.trackId
            val end = runner.right()
            end shouldBe SessionState(null, null, 3, 3)

            dao.reviews(first.trackId).map { it.rating } shouldContainExactly listOf(AGAIN, AGAIN, GOOD)
            val track = dao.studyTracks(listOf(first.trackId)).single().track
            afterOne.memory.shouldNotBeNull()
            track.memory shouldNotBe afterOne.memory
            track.startedAt shouldBe afterOne.lastReviewAt
            track.lastReviewAt shouldBe now - 12_000
            track.dueAt.shouldNotBeNull() shouldBeGreaterThan now
        }

    @Test
    fun `another runner goes on with the same exercise`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 9)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE).total shouldBe 9
            repeat(4) { runner.right() }
            val state = runner.right()
            state.done shouldBe 5
            state.exercise.shouldBeInstanceOf<Exercise.Pick>()

            study.runner().startOrResume(Mode.PRACTICE) shouldBe state
        }

    @Test
    fun `the options change places when a question comes back`() =
        runBlocking<Unit> {
            val deck = study.deck("A")
            study.words(deck, 60)
            val runner = study.runner()
            var state = runner.startOrResume(Mode.PRACTICE)
            repeat(8) { state = runner.right() }
            val options =
                List(5) {
                    state.exercise
                        .shouldBeInstanceOf<Exercise.Pick>()
                        .options
                        .also { state = runner.wrong() }
                }
            options.toSet().size shouldBeGreaterThan 1
        }

    @Test
    fun `a session of an earlier study day is dropped, and its answers stay`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 9)
            val runner = study.runner()
            val first = runner.startOrResume(Mode.PRACTICE)
            runner.right()

            // The next day begins at 04:00.
            clock.now = Instant.parse("2026-03-03T03:59:00Z")
            study.runner().startOrResume(Mode.PRACTICE).done shouldBe 1
            clock.now = Instant.parse("2026-03-03T04:00:00Z")
            val state = study.runner().startOrResume(Mode.PRACTICE)

            state.done shouldBe 0
            dao.reviews(first.trackId) shouldHaveSize 1
        }

    @Test
    fun `switching to Flip keeps the remaining tracks`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 5)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE)
            val before = runner.right()
            val plan = dao.lastSession().shouldNotBeNull().plan

            val after = runner.switchMode(Mode.FLIP)

            after.exercise.shouldBeInstanceOf<Exercise.Flip>().trackId shouldBe before.trackId
            after.done to after.total shouldBe (1 to 5)
            dao.lastSession() shouldBe dao.lastSession()?.copy(mode = Mode.FLIP, plan = plan)
            // Starting in the other mode does the same.
            study
                .runner()
                .startOrResume(Mode.PRACTICE)
                .exercise
                .shouldBeInstanceOf<Exercise.Pick>()
                .trackId shouldBe before.trackId
        }

    @Test
    fun `a clock set back gives no negative days`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 1) { it.studied(days = 0, late = 1) }
            clock.pass(Duration.ofHours(-5))
            val before = dao.dueTracks(now).first { it.track.kind == TrackKind.UNDERSTAND }.track
            val runner = study.runner()
            val state = runner.startOrResume(Mode.PRACTICE)
            runner.answer(GOOD, -5)

            val track = dao.studyTracks(listOf(state.trackId)).single().track
            track.memory shouldBe Fsrs().next(before.memory, 0f, GOOD).memory
            track.lastReviewAt shouldBe now
            dao.reviews(track.id).single().durationMs shouldBe 0
        }

    @Test
    fun `a track taken out of use is skipped, and only then the total shrinks`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 4)
            val runner = study.runner()
            val shown = runner.startOrResume(Mode.PRACTICE)
            val track = dao.studyTracks(listOf(shown.trackId)).single().track
            dao.updateTracks(listOf(track.copy(removed = true)))

            // It was on the screen, so this answer is for nothing.
            val next = runner.right()
            next.trackId shouldNotBe shown.trackId
            next.done to next.total shouldBe (0 to 3)
            dao.reviews(track.id).shouldBeEmpty()

            // One that was finished stays counted.
            val done = next.trackId
            runner.right()
            dao.updateTracks(
                listOf(
                    dao
                        .studyTracks(listOf(done))
                        .single()
                        .track
                        .copy(removed = true),
                ),
            )
            val state = study.runner().startOrResume(Mode.PRACTICE)
            state.done to state.total shouldBe (1 to 3)
        }

    @Test
    fun `an answer keeps what an import changed on the track`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 2)
            val runner = study.runner()
            val id = runner.startOrResume(Mode.PRACTICE).trackId
            val seeded =
                dao
                    .studyTracks(listOf(id))
                    .single()
                    .track
                    .studied()
                    .copy(imported = true)
            dao.updateTracks(listOf(seeded))

            runner.answer(GOOD, 1)

            val track = dao.studyTracks(listOf(id)).single().track
            track.imported shouldBe true
            track.startedAt shouldBe seeded.startedAt
            track.memory shouldBe Fsrs().next(seeded.memory, 10f, GOOD).memory
        }

    @Test
    fun `a double tap records one answer`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 9)
            val runner = study.runner()
            val first = runner.startOrResume(Mode.PRACTICE)

            val states = List(5) { async { runner.answer(GOOD, 1) } }.awaitAll()

            states.toSet() shouldHaveSize 1
            states.first().done shouldBe 1
            dao.reviews(first.trackId) shouldHaveSize 1
            dao.lastDurations(100) shouldHaveSize 1
            // Also when the calls come from other threads or another runner.
            val other = study.runner()
            other.startOrResume(Mode.PRACTICE)
            withContext(Dispatchers.Default) { listOf(runner, other).map { async { it.answer(GOOD, 1) } }.awaitAll() }
            dao.lastDurations(100) shouldHaveSize 2
        }

    @Test
    fun `finishing grows Kurt once a day, and once per session`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 30)
            val runner = study.runner()
            shouldThrow<IllegalStateException> { runner.finish() }
            val start = runner.startOrResume(Mode.PRACTICE)
            shouldThrow<IllegalStateException> { runner.finish() }
            runner.wrong()
            shouldThrow<IllegalStateException> { runner.finish() }
            runner.finishAll(runner.startOrResume(Mode.PRACTICE))

            // The app can be killed right before finishing.
            study.runner().startOrResume(Mode.PRACTICE) shouldBe SessionState(null, null, start.total, start.total)
            val end = runner.finish()
            end.growth.grew.shouldBeTrue()
            end.growth.after.length shouldBe 1
            end.answered to end.missed shouldBe (start.total to 1)
            end.sessionsLeftInPlan shouldBe 3

            clock.pass(Duration.ofDays(1))
            runner
                .finish()
                .growth.grew
                .shouldBeFalse()
            clock.pass(Duration.ofDays(-1))

            runner.finishAll(runner.startOrResume(Mode.FLIP))
            val second = runner.finish()
            second.growth.grew.shouldBeFalse()
            second.sessionsLeftInPlan shouldBe 2
            dao.kurt()?.length shouldBe 1

            clock.pass(Duration.ofDays(1))
            runner.finishAll(runner.startOrResume(Mode.PRACTICE))
            runner
                .finish()
                .growth.after.length shouldBe 2
        }

    @Test
    fun `an empty session can't be finished, and makes way for the first deck`() =
        runBlocking<Unit> {
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE) shouldBe SessionState(null, null, 0, 0)
            shouldThrow<IllegalStateException> { runner.finish() }
            dao.kurt().shouldBeNull()

            study.words(study.deck("A"), 2)
            runner.startOrResume(Mode.PRACTICE).total shouldBe 2
        }

    @Test
    fun `a word opens its other tracks as it gets stronger, and starts one a day`() =
        runBlocking<Unit> {
            val extras = listOf(Extra("Article", "das", articles), Extra("Plural", "Häuser", emptyList()))
            val gap = Gap("Im […] ist es warm.", "Haus", null, null, null)
            val word = study.word(study.deck("A"), "das Haus", extras = extras, gap = gap)
            val queued = suspend { dao.tracks(word.id).filter { it.kind != TrackKind.UNDERSTAND && it.queuedAt != null }.map { it.kind } }
            val runner = study.runner()

            runner.startOrResume(Mode.PRACTICE)
            runner.wrong()
            study.track(word, TrackKind.UNDERSTAND).s90 shouldBeLessThan 3f
            queued().shouldBeEmpty()

            dao.updateTracks(listOf(study.track(word, TrackKind.UNDERSTAND).copy(memory = null)))
            runner.right()
            study.track(word, TrackKind.UNDERSTAND).s90 shouldBeLessThan 7f
            queued() shouldContainExactly listOf(TrackKind.RECALL)
            runner.finish()
            // Not on the same day: what comes is the same track, early.
            study
                .runner()
                .startOrResume(Mode.PRACTICE)
                .trackId shouldBe study.track(word, TrackKind.UNDERSTAND).id

            clock.pass(Duration.ofDays(5))
            val state = runner.startOrResume(Mode.PRACTICE)
            state.total shouldBe 1
            state.trackId shouldBe study.track(word, TrackKind.UNDERSTAND).id
            runner.right()
            queued() shouldContainExactlyInAnyOrder listOf(TrackKind.RECALL, TrackKind.FIELD, TrackKind.FIELD, TrackKind.GAP)
        }

    @Test
    fun `imported words that are strong enough open their tracks, one of each a day`() =
        runBlocking<Unit> {
            val deck = study.deck("A")
            study.settings.setDailyMinutes(30)
            val words =
                List(10) { at ->
                    study.word(deck, "das Wort$at", at, listOf(Extra("Article", "das", articles))) { track ->
                        if (track.kind == TrackKind.UNDERSTAND) track.studied(late = -5).copy(imported = true) else track
                    }
                }
            val runner = study.runner()

            val asked = runner.finishAll(runner.startOrResume(Mode.PRACTICE))

            // A third of 18. The other words are reviewed early.
            asked.take(6).map { it.id } shouldContainExactly words.take(6).map { it.id }
            asked shouldHaveSize 10
            dao.startedSince(0).run { total to grammar } shouldBe (6 to 6)
            words.take(6).forEach { word -> dao.tracks(word.id).count { it.startedAt != null } shouldBe 2 }
            runner.finish()

            clock.pass(Duration.ofDays(1))
            val again = runner.finishAll(runner.startOrResume(Mode.PRACTICE)).map { it.id }
            again.toSet() shouldHaveSize again.size
        }

    @Test
    fun `decks take turns, also when only one new item a day is allowed`() =
        runBlocking<Unit> {
            val (big, small) = listOf(study.deck("Big"), study.deck("Small"))
            // Inserted out of order.
            val words = (0 until 40).reversed().map { study.word(big, "word$it", it) }.reversed()
            val gaps = (0 until 40).reversed().map { study.gapCard(small, it) }.reversed()
            val runner = study.runner()

            val first = runner.finishAll(runner.startOrResume(Mode.PRACTICE))

            first.map { it.id } shouldContainExactlyInAnyOrder (words.take(5) + gaps.take(4)).map { it.id }
            dao.startedSince(0).run { total to grammar } shouldBe (9 to 0)

            // Hardly anything was studied since, so the limit is 1.
            val new =
                List(4) { day ->
                    clock.now = Instant.parse("2026-03-20T18:00:00Z") + Duration.ofDays(day.toLong())
                    val before = dao.startedSince(0).total
                    runner.finishAll(runner.startOrResume(Mode.PRACTICE)).also { dao.startedSince(0).total shouldBeLessThan before + 3 }
                    runner.finish()
                    dao.decksByLastStart().last()
                }
            new.toSet() shouldBe setOf(big, small)
        }

    @Test
    fun `items with the same front are never in one session`() =
        runBlocking<Unit> {
            val (one, two) = listOf(study.deck("One"), study.deck("Two"))
            study.word(one, "la casa")
            study.word(two, "la casa")
            study.word(two, "el perro", position = 1)

            val runner = study.runner()
            runner.finishAll(runner.startOrResume(Mode.PRACTICE)).map { it.front } shouldContainExactlyInAnyOrder
                listOf("la casa", "el perro")
        }

    @Test
    fun `what can't be asked is never planned`() =
        runBlocking<Unit> {
            val deck = study.deck("A")
            val off = study.deck("Off")
            val all = { track: Track -> track.studied() }
            val word = study.word(deck, "Haus", extras = listOf(Extra("Plural", "Häuser", emptyList())), change = all)
            // An import took away the extra and the gap.
            val changed =
                study.word(
                    deck,
                    "Baum",
                    1,
                    listOf(Extra("Plural", "Bäume", emptyList())),
                    Gap("Der […] ist hoch.", "Baum", null, null, null),
                    all,
                )
            dao.updateItems(listOf(changed.copy(extras = emptyList(), gap = null)))
            dao.updateTracks(listOf(study.track(word, TrackKind.RECALL).copy(removed = true)))
            study.word(off, "Hund", change = all)
            study.db.openHelper.writableDatabase
                .execSQL("UPDATE Deck SET enabled = 0 WHERE id = $off")

            dao.dueTracks(now).filter { it.hasQuestion }.map { it.front to it.track.kind } shouldContainExactlyInAnyOrder
                listOf(
                    "Haus" to TrackKind.UNDERSTAND,
                    "Haus" to TrackKind.FIELD,
                    "Baum" to TrackKind.UNDERSTAND,
                    "Baum" to TrackKind.RECALL,
                )
            study.runner().startOrResume(Mode.PRACTICE).total shouldBe 2
        }

    @Test
    fun `after 30 days away there is one session of the usual size, without new items`() =
        runBlocking<Unit> {
            val deck = study.deck("A")
            study.words(deck, 700) { track ->
                if (track.kind == TrackKind.UNDERSTAND) track.studied(days = 40, late = 30) else track
            }
            study.words(study.deck("New"), 10)
            // The user has answered before.
            val track = dao.dueTracks(now).first().track
            dao.recordAnswer(Review(trackId = track.id, at = now - 40 * DAY, rating = GOOD, durationMs = 12_000, sessionId = 1), track)

            val runner = study.runner()
            val state = runner.startOrResume(Mode.PRACTICE)

            state.total shouldBe 20
            study.settings.newItemsPaused.first() shouldBe true
            runner.finishAll(state)
            dao.startedSince(now - DAY).total shouldBe 0
        }

    @Test
    fun `60 days with one session a day leave no pile`() =
        runBlocking<Unit> {
            val random = Random(1)
            val words = study.deck("Words")
            repeat(400) { at ->
                study.word(words, "das Wort$at", at, listOf(Extra("Article", "das", articles), Extra("Plural", "Worte$at", emptyList())))
            }
            val gaps = study.deck("Gaps")
            repeat(200) { study.gapCard(gaps, it) }
            val runner = study.runner()
            val new = mutableListOf<Int>()
            repeat(60) {
                val dayStart = now
                runner.finishAll(runner.startOrResume(Mode.PRACTICE)) { if (random.nextInt(10) == 0) AGAIN else GOOD }
                runner.finish()
                new += dao.startedSince(dayStart).total
                clock.now = Instant.ofEpochMilli(dayStart + DAY)
            }

            dao.dueTracks(now).size shouldBeLessThan 40
            // Sessions keep their size, and so there is time for new items until the end.
            new.takeLast(7).sum() shouldBeGreaterThan 13
            dao.kurt()?.length shouldBe 60
        }
}

package io.github.asm0dey.ankim.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Review
import io.github.asm0dey.ankim.data.Started
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.fsrs.Rating.AGAIN
import io.github.asm0dey.ankim.fsrs.Rating.EASY
import io.github.asm0dey.ankim.fsrs.Rating.GOOD
import io.github.asm0dey.ankim.kurt.studyDay
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.floats.plusOrMinus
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
import java.time.ZoneId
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

    private suspend fun startedSince(from: Long) = dao.startedBetween(from, Long.MAX_VALUE)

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
            first.canFinish.shouldBeFalse()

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
            end shouldBe SessionState(null, null, 3, 3, canKnow = false, canFinish = true)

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
    fun `what was done while the clock was ahead uses up no other day`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 40)
            val runner = study.runner()
            clock.pass(Duration.ofDays(14))
            runner.finishAll(runner.startOrResume(Mode.PRACTICE)) shouldHaveSize 9
            runner.finish().sessionsLeftInPlan shouldBe 3

            clock.pass(Duration.ofDays(-14))
            runner.finishAll(runner.startOrResume(Mode.PRACTICE))
            // The limit is 9. The words begun ahead have follow-ups, which take turns with the new ones.
            dao.startedBetween(0, now + DAY) shouldBe Started(newItems = 5, followUps = 4)
            runner.finish().sessionsLeftInPlan shouldBe 3

            // But today's own do count.
            runner.finishAll(runner.startOrResume(Mode.PRACTICE))
            runner.finish().sessionsLeftInPlan shouldBe 2
        }

    @Test
    fun `an item begun while the clock was ahead can go on today`() =
        runBlocking<Unit> {
            study.word(study.deck("A"), "word") { if (it.kind == TrackKind.UNDERSTAND) it.studied(days = -14, late = -20) else it }

            val state = study.runner().startOrResume(Mode.PRACTICE)

            dao
                .studyTracks(listOf(state.trackId))
                .single()
                .track.kind shouldBe TrackKind.RECALL
        }

    @Test
    fun `a deck studied while the clock was ahead keeps its turn`() =
        runBlocking<Unit> {
            val (first, second) = listOf(study.deck("A"), study.deck("B"))
            for ((deck, days) in listOf(first to -14, second to 1)) {
                study.word(deck, "begun$deck") { if (it.kind == TrackKind.UNDERSTAND) it.studied(days, late = -20, s90 = 2f) else it }
                study.word(deck, "new$deck", 1)
            }

            // Enough for one new item.
            study.settings.setDailyMinutes(2)
            val runner = study.runner()

            val asked = runner.finishAll(runner.startOrResume(Mode.PRACTICE)).map { it.front }

            asked.filter { it.startsWith("new") } shouldBe listOf("new$first")
        }

    @Test
    fun `the study day keeps its limit in the hour that daylight saving adds`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 40)
            clock.place = ZoneId.of("Europe/Berlin")
            // 03:10 in winter time. The day began 24 hours and 10 minutes ago, and has 50 minutes left.
            clock.now = Instant.parse("2026-10-25T02:10:00Z")
            val runner = study.runner()
            val before = runner.finishAll(runner.startOrResume(Mode.PRACTICE))
            runner.finish().sessionsLeftInPlan shouldBe 3

            // A new day would begin with 9 again.
            before shouldHaveSize 9
            runner.finishAll(runner.startOrResume(Mode.PRACTICE)) shouldHaveSize 18
            runner.finish().sessionsLeftInPlan shouldBe 2
        }

    @Test
    fun `after a long break another deck still brings new items`() =
        runBlocking<Unit> {
            study.words(study.deck("Old"), 9)
            val runner = study.runner()
            runner.finishAll(runner.startOrResume(Mode.PRACTICE))
            runner.finish()
            clock.pass(Duration.ofDays(60))
            runner.startOrResume(Mode.PRACTICE).total shouldBe 9
            study.settings.newItemsPaused
                .first()
                .shouldBeTrue()

            study.db.openHelper.writableDatabase
                .execSQL("UPDATE Deck SET enabled = 0")
            study.words(study.deck("New"), 9)

            runner.startOrResume(Mode.PRACTICE).total shouldBe 1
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
            study.runner().startOrResume(Mode.PRACTICE) shouldBe
                SessionState(null, null, start.total, start.total, canKnow = false, canFinish = true)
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
            runner.startOrResume(Mode.PRACTICE) shouldBe SessionState(null, null, 0, 0, canKnow = false, canFinish = false)
            shouldThrow<IllegalStateException> { runner.finish() }
            dao.kurt().shouldBeNull()

            study.words(study.deck("A"), 2)
            runner.startOrResume(Mode.PRACTICE).total shouldBe 2
        }

    @Test
    fun `it knows whether there is anything to study today`() =
        runBlocking<Unit> {
            val runner = study.runner()
            runner.today() shouldBe Today.NOTHING
            study.useUpNewCards()
            runner.today() shouldBe Today.NOTHING
            val deck = study.deck("Next")
            study.words(deck, 2)
            runner.today() shouldBe Today.NEW_TOMORROW
            runner.startOrResume(Mode.PRACTICE).total shouldBe 0
            clock.pass(Duration.ofDays(1))
            runner.today() shouldBe Today.EXERCISES
            dao.setEnabled(deck, false)
            runner.today() shouldBe Today.NOTHING
        }

    @Test
    fun `asking what there is to study today writes nothing, but counts what a word has opened`() =
        runBlocking<Unit> {
            val item =
                study.word(study.deck("A"), "a") {
                    if (it.kind != TrackKind.UNDERSTAND) return@word it
                    it.copy(startedAt = 1, lastReviewAt = 1, dueAt = Long.MAX_VALUE, s90 = 3f)
                }
            val before = dao.tracks(item.id)
            study.runner().today() shouldBe Today.EXERCISES
            dao.tracks(item.id) shouldBe before
            study.runner().startOrResume(Mode.PRACTICE).total shouldBe 1
        }

    @Test
    fun `a session that only has to be finished is something to do today`() =
        runBlocking<Unit> {
            val runner = study.runner()
            val deck = study.deck("A")
            study.words(deck, 1)
            runner.startOrResume(Mode.PRACTICE)
            runner.right().canFinish shouldBe true
            dao.setEnabled(deck, false)
            runner.today() shouldBe Today.EXERCISES
            runner.finish()
            runner.today() shouldBe Today.NOTHING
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
            // Not on the same day.
            study
                .runner()
                .startOrResume(Mode.PRACTICE)
                .exercise
                .shouldBeNull()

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

            asked.map { it.id } shouldContainExactlyInAnyOrder words.map { it.id }
            startedSince(0) shouldBe Started(newItems = 0, followUps = 10)
            words.forEach { word -> dao.tracks(word.id).count { it.startedAt != null } shouldBe 2 }
            runner.finish()

            clock.pass(Duration.ofDays(1))
            val again = runner.finishAll(runner.startOrResume(Mode.PRACTICE)).map { it.id }
            again.toSet() shouldHaveSize again.size
        }

    @Test
    fun `decks take turns, also when only one new item a day is allowed`() =
        runBlocking<Unit> {
            val (big, small) = listOf(study.deck("Big"), study.deck("Small"))
            val words = List(40) { study.word(big, "word$it", it).id }
            val gaps = List(40) { study.gapCard(small, it).id }
            val runner = study.runner()

            val first = runner.finishAll(runner.startOrResume(Mode.PRACTICE))

            first.count { it.id in words } to first.count { it.id in gaps } shouldBe (5 to 4)
            startedSince(0) shouldBe Started(newItems = 9, followUps = 0)

            // Hardly anything was studied since, so the limit is 1.
            val new =
                List(4) { day ->
                    clock.now = Instant.parse("2026-03-20T18:00:00Z") + Duration.ofDays(day.toLong())
                    val before = startedSince(0).newItems
                    runner.finishAll(runner.startOrResume(Mode.PRACTICE)).also { startedSince(0).newItems shouldBeLessThan before + 3 }
                    runner.finish()
                    dao.lastStarts(Long.MAX_VALUE).maxBy { it.at }.deckId
                }
            new.toSet() shouldBe setOf(big, small)
        }

    /** Words whose other tracks wait, new words, and enough reviews to leave only 5 places for them in a session. */
    private suspend fun everythingWaits(vararg decks: Long) {
        val extras = listOf(Extra("Article", "das", articles))
        for (deck in decks) {
            repeat(20) { at ->
                study.word(deck, "das Alte$deck-$at", at, extras) { track ->
                    if (track.kind == TrackKind.UNDERSTAND) track.studied(late = -50).copy(imported = true) else track
                }
            }
            repeat(20) { study.word(deck, "das Neue$deck-$it", 100 + it, extras) }
        }
        repeat(60) { at ->
            study.word(decks.first(), "das Schwache$at", 200 + at, extras) { track ->
                if (track.kind == TrackKind.UNDERSTAND) track.studied(s90 = 2.9f).copy(imported = true) else track
            }
        }
    }

    @Test
    fun `new items and follow-ups share the day, also when a session has only 1 or 2 places left`() =
        runBlocking<Unit> {
            everythingWaits(study.deck("A"))
            val runner = study.runner()
            // The limits are 6, 7 and 9.
            val days =
                listOf(10, 12, 15).map { minutes ->
                    study.settings.setDailyMinutes(minutes)
                    val dayStart = now
                    // Every day begins with 60 reviews.
                    study.db.openHelper.writableDatabase
                        .execSQL("UPDATE Track SET dueAt = 1 WHERE imported AND itemId IN (SELECT id FROM Item WHERE position >= 200)")
                    val sessions =
                        List(3) {
                            val start = now
                            runner.finishAll(runner.startOrResume(Mode.PRACTICE))
                            runner.finish()
                            startedSince(start).run { newItems + followUps }
                        }
                    (sessions to startedSince(dayStart)).also { clock.now = Instant.ofEpochMilli(dayStart + DAY) }
                }

            // So many follow-ups wait that two of them come after each new item, also from one day to the next.
            days[0] shouldBe (listOf(5, 1, 0) to Started(2, 4))
            days[1] shouldBe (listOf(5, 2, 0) to Started(3, 4))
            days[2] shouldBe (listOf(5, 4, 0) to Started(3, 6))
        }

    @Test
    fun `with one new track a day new items and follow-ups take turns, and so do decks`() =
        runBlocking<Unit> {
            val decks = listOf(study.deck("A"), study.deck("B"))
            everythingWaits(*decks.toLongArray())
            // The user began long ago and has hardly studied since.
            val track = dao.dueTracks(now).first().track
            dao.recordAnswer(Review(trackId = track.id, at = now - 40 * DAY, rating = GOOD, durationMs = 1, sessionId = 1), track)
            // Reviews would pause new tracks.
            study.db.openHelper.writableDatabase
                .execSQL("UPDATE Track SET dueAt = ${now + 90 * DAY} WHERE dueAt IS NOT NULL")
            val runner = study.runner()

            val days =
                List(8) {
                    val dayStart = now
                    var state = runner.startOrResume(Mode.PRACTICE)
                    while (state.exercise != null) state = runner.answer(GOOD, 1)
                    runner.finish()
                    clock.now = Instant.ofEpochMilli(dayStart + DAY)
                    val lastNewItem =
                        dao
                            .lastStarts(Long.MAX_VALUE)
                            .filter { !it.isFollowUp }
                            .maxByOrNull { it.at }
                            ?.deckId
                    startedSince(dayStart) to lastNewItem
                }

            days.map { it.first } shouldBe List(8) { if (it % 3 == 0) Started(1, 0) else Started(0, 1) }
            days.map { it.second } shouldBe List(8) { decks[it / 3 % 2] }
        }

    @Test
    fun `whether a word can be read aloud depends on the language of its deck`() =
        runBlocking<Unit> {
            for (language in listOf("es", "fi", null)) {
                study.words(study.deck("Deck $language", language), 5) { if (it.kind == TrackKind.UNDERSTAND) it.studied() else it }
            }
            // The same words in every deck, so each session has 5 of them.
            study.db.openHelper.writableDatabase
                .execSQL("UPDATE Item SET front = front || ' ' || deckId")
            study.settings.setNewItemsPaused(true)
            val runner = study.runner { it == "es" }
            var state = runner.startOrResume(Mode.PRACTICE)
            val said = mutableSetOf<Pair<Long, Boolean>>()
            while (state.exercise != null) {
                val exercise = state.exercise
                if (exercise is Exercise.Pick && exercise.prompt == state.item?.front) {
                    said += state.item.shouldNotBeNull().deckId to exercise.sayFirst
                }
                state = runner.right()
            }
            said shouldContainExactlyInAnyOrder listOf(1L to true, 2L to false, 3L to false)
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
            startedSince(now - DAY) shouldBe Started(0, 0)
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
                new += startedSince(dayStart).run { newItems + followUps }
                clock.now = Instant.ofEpochMilli(dayStart + DAY)
            }

            dao.dueTracks(now).size shouldBeLessThan 40
            // Sessions keep their size, and so there is time for new items until the end.
            new.takeLast(7).sum() shouldBeGreaterThan 13
            dao.kurt()?.length shouldBe 60
        }

    /** The tracks that the session still asks. */
    private suspend fun planned() = planFrom(dao.lastSession().shouldNotBeNull().plan).left

    /** A track that is due again long after the item was known. */
    private fun Track.shouldBeKnown(at: Long) {
        lastReviewAt shouldBe at
        startedAt shouldBe at
        s90.toDouble() shouldBeGreaterThan 50.0
        (dueAt.shouldNotBeNull() - at) / DAY.toDouble() shouldBe (54.0 plusOrMinus 12.0)
    }

    @Test
    fun `a known item comes back in months, and another one takes its place`() =
        runBlocking<Unit> {
            val deck = study.deck("A")
            val extras = listOf(Extra("Article", "das", articles), Extra("Plural", "-e", emptyList()))
            repeat(30) { at ->
                study.word(deck, "word$at", at, extras, Gap("[…] $at", "word$at", null, null, null)) {
                    if (it.field == "Plural") it.copy(removed = true) else it
                }
            }
            val runner = study.runner()
            val first = runner.startOrResume(Mode.PRACTICE)
            first.canKnow.shouldBeTrue()
            val item = first.item.shouldNotBeNull()

            val planned = planned()

            val second = runner.know()

            second.done to second.total shouldBe (0 to 9)
            planned shouldNotContain second.trackId
            val (removed, known) = dao.tracks(item.id).partition { it.removed }
            known.map { it.kind } shouldContainExactly listOf(TrackKind.UNDERSTAND, TrackKind.RECALL, TrackKind.FIELD, TrackKind.GAP)
            known.forEach { it.shouldBeKnown(now) }
            known.map { it.dueAt }.toSet() shouldHaveSize 4
            known.flatMap { dao.reviews(it.id) }.map { it.rating } shouldBe List(4) { EASY }
            removed.single().lastReviewAt.shouldBeNull()

            study.runner().startOrResume(Mode.PRACTICE) shouldBe second
        }

    @Test
    fun `an item known after its first right answer is as if it had been known before it`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 30)
            val runner = study.runner()
            val first = runner.startOrResume(Mode.PRACTICE)
            val item = first.item.shouldNotBeNull()
            val answeredAt = now
            val planned = planned()
            val next = runner.right()
            next.done to next.total shouldBe (1 to 9)
            // The user looks at the verdict for a while.
            clock.pass(Duration.ofMinutes(3))

            val second = runner.knowAnswered(first.trackId)

            second.done to second.total shouldBe (0 to 9)
            planned shouldNotContain second.trackId
            val known = dao.tracks(item.id)
            known.forEach { it.shouldBeKnown(answeredAt) }
            known.flatMap { dao.reviews(it.id) }.map { it.rating } shouldBe listOf(EASY, EASY)
            startedSince(0) shouldBe Started(0, 0)
            dao.lastDurations(200).shouldBeEmpty()
            dao.earlyTracks(now, dayStart = now).shouldBeEmpty()

            // A second tap changes nothing, and neither does a restart.
            runner.knowAnswered(first.trackId) shouldBe second
            study.runner().startOrResume(Mode.PRACTICE) shouldBe second
            runner.finishAll(second) shouldHaveSize 9
            runner.finish().run { answered to missed } shouldBe (9 to 0)
        }

    @Test
    fun `an answered item is only known if its first answer was right`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 2)
            val runner = study.runner()
            val id = runner.startOrResume(Mode.PRACTICE).trackId
            var state = runner.wrong()
            runner.knowAnswered(id) shouldBe state
            // Not asked yet.
            runner.knowAnswered(state.trackId) shouldBe state
            while (state.trackId != id) state = runner.right()
            state = runner.right()
            runner.knowAnswered(id) shouldBe state
            dao.reviews(id).map { it.rating } shouldBe listOf(AGAIN, GOOD)
        }

    @Test
    fun `the last item of a finished session can still be known, and the session stays finished`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 10)
            val runner = study.runner()
            var state = runner.startOrResume(Mode.PRACTICE)
            var last = 0L
            while (state.exercise != null) {
                last = state.trackId
                state = runner.right()
            }
            runner.finish()
            val session = dao.lastSession()

            runner.knowAnswered(last)

            dao.reviews(last).map { it.rating } shouldBe listOf(EASY)
            dao.lastSession() shouldBe session
        }

    @Test
    fun `known items leave the limit, the time for an answer and the score alone`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 60)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE)
            repeat(25) { runner.know().total shouldBe 9 }

            startedSince(0) shouldBe Started(0, 0)
            dao.lastStarts(Long.MAX_VALUE).shouldBeEmpty()
            dao.lastDurations(200).shouldBeEmpty()

            runner.finishAll(runner.switchMode(Mode.PRACTICE)) shouldHaveSize 9
            runner.finish().run { answered to missed } shouldBe (9 to 0)
            startedSince(0) shouldBe Started(9, 0)
            dao.lastDurations(200) shouldHaveSize 9
        }

    @Test
    fun `two taps on I know this count once`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 20)
            val runner = study.runner()
            val item = runner.startOrResume(Mode.PRACTICE).item.shouldNotBeNull()

            val states = withContext(Dispatchers.Default) { List(2) { async { runner.know() } }.awaitAll() }

            states[0] shouldBe states[1]
            (1..20L).sumOf { dao.tracks(it).count { track -> track.startedAt != null } } shouldBe dao.tracks(item.id).size
        }

    @Test
    fun `an item can only be known before its first answer`() =
        runBlocking<Unit> {
            val deck = study.deck("A")
            // The deck file had a history for one of its tracks.
            study.word(deck, "imported") { if (it.kind == TrackKind.RECALL) it.studied(late = -5).copy(imported = true) else it }
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE).canKnow.shouldBeFalse()
            runner.right()
            runner.right().exercise.shouldBeNull()
            runner.finish()

            study.word(deck, "new", 1)
            var state = runner.startOrResume(Mode.PRACTICE)
            while (!state.canKnow && state.exercise != null) state = runner.right()
            val id = state.trackId
            state = runner.wrong()
            while (state.trackId != id) state = runner.right()
            state.canKnow.shouldBeFalse()
            runner.know() shouldBe state
            dao.reviews(id).map { it.rating } shouldBe listOf(AGAIN)
            shouldThrow<IllegalArgumentException> { runner.answer(EASY, 1) }
        }

    @Test
    fun `a session of nothing but known items can be finished`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 2)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE).total shouldBe 2
            runner.know().run { Triple(done, total, canFinish) } shouldBe Triple(0, 1, false)
            val end = runner.know()
            end shouldBe SessionState(null, null, 0, 0, canKnow = false, canFinish = true)

            // Also after a restart.
            val again = study.runner()
            again.startOrResume(Mode.PRACTICE) shouldBe end
            val session = dao.lastSession().shouldNotBeNull()
            again.finish().run { Triple(growth.grew, answered, missed) } shouldBe Triple(true, 0, 0)

            // The next one is new, and empty.
            again.startOrResume(Mode.PRACTICE) shouldBe end.copy(canFinish = false)
            dao.lastSession().shouldNotBeNull().id shouldNotBe session.id
        }

    @Test
    fun `the item that takes the place is from the same deck, and never looks like one of the session`() =
        runBlocking<Unit> {
            val big = study.deck("Big")
            val small = study.deck("Small")
            var position = 0
            for (front in listOf("a", "b", "c", "d", "e", "f", "g", "a", "b", "c")) study.word(big, front, position++)
            repeat(9) { study.word(small, "small$it", it) }
            val runner = study.runner()
            var state = runner.startOrResume(Mode.PRACTICE)
            val fronts = dao.studyTracks(planned()).map { it.front }.toMutableSet()
            fronts shouldHaveSize 9
            while (state.exercise != null) {
                val deck = state.item.shouldNotBeNull().deckId
                val before = planned().toSet()
                state = runner.know()
                val another = dao.studyTracks(planned().filter { it !in before }).singleOrNull() ?: continue
                fronts.add(another.front).shouldBeTrue()
                // Only when a deck has none left, another one helps out.
                if (another.deckId != deck) fronts.count { it.startsWith("small") == (deck == small) } shouldBe if (deck == small) 9 else 7
            }
            fronts shouldHaveSize 16
        }

    @Test
    fun `if one track of a known item can't be saved, none is`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 3)
            val runner = study.runner()
            val item = runner.startOrResume(Mode.PRACTICE).item.shouldNotBeNull()
            val before = dao.tracks(item.id)
            val session = dao.lastSession()
            study.db.openHelper.writableDatabase
                .execSQL(
                    "CREATE TRIGGER broken BEFORE INSERT ON Review WHEN NEW.trackId = ${before.last().id} BEGIN SELECT RAISE(ABORT, 'no'); END",
                )

            shouldThrow<Exception> { runner.know() }

            dao.tracks(item.id) shouldBe before
            dao.reviews(before.first().id).shouldBeEmpty()
            dao.lastSession() shouldBe session
        }

    @Test
    fun `a known track that is wrong later goes on like any other`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 1)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE)
            runner.know()
            runner.finish()
            clock.pass(Duration.ofDays(70))

            val state = runner.startOrResume(Mode.PRACTICE)
            state.canKnow.shouldBeFalse()
            runner.wrong()
            runner.right()

            val track = dao.studyTracks(listOf(state.trackId)).single().track
            track.dueAt.shouldNotBeNull() shouldBeLessThan now + 40 * DAY
            dao.reviews(track.id).map { it.rating } shouldBe listOf(EASY, AGAIN, GOOD)
            // It was started when it was marked as known, not now.
            startedSince(now - DAY) shouldBe Started(0, 0)
        }

    @Test
    fun `the load counts what is planned, and what was started on days with answers`() =
        runBlocking<Unit> {
            val runner = study.runner()

            /** A day with a deck of its own, so that nothing else can be started. */
            suspend fun day(
                count: Int,
                study: suspend (SessionState) -> Unit,
            ) {
                val deck = this@SessionRunnerTest.study.deck("$count")
                this@SessionRunnerTest.study.words(deck, count)
                study(runner.startOrResume(Mode.PRACTICE))
                runner.finish()
                clock.now = Instant.ofEpochMilli(now - now % DAY + DAY + DAY * 3 / 4)
            }

            suspend fun perDay(days: Int) = dao.startedPerDay(studyDay(clock.instant(), clock.zone).toEpochDay(), days)
            perDay(7) shouldBe 0f
            day(6) { runner.finishAll(it) }
            perDay(7) shouldBe 6f
            // Days without answers don't count, and neither do known items.
            clock.pass(Duration.ofDays(1))
            study.db.openHelper.writableDatabase
                .execSQL("UPDATE Deck SET enabled = 0")
            day(3) { state -> repeat(3) { runner.know() } }
            perDay(7) shouldBe 6f
            study.db.openHelper.writableDatabase
                .execSQL("UPDATE Deck SET enabled = 0")
            day(2) { runner.finishAll(it) }
            perDay(7) shouldBe 4f
            perDay(1) shouldBe 2f

            study.db.openHelper.writableDatabase
                .execSQL("UPDATE Deck SET enabled = 1")
            // The known ones come much later.
            dao.plannedReviews(now + 14 * DAY, days = 1) shouldBe 8f
            dao.plannedReviews(now + 80 * DAY, days = 1) shouldBe 8f + 6
            // Each comes back several times, but never more than once a day.
            val s90 = (dao.dueTracks(now) + dao.earlyTracks(now, now)).map { it.track.s90 }
            s90 shouldHaveSize 8
            dao.plannedReviews(now + 14 * DAY, days = 14) shouldBe
                (s90.sumOf { (14.0 / it).coerceIn(1.0, 14.0) }.toFloat() plusOrMinus 0.01f)
            study.db.openHelper.writableDatabase
                .execSQL("UPDATE Track SET s90 = 0.001 WHERE s90 < 20")
            dao.plannedReviews(now + 14 * DAY, days = 14) shouldBe 8f * 14
        }

    @Test
    fun `many reviews in the next days leave less room for new items`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 600) { if (it.kind == TrackKind.UNDERSTAND) it.studied(late = -5).copy(imported = true) else it }
            val runner = study.runner()
            runner.finishAll(runner.startOrResume(Mode.FLIP))
            // 75 answers a day without 600 / 9 for those that come back every 9 days, and 4 for each new track.
            startedSince(0) shouldBe Started(0, 2)
        }

    /** 400 words that come back every 9 days, and 100 answers today, this many to a visit. */
    private suspend fun startedAfter(
        rating: Rating,
        perVisit: Int,
    ): Started {
        val words =
            study.words(study.deck("A"), 400) { if (it.kind == TrackKind.UNDERSTAND) it.studied(late = -5).copy(imported = true) else it }
        val track = study.track(words[0], TrackKind.UNDERSTAND).id
        val answers =
            List(100) { Review(trackId = track, at = now, rating = rating, durationMs = 12_000, sessionId = 100L + it / perVisit) }
        dao.recordAnswers(answers, emptyList())
        val runner = study.runner()
        runner.finishAll(runner.startOrResume(Mode.FLIP))
        return startedSince(0)
    }

    // The words take 400 / 9 of 75 answers a day.

    @Test
    fun `whoever is mostly right gets more new items`() = runBlocking<Unit> { startedAfter(GOOD, perVisit = 1) shouldBe Started(0, 9) }

    @Test
    fun `whoever is often wrong gets fewer`() = runBlocking<Unit> { startedAfter(AGAIN, perVisit = 1) shouldBe Started(0, 7) }

    @Test
    fun `answers repeated within a session take room, too`() = runBlocking<Unit> { startedAfter(GOOD, perVisit = 2) shouldBe Started(0, 1) }

    @Test
    fun `four sessions a day bring many new cards, and no pile of reviews`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 900)
            val runner = study.runner()
            val random = Random(1)
            val waiting = mutableListOf<Int>()
            val started =
                List(28) {
                    val dayStart = now
                    waiting += dao.dueTracks(now).size
                    repeat(4) {
                        runner.finishAll(runner.startOrResume(Mode.FLIP)) { if (random.nextInt(10) == 0) AGAIN else GOOD }
                        runner.finish()
                    }
                    clock.now = Instant.ofEpochMilli(dayStart + DAY)
                    startedSince(dayStart).run { newItems + followUps }
                }
            started.first() shouldBeGreaterThan 9
            // 15 minutes are 75 answers. New ones only take what the reviews leave.
            waiting.max() shouldBeLessThan 75
            started.takeLast(7).average() shouldBeLessThan started.take(7).average()
        }

    @Test
    fun `each further session of a day brings new cards, never those that were right today`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 40)
            val runner = study.runner()
            val seen =
                List(3) {
                    val tracks = runner.finishAll(runner.startOrResume(Mode.PRACTICE))
                    runner.finish()
                    tracks
                }
            // All were right, so the second one is as long as 4 minutes allow.
            seen.map { it.size } shouldBe listOf(9, 18, 13)
            seen.flatten().toSet() shouldHaveSize 40
        }

    @Test
    fun `new cards come mixed, and a session without an answer begins with the same one later`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 200)
            study.words(study.deck("Due"), 5) { if (it.kind == TrackKind.UNDERSTAND) it.studied().copy(imported = true) else it }
            val runner = study.runner()
            val first = runner.startOrResume(Mode.PRACTICE)
            val new = dao.studyTracks(planned()).map { it.track.id }.filter { it <= 400 }
            new shouldHaveSize 9
            // In the file they were the first 9, with 2 tracks each.
            new.count { it <= 18 } shouldBeLessThan 3
            clock.pass(Duration.ofHours(3))
            study.runner().startOrResume(Mode.PRACTICE) shouldBe first
        }

    @Test
    fun `a word that was asked today opens nothing more on that day`() =
        runBlocking<Unit> {
            study.word(study.deck("A"), "word") { if (it.kind == TrackKind.UNDERSTAND) it.studied(s90 = 2f) else it }
            val runner = study.runner()
            runner.finishAll(runner.startOrResume(Mode.PRACTICE)) shouldHaveSize 1
            runner.finish()
            runner.today() shouldBe Today.NEW_TOMORROW
        }

    @Test
    fun `when every card was right today, none is asked again on that day`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 3)
            val runner = study.runner()
            runner.finishAll(runner.startOrResume(Mode.PRACTICE)) shouldHaveSize 3
            runner.finish()
            runner.startOrResume(Mode.PRACTICE).exercise.shouldBeNull()
            // The words have opened their next exercises.
            runner.today() shouldBe Today.NEW_TOMORROW
        }

    @Test
    fun `a session without an answer is planned anew, so that it follows the choice of decks`() =
        runBlocking<Unit> {
            val first = study.deck("First")
            study.words(first, 3)
            val second = study.deck("Second")
            study.word(second, "other")
            dao.setEnabled(first, false)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE).total shouldBe 1
            dao.setEnabled(first, true)
            runner.startOrResume(Mode.PRACTICE).total shouldBe 4
            runner.right()
            // From then on it stays.
            study.word(second, "another", 1)
            runner.startOrResume(Mode.PRACTICE).total shouldBe 4
        }

    @Test
    fun `known items are no early reviews, but are asked when they are due`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 12)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE)
            repeat(10) { runner.know() }
            // The other two are answered, and fill the session of the next day alone.
            runner.finishAll(runner.switchMode(Mode.PRACTICE)) shouldHaveSize 2
            runner.finish()
            clock.pass(Duration.ofDays(1))
            runner.startOrResume(Mode.PRACTICE).total shouldBe 2
            runner.finishAll(runner.switchMode(Mode.PRACTICE))
            runner.finish()

            clock.pass(Duration.ofDays(70))
            val back = runner.startOrResume(Mode.PRACTICE)
            back.total shouldBe 12
            runner.finishAll(back)
            runner.finish()
            // From then on they are like any other.
            dao.earlyTracks(now, now) shouldHaveSize 12
        }

    @Test
    fun `minutes above the chosen ones neither raise the limit nor put off the pause`() =
        runBlocking<Unit> {
            val deck = study.deck("A")
            // 151 are due, just above what 15 minutes allow in two days.
            val words = study.words(deck, 170) { if (it.kind == TrackKind.UNDERSTAND) it.studied().copy(imported = true) else it }
            for (item in words.take(19)) {
                val track = study.track(item, TrackKind.UNDERSTAND).copy(dueAt = now + 90 * DAY)
                dao.updateTracks(listOf(track))
            }
            study.words(study.deck("New"), 9)
            // An hour a day.
            val track = study.track(words[0], TrackKind.UNDERSTAND)
            dao.recordAnswers(
                List(
                    14 * 300,
                ) { Review(trackId = track.id, at = now - (14 - it / 300) * DAY, rating = GOOD, durationMs = 12_000, sessionId = 0) },
                emptyList(),
            )

            study.runner().startOrResume(Mode.PRACTICE)

            study.settings.newItemsPaused
                .first()
                .shouldBeTrue()
        }

    @Test
    fun `the last answers tell how often a track is asked in a session, and how many reviews are right`() =
        runBlocking<Unit> {
            study.words(study.deck("A"), 60)
            val runner = study.runner()
            dao.answersPerVisit() shouldBe 1f
            dao.rightShare().shouldBeNull()

            var state = runner.startOrResume(Mode.PRACTICE)
            repeat(20) { state = runner.know() }
            val first = state.trackId
            runner.wrong()
            state = runner.right()
            while (state.trackId != first) state = runner.right()
            runner.wrong()
            runner.right()
            // 11 answers for 9 tracks. The two after the first wrong one are reviews.
            dao.answersPerVisit() shouldBe (11 / 9f plusOrMinus 0.001f)
            dao.rightShare().shouldBeNull()

            val track = dao.studyTracks(listOf(first)).single().track
            val answer = { rating: Rating -> Review(trackId = first, at = now, rating = rating, durationMs = 1, sessionId = 99) }
            repeat(47) { dao.recordAnswer(answer(GOOD), track) }
            dao.rightShare().shouldBeNull()
            dao.recordAnswer(answer(Rating.HARD), track)
            dao.rightShare().shouldNotBeNull() shouldBe (0.98f plusOrMinus 0.001f)
            // Only the last 200 count.
            repeat(200) { dao.recordAnswer(answer(AGAIN), track) }
            dao.rightShare() shouldBe 0f
            dao.answersPerVisit() shouldBe 200f
        }
}

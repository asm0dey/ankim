package io.github.asm0dey.ankim.session

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Review
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.DatedReview
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.PastReview
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.fsrs.Scheduled
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import java.time.Duration

private const val DAY = 86_400_000L

@RunWith(AndroidJUnit4::class)
class TunerTest {
    @get:Rule
    val study = StudyFixture()
    private val dao get() = study.dao
    private val now get() = study.clock.millis()

    private var runs = 0

    private fun tuner(tune: (List<List<DatedReview>>) -> FloatArray = Fsrs::tune) =
        Tuner(study.db, study.settings, study.clock) {
            runs++
            tune(it)
        }

    private suspend fun parameters() =
        study.settings.fsrsParameters
            .first()
            .toList()

    /** Four answers for each of [cards] words, the third one mostly wrong. */
    private suspend fun answers(
        cards: Int = 100,
        change: (Track) -> Track = { it },
    ) {
        val deck = study.deck("Deck with $cards")
        study.words(deck, cards) { if (it.kind == TrackKind.UNDERSTAND) change(it) else it }.forEachIndexed { at, item ->
            var track = study.track(item, TrackKind.UNDERSTAND)
            val start = now - 60 * DAY + at * DAY / 4
            val ratings = listOf(Rating.GOOD, Rating.GOOD, if (at % 4 == 0) Rating.GOOD else Rating.AGAIN, Rating.GOOD)
            listOf(0, 3 + at % 5, 12, 13).zip(ratings) { day, rating ->
                val time = start + day * DAY
                val days = track.lastReviewAt?.let { daysBetween(it, time) } ?: 0f
                track = track.after(Fsrs().next(track.memory, days, rating), time, rating).copy(startedAt = start)
                dao.recordAnswer(Review(trackId = track.id, at = time, rating = rating, durationMs = 1, sessionId = 1), track)
            }
        }
    }

    @Test
    fun `nothing happens under 400 reviews`() =
        runBlocking<Unit> {
            answers(99)
            // Reviews of tracks with an imported history can't be used, so they don't count.
            answers(5) { it.copy(imported = true) }

            tuner().run()

            runs shouldBe 0
            parameters().shouldBeEmpty()
            study.settings.lastTunedAt
                .first()
                .shouldBeNull()
        }

    @Test
    fun `nothing happens within 7 days of the last run`() =
        runBlocking<Unit> {
            answers()
            tuner().run()
            runs shouldBe 1
            study.settings.lastTunedAt.first() shouldBe now

            study.clock.pass(Duration.ofDays(7).minusMillis(1))
            tuner().run()
            runs shouldBe 1

            study.clock.pass(Duration.ofMillis(1))
            tuner().run()
            runs shouldBe 2

            // The clock was wrong, and is right again.
            study.clock.pass(Duration.ofDays(-300))
            tuner().run()
            runs shouldBe 3
        }

    @Test
    fun `a good result is saved, and memory is calculated again from the reviews`() =
        runBlocking<Unit> {
            answers()
            val before = dao.tunableTracks()

            tuner().run()

            val parameters = parameters()
            parameters.shouldNotBeEmpty()
            val fsrs = Fsrs(parameters.toFloatArray())
            val after = dao.tunableTracks()
            after shouldHaveSize 100
            for ((old, new) in before.zip(after)) {
                val reviews = dao.reviews(new.id)
                val times = reviews.map { it.at }
                val expected =
                    fsrs.replay(
                        reviews.mapIndexed { at, it ->
                            PastReview(
                                it.rating.value,
                                if (at ==
                                    0
                                ) {
                                    0f
                                } else {
                                    (times[at] - times[at - 1]) / DAY.toFloat()
                                },
                            )
                        },
                    )
                new shouldBe
                    old.copy(
                        memory = expected.memory,
                        s90 = expected.s90,
                        dueAt = times.last() + (expected.intervalDays.toDouble() * DAY).toLong(),
                    )
                new.memory shouldNotBe old.memory
            }
        }

    @Test
    fun `memory that began with an imported history goes on from where it is`() =
        runBlocking<Unit> {
            answers()
            answers(1) { it.copy(imported = true) }
            val imported =
                dao
                    .dueTracks(Long.MAX_VALUE)
                    .map { it.track }
                    .single { it.imported }
            dao.reviews(imported.id) shouldHaveSize 4
            var cards = 0

            tuner {
                cards = it.size
                Fsrs.tune(it)
            }.run()

            parameters().shouldNotBeEmpty()
            cards shouldBe 100
            dao.tracks(imported.itemId).single { it.id == imported.id } shouldBe imported
        }

    @Test
    fun `without a good result the old parameters and memory stay`() =
        runBlocking<Unit> {
            answers()
            val old = Fsrs.tune(emptyListOfCards())
            study.settings.setFsrsParameters(old)
            val before = dao.tunableTracks()
            val bad =
                listOf<(List<List<DatedReview>>) -> FloatArray>(
                    { error("No result") },
                    { old.copyOf().also { it[3] = Float.NaN } },
                    { old.copyOf().also { it[0] = Float.POSITIVE_INFINITY } },
                    { floatArrayOf() },
                    { floatArrayOf(1f, 2f) },
                )
            for (tune in bad) {
                tuner(tune).run()
                parameters() shouldBe old.toList()
                dao.tunableTracks() shouldBe before
                study.clock.pass(Duration.ofDays(8))
            }
            runs shouldBe bad.size
        }

    private fun emptyListOfCards() = listOf(listOf(DatedReview(0, 3)))

    @Test
    fun `the job runs the tuner, only while charging`() =
        runBlocking<Unit> {
            answers()
            val context = RuntimeEnvironment.getApplication()
            val factory =
                object : WorkerFactory() {
                    override fun createWorker(
                        appContext: android.content.Context,
                        workerClassName: String,
                        workerParameters: WorkerParameters,
                    ) = TuneWorker(appContext, workerParameters, tuner { throw IllegalStateException("No result") })
                }
            TestListenableWorkerBuilder<TuneWorker>(context).setWorkerFactory(factory).build().doWork() shouldBe
                ListenableWorker.Result.success()
            runs shouldBe 1

            WorkManagerTestInitHelper.initializeTestWorkManager(context)
            repeat(2) { scheduleTuning(context) }
            val info =
                WorkManager
                    .getInstance(context)
                    .getWorkInfosForUniqueWorkFlow("tune")
                    .first()
                    .single()
            info.constraints.requiresCharging() shouldBe true
            info.constraints.requiresDeviceIdle() shouldBe false
        }

    @Test
    fun `known words don't make up the 400 reviews, and don't all come back on one day after tuning`() =
        runBlocking<Unit> {
            study.words(study.deck("Known"), 100)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE)
            repeat(100) { runner.know() }
            answers(99)
            tuner().run()
            runs shouldBe 0

            answers(1)
            tuner().run()
            runs shouldBe 1
            val known = dao.tunableTracks().filter { dao.reviews(it.id).last().rating == Rating.EASY }
            known shouldHaveSize 200
            known.map { it.dueAt!! / DAY }.toSet().size shouldBeGreaterThan 5
        }

    /** How many days after its last answer it comes back. */
    private fun Track.days() = (dueAt!! - lastReviewAt!!) / DAY.toDouble()

    @Test
    fun `tuning leaves the due dates of known words alone, and a word known after it comes back in two months, too`() =
        runBlocking<Unit> {
            study.words(study.deck("Known"), 150)
            val runner = study.runner()
            runner.startOrResume(Mode.PRACTICE)
            repeat(20) { runner.know() }
            answers()

            suspend fun known() = dao.tunableTracks().filter { dao.reviews(it.id).last().rating == Rating.EASY }
            val before = known().associate { it.id to it.dueAt }
            before.size shouldBe 40

            tuner().run()

            // The new parameters alone would bring them back much sooner.
            Fsrs(parameters().toFloatArray()).next(null, 0f, Rating.EASY).intervalDays shouldBeLessThan 30f
            known().associate { it.id to it.dueAt } shouldBe before

            repeat(10) { runner.know() }
            val after = known()
            after shouldHaveSize 60
            for (track in after) track.days() shouldBe (54.0 plusOrMinus 11.0)
        }

    @Test
    fun `a word that is known again never comes back sooner than the first time`() {
        val memory = Fsrs().next(null, 0f, Rating.EASY).memory

        fun Track.known(
            days: Float,
            isAgain: Boolean,
        ) = after(Scheduled(memory, days, days), 0, Rating.EASY, isAgain)
        for (id in 1L..20L) {
            val track = Track(id = id, kind = TrackKind.UNDERSTAND)
            val first = track.known(6f, isAgain = false)
            track.known(500f, isAgain = false).dueAt shouldBe first.dueAt
            first.known(6f, isAgain = true).dueAt shouldBe first.dueAt
            first.known(108f, isAgain = true).days() shouldBe (2 * first.days() plusOrMinus 0.001)
        }
    }
}

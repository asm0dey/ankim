package io.github.asm0dey.ankim.session

import android.content.Context
import android.util.Log
import androidx.room.withTransaction
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.GivenAnswer
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.fsrs.DatedReview
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.PastReview
import io.github.asm0dey.ankim.fsrs.Rating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Duration

private const val MIN_REVIEWS = 400
private val PAUSE = Duration.ofDays(7).toMillis()

/** Fits the scheduler to the user's own answers. [tune] is slow. */
class Tuner(
    private val db: AnkimDatabase,
    private val settings: Settings,
    private val clock: Clock,
    private val tune: (List<List<DatedReview>>) -> FloatArray = Fsrs::tune,
) {
    private val dao = db.dao()

    /** Does nothing when there are too few answers, or when it ran in the last 7 days. */
    suspend fun run() {
        val now = clock.millis()
        // A time in the future comes from a wrong clock.
        if (settings.lastTunedAt.first()?.let { now - it in 0 until PAUSE } == true) return
        if (dao.tunableReviewCount() < MIN_REVIEWS) return
        try {
            val cards = dao.tunableReviews().groupBy { it.trackId }.values
            val parameters =
                withContext(Dispatchers.Default) {
                    tune(
                        cards.map { card ->
                            card.map { DatedReview(it.at, it.rating.value) }
                        },
                    )
                }
            check(parameters.isNotEmpty() && parameters.all(Float::isFinite)) { "Tuning gave no usable parameters" }
            apply(parameters)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Log.w("Tuner", "The old parameters stay", e)
        }
        // Last: if the app is killed before, tuning starts over and leaves nothing half done.
        settings.setLastTunedAt(now)
    }

    /** In one transaction, so that no answer mixes old memory with new parameters. */
    private suspend fun apply(parameters: FloatArray) =
        db.withTransaction {
            val fsrs = Fsrs(parameters)
            // Again, because there may be new answers.
            val answers = dao.tunableReviews().groupBy { it.trackId }
            val tracks =
                dao.tunableTracks().map { track ->
                    val history = answers.getValue(track.id)
                    val result = fsrs.replay(history.toPastReviews())
                    check(result.s90.isFinite() && result.intervalDays.isFinite() && result.memory.stability.isFinite()) {
                        "The parameters give no usable memory"
                    }
                    val last = history.last()
                    track.after(result, last.at, last.rating, wasKnown = history.dropLast(1).any { it.rating == Rating.EASY })
                }
            dao.updateTracks(tracks)
            settings.setFsrsParameters(parameters)
        }
}

private fun List<GivenAnswer>.toPastReviews() =
    mapIndexed { at, answer -> PastReview(answer.rating.value, if (at == 0) 0f else daysBetween(this[at - 1].at, answer.at)) }

/** Needs a [androidx.work.WorkerFactory] that knows the [Tuner]. */
class TuneWorker(
    context: Context,
    params: WorkerParameters,
    private val tuner: Tuner,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        tuner.run()
        return Result.success()
    }
}

/** Looks once a day whether it is time to tune, while the phone is charging. */
fun scheduleTuning(context: Context) {
    // Not also idle, because some phones are never both.
    val whileCharging = Constraints.Builder().setRequiresCharging(true).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "tune",
        ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<TuneWorker>(Duration.ofDays(1)).setConstraints(whileCharging).build(),
    )
}

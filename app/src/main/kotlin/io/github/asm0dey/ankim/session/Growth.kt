package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.AnkimDao
import io.github.asm0dey.ankim.data.GivenAnswer
import io.github.asm0dey.ankim.data.KNOWN_MS
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import java.time.Duration

private const val WEEKS = 12
private val WEEK = Duration.ofDays(7).toMillis()

/** Whether a track was known from [at] on, until its next review. */
private class Turn(
    val at: Long,
    val isKnown: Boolean,
)

/**
 * How many words of each deck were known at each of [ends], the times at which weeks were over, the latest last. Only those
 * since the first answer, and at most 12.
 */
data class Growth(
    val ends: List<Long>,
    val known: Map<Long, List<Int>>,
    /** How many of each deck were known a week ago, also when that was before the first answer. */
    val weekAgo: Map<Long, Int>,
)

/**
 * Goes through all answers again, because only the latest state of a track is stored. The history that came with a deck isn't
 * here: such a track only counts from its last review on.
 */
suspend fun growth(
    dao: AnkimDao,
    fsrs: Fsrs,
    now: Long,
): Growth {
    val first = dao.firstReviewAt() ?: now
    val ends = List(WEEKS) { now - it * WEEK }.filter { it == now || it >= first }.reversed()
    val answers = dao.tunableReviews().groupBy { it.trackId }
    val words = dao.startedWords().groupBy({ it.deckId to it.track.itemId }) { it.track.turns(answers[it.track.id].orEmpty(), fsrs) }

    fun knownAt(time: Long) =
        words.entries
            .filter { (_, tracks) -> tracks.all { turns -> turns.lastOrNull { it.at <= time }?.isKnown == true } }
            .groupingBy { it.key.first }
            .eachCount()
    val counts = ends.map(::knownAt)
    return Growth(
        ends,
        words.keys
            .map { it.first }
            .distinct()
            .associateWith { deck -> counts.map { it[deck] ?: 0 } },
        knownAt(now - WEEK),
    )
}

private fun Track.turns(
    answers: List<GivenAnswer>,
    fsrs: Fsrs,
): List<Turn> {
    if (answers.isEmpty()) return listOfNotNull(lastReviewAt?.let { Turn(it, isKnown) })
    var track = Track(id = id, kind = kind)
    var wasKnown = false
    return answers.map { answer ->
        val days = track.lastReviewAt?.let { daysBetween(it, answer.at) } ?: 0f
        track = track.after(fsrs.next(track.memory, days, answer.rating), answer.at, answer.rating, wasKnown)
        wasKnown = wasKnown || answer.rating == Rating.EASY
        Turn(answer.at, track.isKnown)
    }
}

private val Track.isKnown get() = (dueAt ?: 0) - (lastReviewAt ?: 0) >= KNOWN_MS

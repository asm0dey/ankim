package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.LastStart
import io.github.asm0dey.ankim.data.Started
import io.github.asm0dey.ankim.data.Track
import kotlin.math.roundToInt

const val SESSION_SECONDS = 240

/** Someone who takes longer has put the phone down. */
const val MAX_ANSWER_MS = 60_000L

/** How many of the last answers tell how fast the user is. */
const val TIMED_ANSWERS = 200

private const val MIN_TIMED_ANSWERS = 20
private const val USUAL_SECONDS = 12f

private const val MIN_SIZE = 8
private const val MAX_SIZE = 40

private const val NEW_ITEMS = 9
private const val NEW_ITEMS_MINUTES = 15

/** How many answers a new track costs in its first weeks, up to [USUAL_RIGHT] right answers and from [VERY_RIGHT] on. */
private const val MAX_COST = 4f
private const val MIN_COST = 2f
private const val USUAL_RIGHT = 0.9f
private const val VERY_RIGHT = 0.97f

/** How fast the limit may rise above what was started lately. */
private const val RISE = 1.25f

/** Places that due tracks leave to new ones. */
private const val NEW_PLACES = 5

data class Load(
    val secondsPerAnswer: Float,
    /** The chosen minutes for a new user, else what was really studied lately, but never more than the chosen ones. */
    val minutesPerDay: Float,
    val dueCount: Int,
    /** Tracks studied for the first time today. */
    val newToday: Int,
    /** Reviews that are due in the next days, on average. */
    val plannedPerDay: Float,
    /** Tracks started on the last days with answers, on average. 0 in the first days. */
    val startedPerDay: Float,
    /** The share of right answers in the last reviews. Null while there are too few. */
    val rightShare: Float?,
)

/** [recall] is the probability that the user still knows the answer. */
data class DueTrack(
    val track: Track,
    /** Of the item. */
    val front: String,
    val recall: Float,
)

/** A track to be started: the first one of a new item, or a follow-up of one that was begun before. */
data class FreshTrack(
    val track: Track,
    val deckId: Long,
    /** Of the item. */
    val front: String,
    val isFollowUp: Boolean,
)

/** The median of the last answer times. */
fun secondsPerAnswer(durationsMs: List<Long>): Float {
    if (durationsMs.size < MIN_TIMED_ANSWERS) return USUAL_SECONDS
    val sorted = durationsMs.map { it.coerceAtMost(MAX_ANSWER_MS) }.sorted()
    return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2000f
}

fun sessionSize(load: Load): Int = (SESSION_SECONDS / load.secondsPerAnswer).toInt().coerceIn(MIN_SIZE, MAX_SIZE)

/**
 * How many tracks a further session of a day may start, whatever the limit of the day: the faster the answers and the more of
 * them were right today, the more. [answered] and [missed] are those of today. Each session looks again at the reviews that
 * are to come, or else someone who forgets a lot would get no new ones for weeks after a few eager days.
 */
fun extraStarts(
    load: Load,
    answered: Int,
    missed: Int,
): Int {
    val rightShare = if (answered == 0) 1f else 1 - missed / answered.toFloat()
    return minOf((sessionSize(load) * rightShare).roundToInt(), room(load)).coerceAtLeast(1)
}

/** For how many new tracks a day the reviews leave time. */
private fun room(load: Load) =
    ((load.minutesPerDay * 60 / load.secondsPerAnswer - load.plannedPerDay) / answersPerStart(load.rightShare)).toInt()

/** How many tracks may be started in a day. Whoever remembers well has fewer reviews, and so gets more. */
fun newItemLimit(load: Load): Int {
    val wanted = maxOf(NEW_ITEMS * load.minutesPerDay / NEW_ITEMS_MINUTES, RISE * load.startedPerDay)
    return minOf(wanted.roundToInt(), room(load)).coerceAtLeast(1)
}

/** What a new track costs in its first weeks: the better the user remembers, the less. */
fun answersPerStart(rightShare: Float?): Float {
    val above = ((rightShare ?: 0f) - USUAL_RIGHT) / (VERY_RIGHT - USUAL_RIGHT)
    return MAX_COST + (MIN_COST - MAX_COST) * above.coerceIn(0f, 1f)
}

/** 1, or 2 when more follow-ups wait than could be started in a week. [limit] is for a day. */
fun followUpsPerNewItem(
    waiting: Int,
    limit: Int,
): Int = if (waiting > 7 * limit / 2f) 2 else 1

/**
 * The last new item and the follow-ups after it, so that a day goes on where the last one ended: a limit of 1 would always go
 * to the same kind otherwise. [lastWereFollowUps] is about the last tracks started, the latest first.
 */
fun startedBefore(
    lastWereFollowUps: List<Boolean>,
    followUpsPerNewItem: Int,
): Started =
    Started(
        1,
        if (lastWereFollowUps.isEmpty()) {
            followUpsPerNewItem
        } else {
            lastWereFollowUps
                .takeWhile {
                    it
                }.size
                .coerceAtMost(followUpsPerNewItem)
        },
    )

/** Whether the reviews that wait leave no time for new items. [paused] is the last result. */
fun pauseNewItems(
    paused: Boolean,
    load: Load,
): Boolean {
    val answersPerDay = load.minutesPerDay * 60 / load.secondsPerAnswer
    return when {
        load.dueCount > 2 * answersPerDay -> true

        // Nothing is less than a day's worth, even for someone who hasn't studied for weeks.
        load.dueCount == 0 || load.dueCount < answersPerDay -> false

        else -> paused
    }
}

/**
 * At most [size] tracks, no two of the same item or of items with the same front. The new items in [fresh] are in the order
 * in which they should be started, and so are the follow-ups. [early] is for the places that nothing else takes: the limit
 * for new items follows the minutes studied, so ever shorter sessions would bring ever fewer new items.
 *
 * At most [newLeft] are started. After each new item come [followUpsPerNewItem]. That holds for the day, however many sessions
 * it has: [started] is what was started today, together with [startedBefore]. Up to [extra] more follow after all that is due.
 */
fun pickTracks(
    due: List<DueTrack>,
    fresh: List<FreshTrack>,
    early: List<DueTrack>,
    size: Int,
    newLeft: Int,
    started: Started,
    followUpsPerNewItem: Int,
    extra: Int = 0,
): List<Track> {
    val picked = LinkedHashMap<Long, Track>()
    val fronts = HashSet<String>()

    fun add(
        track: Track,
        front: String,
    ): Boolean {
        if (picked.size >= size || track.itemId in picked || !fronts.add(front)) return false
        picked[track.itemId] = track
        return true
    }

    // After a break, what is still known is worth saving first. The rest is forgotten anyway.
    val bestFirst = due.sortedByDescending { it.recall }
    val dueSize = size - minOf(NEW_PLACES, newLeft, fresh.size).coerceAtLeast(0)
    for (it in bestFirst) if (picked.size < dueSize) add(it.track, it.front)

    val (followUps, newItems) = fresh.partition { it.isFollowUp }.toList().map { it.iterator() }
    var (newCount, followUpCount) = started

    fun startNext() {
        val isFollowUpDue = followUpCount < followUpsPerNewItem * newCount
        val turns = if (isFollowUpDue) listOf(followUps, newItems) else listOf(newItems, followUps)
        val next = turns.find { waiting -> waiting.asSequence().any { add(it.track, it.front) } }
        if (next === newItems) newCount++ else followUpCount++
    }

    repeat(newLeft) { startNext() }

    // In places that were kept for new ones, but not used.
    for (it in bestFirst) add(it.track, it.front)
    repeat(extra) { startNext() }
    for (it in early.sortedBy { it.recall }) add(it.track, it.front)
    return picked.values.toList()
}

/**
 * [fresh], which is in the order of the items, in the order in which it should be started. With new items the decks take
 * turns, and the one that has waited longest begins, or else a small limit would always go to the same decks. Follow-ups go
 * in the order in which they were queued.
 */
fun inTurns(
    fresh: List<FreshTrack>,
    lastStarts: List<LastStart>,
): List<FreshTrack> {
    val (followUps, newItems) = fresh.partition { it.isFollowUp }
    val last = lastStarts.filter { !it.isFollowUp }.associate { it.deckId to it.at }
    val decks = newItems.groupBy { it.deckId }.toSortedMap(compareBy({ last[it] ?: Long.MIN_VALUE }, { it }))
    return takeTurns(decks.values.toList()) + followUps.sortedBy { it.track.queuedAt }
}

private fun <T> takeTurns(lists: List<List<T>>): List<T> =
    (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { at -> lists.mapNotNull { it.getOrNull(at) } }

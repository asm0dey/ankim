package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.LastStart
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

/** What a new track costs in its first weeks. */
private const val ANSWERS_PER_START = 4

/** How fast the limit may rise above what was started lately. */
private const val RISE = 1.25f

/** Places that due tracks leave to new ones. */
private const val NEW_PLACES = 5

data class Load(
    val secondsPerAnswer: Float,
    /** The chosen minutes for a new user, else what was really studied lately. */
    val minutesPerDay: Float,
    val dueCount: Int,
    /** Tracks studied for the first time today. */
    val newToday: Int,
    /** Reviews that are due in the next days, on average. */
    val plannedPerDay: Float,
    /** Tracks started on the last days with answers, on average. 0 in the first days. */
    val startedPerDay: Float,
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
 * How many tracks may be started in a day. [target] is the chosen number of minutes. Whoever remembers well has fewer reviews,
 * and so gets more.
 */
fun newItemLimit(
    load: Load,
    target: Int,
): Int {
    val minutes = load.minutesPerDay.coerceAtMost(target.toFloat())
    val room = (minutes * 60 / load.secondsPerAnswer - load.plannedPerDay) / ANSWERS_PER_START
    val wanted = maxOf(NEW_ITEMS * minutes / NEW_ITEMS_MINUTES, RISE * load.startedPerDay)
    return minOf(wanted.roundToInt(), room.toInt()).coerceAtLeast(1)
}

/** Whether the reviews that wait leave no time for new items. [paused] is the last result. */
fun pauseNewItems(
    paused: Boolean,
    load: Load,
): Boolean {
    val answersPerDay = load.minutesPerDay * 60 / load.secondsPerAnswer
    return when {
        load.dueCount > 2 * answersPerDay -> true
        load.dueCount < answersPerDay -> false
        else -> paused
    }
}

/**
 * At most [size] tracks, no two of the same item or of items with the same front. The new items in [fresh] are in the order
 * in which they should be started, and so are the follow-ups. [early] is for the places that nothing else takes: the limit
 * for new items follows the minutes studied, so ever shorter sessions would bring ever fewer new items.
 *
 * At most [newLeft] are started. New items and follow-ups alternate, beginning with a follow-up if [followUpFirst]. That
 * holds for the day, however many sessions it has: [ahead] is how many more new items than follow-ups were started today.
 */
fun pickTracks(
    due: List<DueTrack>,
    fresh: List<FreshTrack>,
    early: List<DueTrack>,
    size: Int,
    newLeft: Int,
    ahead: Int,
    followUpFirst: Boolean,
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
    var lead = ahead
    repeat(newLeft) {
        val isFollowUpDue = lead > 0 || (lead == 0 && followUpFirst)
        val turns = if (isFollowUpDue) listOf(followUps, newItems) else listOf(newItems, followUps)
        val next = turns.find { waiting -> waiting.asSequence().any { add(it.track, it.front) } }
        if (next === newItems) lead++ else lead--
    }

    // In places that were kept for new ones, but not used.
    for (it in bestFirst) add(it.track, it.front)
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

/** Whether new items were started more recently than follow-ups. A limit of 1 would always go to one of them otherwise. */
fun isFollowUpNext(lastStarts: List<LastStart>): Boolean {
    fun last(isFollowUp: Boolean) = lastStarts.filter { it.isFollowUp == isFollowUp }.maxOfOrNull { it.at } ?: Long.MIN_VALUE
    return last(isFollowUp = true) < last(isFollowUp = false)
}

private fun <T> takeTurns(lists: List<List<T>>): List<T> =
    (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { at -> lists.mapNotNull { it.getOrNull(at) } }

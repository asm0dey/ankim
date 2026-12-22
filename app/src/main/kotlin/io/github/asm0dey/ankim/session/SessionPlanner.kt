package io.github.asm0dey.ankim.session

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

/** Places that due tracks leave to new ones. */
private const val NEW_PLACES = 5

data class Load(
    val secondsPerAnswer: Float,
    /** The chosen minutes for a new user, else what was really studied lately. */
    val minutesPerDay: Float,
    val dueCount: Int,
    /** Tracks studied for the first time today, with those for grammar. */
    val newToday: Int,
    val grammarToday: Int,
)

/** [recall] is the probability that the user still knows the answer. */
data class DueTrack(
    val track: Track,
    /** Of the item. */
    val front: String,
    val recall: Float,
)

data class FreshTrack(
    val track: Track,
    /** Of the item. */
    val front: String,
    val isGrammar: Boolean,
)

/** The median of the last answer times. */
fun secondsPerAnswer(durationsMs: List<Long>): Float {
    if (durationsMs.size < MIN_TIMED_ANSWERS) return USUAL_SECONDS
    val sorted = durationsMs.map { it.coerceAtMost(MAX_ANSWER_MS) }.sorted()
    return (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2000f
}

fun sessionSize(load: Load): Int = (SESSION_SECONDS / load.secondsPerAnswer).toInt().coerceIn(MIN_SIZE, MAX_SIZE)

/** How many tracks may be started in a day. [target] is the chosen number of minutes. */
fun newItemLimit(
    load: Load,
    target: Int,
): Int = (NEW_ITEMS * load.minutesPerDay.coerceAtMost(target.toFloat()) / NEW_ITEMS_MINUTES).roundToInt().coerceAtLeast(1)

/** How many of [newItemLimit] may be grammar. */
fun grammarLimit(newItemLimit: Int): Int = newItemLimit / 3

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
 * At most [size] tracks, no two of the same item or of items with the same front. [fresh] is in the order in which they
 * should be started. [early] is for the places that nothing else takes: the limit for new items follows the minutes studied, so
 * ever shorter sessions would bring ever fewer new items.
 */
fun pickTracks(
    due: List<DueTrack>,
    fresh: List<FreshTrack>,
    early: List<DueTrack>,
    size: Int,
    newLeft: Int,
    grammarLeft: Int,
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
    var new = 0
    var grammar = 0
    for (it in fresh) {
        if (new >= newLeft) break
        if (it.isGrammar && grammar >= grammarLeft) continue
        if (add(it.track, it.front)) {
            new++
            if (it.isGrammar) grammar++
        }
    }
    // In places that were kept for new ones, but not used.
    for (it in bestFirst) add(it.track, it.front)
    for (it in early.sortedBy { it.recall }) add(it.track, it.front)
    return picked.values.toList()
}

/** The order for new tracks. The lists of [decks] take turns, and grammar gets every third place. */
fun inTurns(decks: List<List<FreshTrack>>): List<FreshTrack> {
    val grammar = takeTurns(decks.map { deck -> deck.filter { it.isGrammar }.sortedBy { it.track.queuedAt } })
    val new = takeTurns(decks.map { deck -> deck.filter { !it.isGrammar } })
    return takeTurns(listOf(new.chunked(2), grammar.chunked(1))).flatten()
}

private fun <T> takeTurns(lists: List<List<T>>): List<T> =
    (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { at -> lists.mapNotNull { it.getOrNull(at) } }

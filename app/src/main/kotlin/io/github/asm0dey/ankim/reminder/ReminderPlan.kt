package io.github.asm0dey.ankim.reminder

import io.github.asm0dey.ankim.kurt.studyDay
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** [USUAL] comes when the user usually studies, [EVENING] says what is at stake. */
enum class Nudge { USUAL, EVENING }

/** The last reminder that the user got. */
data class Shown(
    val at: Instant,
    val kind: Nudge,
)

/** With less between them, two reminders are one too many. */
private val APART = Duration.ofHours(1)

/** An alarm that is later than this, because the phone was off, isn't worth a reminder. */
private val LATE = Duration.ofHours(2)

/** So many days show when the user studies. */
private const val LEARNED_DAYS = 5

/** When the next alarm has to go off. [usual] is null while nobody knows it: then only the evening one comes. */
fun nextNudge(
    now: ZonedDateTime,
    usual: LocalTime?,
    evening: LocalTime,
    studiedToday: Boolean,
): Pair<ZonedDateTime, Nudge> {
    val today = studyDay(now.toInstant(), now.zone)
    val tomorrow = today.plusDays(1).nudges(usual, evening, now.zone)
    val left = if (studiedToday) emptyList() else today.nudges(usual, evening, now.zone).filter { (at, _) -> at > now }
    return (left + tomorrow).first()
}

/** What an alarm that goes off [now] shows on a day without a session. It can be late, and the times can have changed since. */
fun dueNudge(
    now: ZonedDateTime,
    usual: LocalTime?,
    evening: LocalTime,
    last: Shown?,
): Nudge? {
    val today = studyDay(now.toInstant(), now.zone)
    val nudges = today.nudges(usual, evening, now.zone)
    val (at, kind) = nudges.lastOrNull { (at, _) -> at <= now } ?: return null
    val isStale = Duration.between(at, now) > LATE
    val isNextClose = nudges.any { (next, _) -> next > now && Duration.between(now, next) <= APART }
    val isTooMuch =
        last != null && studyDay(last.at, now.zone) == today &&
            (last.kind == Nudge.EVENING || kind == Nudge.USUAL || Duration.between(last.at, now.toInstant()) < APART)
    return kind.takeUnless { isStale || isNextClose || isTooMuch }
}

/** All reminders of this study day. If there is only one, no later one can say what is at stake, so it does. */
private fun LocalDate.nudges(
    usual: LocalTime?,
    evening: LocalTime,
    zone: ZoneId,
): List<Pair<ZonedDateTime, Nudge>> {
    val last = at(evening, zone) to Nudge.EVENING
    val first = usual?.let { at(it, zone) } ?: return listOf(last)
    return if (first < last.first - APART) listOf(first to Nudge.USUAL, last) else listOf(first to Nudge.EVENING)
}

/** A time after midnight comes at the end of the study day. */
private fun LocalDate.at(
    time: LocalTime,
    zone: ZoneId,
): ZonedDateTime {
    val at = atTime(time).atZone(zone)
    return if (studyDay(at.toInstant(), zone) < this) plusDays(1).atTime(time).atZone(zone) else at
}

/** The median of each day's first session. Null while there are too few days. */
fun learnedTime(startsLast14Days: List<LocalTime>): LocalTime? {
    if (startsLast14Days.size < LEARNED_DAYS) return null
    // In the order of the study day: a start after midnight is a late one.
    val sorted = startsLast14Days.map { it.minusHours(4).toSecondOfDay() / 60 }.sorted()
    val median = (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2
    return LocalTime.of(4, 0).plusMinutes(median.toLong())
}

/** When the first reminder comes: as learned, or else as [chosen]. Null if the user never chose. */
fun usualTime(
    startsLast14Days: List<LocalTime>,
    chosen: LocalTime?,
): LocalTime? = learnedTime(startsLast14Days) ?: chosen

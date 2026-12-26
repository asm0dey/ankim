package io.github.asm0dey.ankim.kurt

import java.time.LocalDate
import java.time.temporal.ChronoUnit

private const val STRIPE = 7
private const val MAX_CUBES = 3

data class Kurt(
    val length: Int = 0,
    val streak: Int = 0,
    val bestStreak: Int = 0,
    val cubes: Int = 0,
    val lastDay: LocalDate? = null,
) {
    val stripes get() = length / STRIPE

    /** Days of study, from 1 to 7. */
    val daysToStripe get() = STRIPE - length % STRIPE

    /** Whether the next stripe comes with an ice cube. */
    val hasRoomForCube get() = cubes < MAX_CUBES
}

enum class Mood { NEW, HAPPY, FROZEN, SAD }

data class KurtToday(
    val kurt: Kurt,
    val mood: Mood,
    val studiedToday: Boolean,
)

/** How Kurt looks on [today]. A preview only: saving it would charge the same absence twice. */
fun Kurt.seenOn(today: LocalDate): KurtToday {
    if (lastDay == null) return KurtToday(this, Mood.NEW, studiedToday = false)
    // Negative when today is before lastDay (clock set back, flight west): nothing was missed.
    val missed = ChronoUnit.DAYS.between(lastDay, today) - 1
    return when {
        // Before lastDay a session doesn't make him grow either.
        missed <= 0 -> KurtToday(this, Mood.HAPPY, studiedToday = today <= lastDay)

        missed <= cubes -> KurtToday(copy(cubes = cubes - missed.toInt()), Mood.FROZEN, studiedToday = false)

        else -> KurtToday(copy(length = maxOf(length - STRIPE, 1), streak = 0), Mood.SAD, studiedToday = false)
    }
}

/** What is left of him tomorrow if nothing is studied today. */
fun KurtToday.ifMissed(): Kurt =
    when (mood) {
        // Nothing to lose, or lost already: an absence costs only once.
        Mood.NEW, Mood.SAD -> kurt

        // [kurt] has paid for all days before today, so only today is missed.
        Mood.HAPPY, Mood.FROZEN -> kurt.seenOn(checkNotNull(kurt.lastDay).plusDays(2)).kurt
    }

/** [before] is Kurt as [seenOn] showed him, with any absence already applied. */
data class Growth(
    val before: Kurt,
    val after: Kurt,
    val grew: Boolean,
    val newStripe: Boolean,
    val cubeWon: Boolean,
) {
    /** Whether ice cubes had saved him. Without enough of them the days in a row start again from 0. */
    val thawed get() = grew && before.streak > 0 && before.lastDay?.plusDays(1) != after.lastDay
}

/** Only the first session of a study day grows Kurt. The result's [Growth.after] is what gets saved. */
fun Kurt.finishSession(today: LocalDate): Growth {
    if (lastDay != null && today <= lastDay) return Growth(this, this, grew = false, newStripe = false, cubeWon = false)
    val before = seenOn(today).kurt
    val length = before.length + 1
    val streak = before.streak + 1
    val newStripe = length % STRIPE == 0
    val cubeWon = newStripe && before.hasRoomForCube
    val after = Kurt(length, streak, maxOf(before.bestStreak, streak), before.cubes + if (cubeWon) 1 else 0, today)
    return Growth(before, after, grew = true, newStripe = newStripe, cubeWon = cubeWon)
}

package io.github.asm0dey.ankim.reminder

import android.content.res.Resources
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.kurt.KurtToday
import io.github.asm0dey.ankim.kurt.ifMissed
import java.time.LocalDate

/** What Kurt says on this study [day], for a user who hasn't studied yet. In turns, so that no text comes two days in a row. */
fun nudgeText(
    kind: Nudge,
    today: KurtToday,
    day: LocalDate,
    resources: Resources,
): String {
    val kurt = today.kurt
    val texts = resources.getStringArray(if (kind == Nudge.USUAL) R.array.remind_usual else today.atStake())
    return texts[Math.floorMod(day.toEpochDay(), texts.size)].format(
        resources.getQuantityString(R.plurals.cubes, kurt.cubes, kurt.cubes),
        resources.getQuantityString(R.plurals.kurt_days_long, kurt.length, kurt.length),
    )
}

private fun KurtToday.atStake(): Int {
    val missed = ifMissed()
    return when {
        missed.cubes < kurt.cubes -> R.array.remind_cube
        missed.stripes < kurt.stripes -> R.array.remind_stripe
        missed.length < kurt.length -> R.array.remind_days
        else -> R.array.remind_nothing
    }
}

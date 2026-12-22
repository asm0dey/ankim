package io.github.asm0dey.ankim.kurt

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** A study day runs from 04:00 to 04:00 by the wall clock. */
fun studyDay(
    at: Instant,
    zone: ZoneId,
): LocalDate =
    // LocalDateTime, not ZonedDateTime: subtracting real hours would move the boundary on DST nights.
    at
        .atZone(zone)
        .toLocalDateTime()
        .minusHours(4)
        .toLocalDate()

/** The moment when this study day begins. */
fun LocalDate.startsAt(zone: ZoneId): Instant = atTime(4, 0).atZone(zone).toInstant()

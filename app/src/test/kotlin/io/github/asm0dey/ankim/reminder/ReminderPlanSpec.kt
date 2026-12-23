package io.github.asm0dey.ankim.reminder

import io.github.asm0dey.ankim.reminder.Nudge.EVENING
import io.github.asm0dey.ankim.reminder.Nudge.USUAL
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

private val berlin = ZoneId.of("Europe/Berlin")
private val monday: LocalDate = LocalDate.of(2026, 3, 2)
private val tuesday = monday.plusDays(1)

private fun LocalDate.at(time: String): ZonedDateTime = atTime(LocalTime.parse(time)).atZone(berlin)

private fun next(
    now: ZonedDateTime,
    usual: String? = "18:00",
    evening: String = "20:30",
    studied: Boolean = false,
) = nextNudge(now, usual?.let(LocalTime::parse), LocalTime.parse(evening), studied)

private fun due(
    now: ZonedDateTime,
    usual: String? = "18:00",
    evening: String = "20:30",
    last: Shown? = null,
) = dueNudge(now, usual?.let(LocalTime::parse), LocalTime.parse(evening), last)

private fun times(vararg times: String) = times.map(LocalTime::parse)

class ReminderPlanSpec :
    FunSpec({
        test("the usual time, then the evening, then tomorrow") {
            next(monday.at("10:00")) shouldBe (monday.at("18:00") to USUAL)
            next(monday.at("18:00")) shouldBe (monday.at("20:30") to EVENING)
            next(monday.at("18:01")) shouldBe (monday.at("20:30") to EVENING)
            next(monday.at("20:30")) shouldBe (tuesday.at("18:00") to USUAL)
            next(monday.at("10:00"), studied = true) shouldBe (tuesday.at("18:00") to USUAL)
            next(monday.at("18:01"), studied = true) shouldBe (tuesday.at("18:00") to USUAL)
        }
        test("after midnight it is still the day before") {
            // Studied at 00:30, which was Monday's session. Tuesday begins at 04:00.
            next(tuesday.at("00:30"), studied = true) shouldBe (tuesday.at("18:00") to USUAL)
            next(tuesday.at("00:30")) shouldBe (tuesday.at("18:00") to USUAL)
            next(monday.at("23:00"), evening = "00:30") shouldBe (tuesday.at("00:30") to EVENING)
            next(tuesday.at("00:10"), evening = "00:30") shouldBe (tuesday.at("00:30") to EVENING)
            next(tuesday.at("00:10"), evening = "00:30", studied = true) shouldBe (tuesday.at("18:00") to USUAL)
        }
        test("only one, at the usual time, if that is close to the evening or later") {
            for (usual in listOf("19:30", "20:00", "20:30", "22:00", "01:00")) {
                val day = if (usual == "01:00") tuesday else monday
                next(monday.at("10:00"), usual) shouldBe (day.at(usual) to EVENING)
                next(day.at(usual), usual) shouldBe (day.plusDays(1).at(usual) to EVENING)
            }
            next(monday.at("10:00"), "19:29") shouldBe (monday.at("19:29") to USUAL)
        }
        test("without a usual time only the evening one comes") {
            next(monday.at("10:00"), usual = null) shouldBe (monday.at("20:30") to EVENING)
            next(monday.at("21:00"), usual = null) shouldBe (tuesday.at("20:30") to EVENING)
        }
        test("the wall clock counts when the clocks change") {
            val before = LocalDate.of(2026, 3, 28)
            next(before.at("21:00")) shouldBe (before.plusDays(1).at("18:00") to USUAL)
        }
        test("an alarm shows what is due now") {
            due(monday.at("18:00")) shouldBe USUAL
            due(monday.at("18:10")) shouldBe USUAL
            due(monday.at("20:31")) shouldBe EVENING
            due(monday.at("20:00"), usual = "20:00") shouldBe EVENING
            due(monday.at("17:59")) shouldBe null
            due(monday.at("18:10"), usual = null) shouldBe null
        }
        test("a late alarm that makes no sense any more shows nothing") {
            // The phone was off.
            due(monday.at("12:00"), usual = "08:00") shouldBe null
            due(tuesday.at("02:00")) shouldBe null
            due(tuesday.at("04:30")) shouldBe null
            // The evening one comes in a moment.
            due(monday.at("19:45")) shouldBe null
            due(monday.at("19:29")) shouldBe USUAL
        }
        test("never the same one twice, and none right after another") {
            fun shown(
                time: String,
                kind: Nudge,
            ) = Shown(monday.at(time).toInstant(), kind)
            due(monday.at("18:10"), last = shown("18:00", USUAL)) shouldBe null
            due(monday.at("20:30"), last = shown("18:00", USUAL)) shouldBe EVENING
            due(monday.at("20:40"), last = shown("20:30", EVENING)) shouldBe null
            // The times were changed in between.
            due(monday.at("21:00"), usual = "21:00", evening = "23:00", last = shown("20:30", EVENING)) shouldBe null
            due(monday.at("18:50"), usual = "17:00", evening = "18:50", last = shown("18:00", USUAL)) shouldBe null
            due(tuesday.at("18:00"), last = shown("20:30", EVENING)) shouldBe USUAL
        }
        test("the usual time is the median once there are 5 days") {
            usualTime(times("07:00", "07:10", "07:20", "07:30"), LocalTime.of(18, 0)) shouldBe LocalTime.of(18, 0)
            usualTime(times("07:00", "21:00", "07:20", "07:10", "07:30"), LocalTime.of(18, 0)) shouldBe LocalTime.of(7, 20)
            usualTime(times("07:00", "07:10", "07:20", "07:30", "07:40", "07:50"), null) shouldBe LocalTime.of(7, 25)
            usualTime(times("07:00"), null) shouldBe null
        }
        test("a start after midnight is a late one") {
            usualTime(times("23:40", "23:50", "00:10", "00:20", "00:30"), null) shouldBe LocalTime.of(0, 10)
            usualTime(times("23:40", "23:40", "23:50", "00:10", "00:20", "00:30"), null) shouldBe LocalTime.of(0, 0)
        }
    })

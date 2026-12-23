package io.github.asm0dey.ankim.kurt

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

private val d: LocalDate = LocalDate.of(2026, 12, 22)
private val berlin = ZoneId.of("Europe/Berlin")
private val tokyo = ZoneId.of("Asia/Tokyo")
private val newYork = ZoneId.of("America/New_York")

private fun kurt(
    length: Int,
    cubes: Int = 0,
    streak: Int = 5,
    best: Int = 9,
) = Kurt(length, streak, best, cubes, d)

/** The day after [d] plus [missed] days nobody studied. */
private fun after(missed: Long): LocalDate = d.plusDays(missed + 1)

class KurtSpec :
    FunSpec({
        test("a new Kurt is NEW, and his first session makes him 1 long") {
            Kurt().seenOn(d) shouldBe KurtToday(Kurt(), Mood.NEW, studiedToday = false)
            Kurt().finishSession(d) shouldBe
                Growth(Kurt(), Kurt(1, 1, 1, 0, d), grew = true, newStripe = false, cubeWon = false)
        }
        test("the seventh day adds a stripe and wins a cube") {
            val g = kurt(13).finishSession(after(0))
            g.after shouldBe Kurt(14, 6, 9, 1, after(0))
            g.after.stripes shouldBe 2
            g.newStripe shouldBe true
            g.cubeWon shouldBe true
        }
        test("what a missed day costs is what the next day shows") {
            for (length in 1..15) {
                for (cubes in 0..3) {
                    for (missed in 0L..5L) {
                        val last = kurt(length, cubes)
                        val next = last.seenOn(after(missed + 1)).kurt
                        withClue("$length long, $cubes cubes, $missed missed") {
                            last.seenOn(after(missed)).ifMissed().length shouldBe next.length
                        }
                    }
                }
            }
            kurt(20, cubes = 2).seenOn(after(1)).ifMissed().cubes shouldBe 0
            Kurt().seenOn(d).ifMissed() shouldBe Kurt()
        }
        test("a second session the same day changes nothing") {
            kurt(14).finishSession(d) shouldBe
                Growth(kurt(14), kurt(14), grew = false, newStripe = false, cubeWon = false)
            kurt(14).seenOn(d) shouldBe KurtToday(kurt(14), Mood.HAPPY, studiedToday = true)
        }
        test("no more than 3 cubes are held") {
            val g = kurt(20, cubes = 3).finishSession(after(0))
            g.after.length shouldBe 21
            g.after.cubes shouldBe 3
            g.newStripe shouldBe true
            g.cubeWon shouldBe false
        }
        test("the day after studying he is HAPPY and not yet studied") {
            kurt(13).seenOn(after(0)) shouldBe KurtToday(kurt(13), Mood.HAPPY, studiedToday = false)
        }
        test("a cube covers one missed day") {
            kurt(13, cubes = 1).seenOn(after(1)) shouldBe
                KurtToday(kurt(13, cubes = 0), Mood.FROZEN, studiedToday = false)
            val g = kurt(13, cubes = 1).finishSession(after(1))
            g.before shouldBe kurt(13, cubes = 0)
            g.after shouldBe Kurt(14, 6, 9, 1, after(1))
        }
        test("only a Kurt that cubes had saved is thawed by a session") {
            kurt(13, cubes = 1).finishSession(after(1)).thawed shouldBe true
            kurt(13, cubes = 1).finishSession(after(0)).thawed shouldBe false
            kurt(13, cubes = 1).finishSession(after(2)).thawed shouldBe false
            kurt(13).finishSession(d).thawed shouldBe false
            Kurt().finishSession(d).thawed shouldBe false
        }
        test("too few cubes are not spent, and cost one stripe and the streak") {
            kurt(13, cubes = 1).seenOn(after(2)) shouldBe
                KurtToday(kurt(6, cubes = 1, streak = 0), Mood.SAD, studiedToday = false)
        }
        test("a long absence still costs one stripe") {
            kurt(13).seenOn(after(14)).kurt.length shouldBe 6
        }
        test("he never drops below 1") {
            kurt(5).seenOn(after(1)).kurt.length shouldBe 1
        }
        test("looking at him during an absence costs nothing extra") {
            val saved = kurt(13)
            (1L..3L).forEach { saved.seenOn(after(it)).kurt.length shouldBe 6 }
            saved.finishSession(after(3)).after.length shouldBe 7
        }
        test("the best streak survives a reset") {
            val g = kurt(50, streak = 40, best = 40).finishSession(after(1))
            g.after.streak shouldBe 1
            g.after.bestStreak shouldBe 40
        }
        test("a last day in the future, from a clock set back or a flight west, changes nothing") {
            val yesterday = d.minusDays(1)
            kurt(13).seenOn(yesterday) shouldBe KurtToday(kurt(13), Mood.HAPPY, studiedToday = false)
            kurt(13).finishSession(yesterday) shouldBe
                Growth(kurt(13), kurt(13), grew = false, newStripe = false, cubeWon = false)
        }

        fun day(
            local: String,
            zone: ZoneId = berlin,
        ) = studyDay(LocalDateTime.parse(local).atZone(zone).toInstant(), zone)

        test("a study day starts at 04:00, also on the nights the clocks change") {
            // An ordinary night, spring forward, fall back.
            listOf("2026-12-22", "2027-03-28", "2027-10-31").forEach {
                val date = LocalDate.parse(it)
                day("${it}T03:59") shouldBe date.minusDays(1)
                day("${it}T04:00") shouldBe date
                date.startsAt(berlin) shouldBe LocalDateTime.parse("${it}T04:00").atZone(berlin).toInstant()
            }
        }
        test("changing between Tokyo and New York never costs a day") {
            val start = LocalDateTime.parse("2026-12-22T00:00").atZone(tokyo).toInstant()
            (0L until 48).forEach { hour ->
                val at = start.plusSeconds(hour * 3600)
                listOf(tokyo to newYork, newYork to tokyo).forEach { (from, to) ->
                    val studied = Kurt().finishSession(studyDay(at, from)).after
                    studied.seenOn(studyDay(at, to)).mood shouldBe Mood.HAPPY
                }
            }
        }
    })

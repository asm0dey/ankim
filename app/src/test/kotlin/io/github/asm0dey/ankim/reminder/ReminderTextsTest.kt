package io.github.asm0dey.ankim.reminder

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.seenOn
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class ReminderTextsTest {
    private val resources = ApplicationProvider.getApplicationContext<Application>().resources
    private val day = LocalDate.of(2026, 3, 2)

    /** All texts for this Kurt, who last studied [daysAgo], in the order in which the days bring them. */
    private fun texts(
        kind: Nudge,
        kurt: Kurt,
        daysAgo: Long = 1,
    ): List<String> {
        val today = kurt.copy(lastDay = day.minusDays(daysAgo).takeIf { kurt.length > 0 }).seenOn(day)
        return List(60) { nudgeText(kind, today, day.plusDays(it.toLong()), resources) }
    }

    private val everyKurt =
        listOf(Kurt()) + (1..15).flatMap { length -> (0..3).map { Kurt(length, 1, 1, it) } }

    private fun everyText() =
        Nudge.entries.flatMap { kind -> everyKurt.flatMap { k -> (1L..5L).flatMap { texts(kind, k, it) } } }.distinct()

    @Test
    fun `with ice cubes, one of them is at stake`() {
        for (text in texts(Nudge.EVENING, Kurt(20, 5, 5, 2)).distinct()) {
            withClue(text) {
                text shouldContain "I'll use an ice cube"
                text shouldNotContain "stripe"
            }
        }
        texts(Nudge.EVENING, Kurt(20, 5, 5, 2)).any { "2 ice cubes" in it } shouldBe true
        // One of them is spent already.
        texts(Nudge.EVENING, Kurt(20, 5, 5, 2), daysAgo = 2).any { "1 ice cube." in it || "1 ice cube," in it } shouldBe true
    }

    @Test
    fun `without ice cubes, a stripe is at stake`() {
        for ((kurt, daysAgo) in listOf(Kurt(7, 5, 5, 0) to 1L, Kurt(20, 5, 5, 0) to 1L, Kurt(20, 5, 5, 1) to 2L)) {
            for (text in texts(Nudge.EVENING, kurt, daysAgo).distinct()) withClue(text) { text shouldContain "I'll lose a stripe" }
        }
    }

    @Test
    fun `a Kurt without a stripe can't lose one`() {
        for (length in 0..6) {
            for (text in texts(Nudge.EVENING, Kurt(length, length, length, 0)).distinct()) {
                withClue("$length: $text") {
                    text shouldNotContain "stripe"
                    ("1 day" in text) shouldBe (length > 1)
                }
            }
        }
    }

    @Test
    fun `after the loss there is nothing more to lose`() {
        // 2 cubes were not enough for 4 days, so they are still there, and stay there.
        for (text in texts(Nudge.EVENING, Kurt(20, 5, 5, 2), daysAgo = 5).distinct()) {
            withClue(text) {
                for (loss in listOf("ice cube", "lose", "1 day")) text shouldNotContain loss
            }
        }
    }

    @Test
    fun `there are enough of them, and never the same two days in a row`() {
        for (kind in Nudge.entries) {
            for (kurt in everyKurt) {
                for (daysAgo in 1L..5L) {
                    withClue("$kind, $daysAgo days after $kurt") {
                        texts(kind, kurt, daysAgo).distinct().size shouldBeGreaterThanOrEqual 8
                    }
                }
            }
        }
        for (kind in Nudge.entries) {
            for (kurt in everyKurt) texts(kind, kurt).zipWithNext { a, b -> withClue(kurt) { a shouldNotBe b } }
        }
    }

    @Test
    fun `none blames, insults, says a time of day, or has a hole`() {
        val bad =
            Regex(
                "you (forgot|failed|didn't|haven't|never|missed)|lazy|fault|shame|disappoint|stupid|guilt|again\\?|%|\\bnull\\b|" +
                    "morning|noon|evening|night|\\b0 ",
                RegexOption.IGNORE_CASE,
            )
        everyText().filter { bad in it }.shouldBeEmpty()
    }
}

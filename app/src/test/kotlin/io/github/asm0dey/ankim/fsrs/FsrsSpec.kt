package io.github.asm0dey.ankim.fsrs

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe

/** Expected values come from running the `fsrs` 7.0.0 crate directly. */
class FsrsSpec :
    FunSpec({
        val fsrs = Fsrs()
        test("first Good on a new card") {
            val s = fsrs.next(null, 0f, Rating.GOOD)
            s.memory.stability shouldBeAbout 3.9221f
            s.memory.difficulty shouldBeAbout 3.5307243f
            s.memory.stabilityFast shouldBeAbout 3.13768f
            s.intervalDays shouldBeAbout 4.7777247f
            s.s90 shouldBeAbout 4.7777247f
        }
        test("first Easy on a new card comes back much later than Good") {
            val easy = fsrs.next(null, 0f, Rating.EASY)
            easy shouldBe fsrs.replay(listOf(PastReview(4, 0f)))
            easy.intervalDays shouldBe (54f plusOrMinus 1f)
        }
        test("part-days count: a second Good 0.01 days later") {
            val first = fsrs.next(null, 0f, Rating.GOOD)
            fsrs.next(first.memory, 0.01f, Rating.GOOD).intervalDays shouldBeAbout 10.59087f
        }
        test("replaying Good, Good after 1 day, Again after 5") {
            val m = fsrs.replay(listOf(PastReview(3, 0f), PastReview(3, 1f), PastReview(1, 5f))).memory
            m.stability shouldBeAbout 2.0487907f
            m.difficulty shouldBeAbout 8.968316f
        }
        test("bad parameters throw instead of crashing the process") {
            shouldThrow<RuntimeException> { Fsrs(floatArrayOf(Float.NaN)).next(null, 0f, Rating.GOOD) }
        }
        test("recall is 90% when s90 days have passed") {
            val s = fsrs.next(null, 0f, Rating.GOOD)
            fsrs.recallProbability(s.memory, s.s90) shouldBeAbout 0.9f
        }
        test("a rating outside 1..4 or an empty history throws instead of being scheduled") {
            shouldThrow<RuntimeException> { fsrs.replay(listOf(PastReview(0, 0f))) }
            shouldThrow<RuntimeException> { fsrs.replay(emptyList()) }
        }
        test("tuning moves the parameters towards the learner, and Fsrs accepts them") {
            val tuned = Fsrs(Fsrs.tune(cards { AGAIN }))
            tuned.next(null, 0f, Rating.GOOD).s90 shouldBeLessThan fsrs.next(null, 0f, Rating.GOOD).s90
        }
        test("tuning with too few reviews gives the library defaults") {
            val tuned = Fsrs(Fsrs.tune(listOf(listOf(DatedReview(0, GOOD)))))
            tuned.next(null, 0f, Rating.GOOD) shouldBe fsrs.next(null, 0f, Rating.GOOD)
        }
        test("tuning doesn't depend on the order of the cards") {
            val cards = cards { if (it % 3 == 0) AGAIN else GOOD }
            Fsrs.tune(cards.reversed()).toList() shouldBe Fsrs.tune(cards).toList()
        }
        test("tuning doesn't depend on the order of a card's reviews") {
            val cards = cards { if (it % 3 == 0) AGAIN else GOOD }
            Fsrs.tune(cards.map { it.reversed() }).toList() shouldBe Fsrs.tune(cards).toList()
        }
        test("tuning follows recent reviews more than old ones") {
            val gettingBetter = Fsrs(Fsrs.tune(cards { if (it < 50) AGAIN else GOOD }))
            val gettingWorse = Fsrs(Fsrs.tune(cards { if (it < 50) GOOD else AGAIN }))
            gettingWorse.next(null, 0f, Rating.GOOD).s90 shouldBeLessThan gettingBetter.next(null, 0f, Rating.GOOD).s90
        }
        test("tuning refuses a rating outside 1..4") {
            shouldThrow<RuntimeException> { Fsrs.tune(listOf(listOf(DatedReview(0, 0), DatedReview(DAY, GOOD)))) }
        }
    })

private infix fun Float.shouldBeAbout(expected: Float) = this shouldBe (expected plusOrMinus expected * 0.001f)

private const val DAY = 86_400_000L
private const val AGAIN = 1
private const val GOOD = 3

/** 100 cards; two start at the same moment each day, and differ in when they come back. */
private fun cards(laterRating: (card: Int) -> Int) =
    List(100) { card ->
        val start = card / 2 * DAY
        val gap = (2 + card % 5) * DAY
        listOf(
            DatedReview(start, GOOD),
            DatedReview(start + gap, laterRating(card)),
            DatedReview(start + gap + DAY / 2, GOOD),
            DatedReview(start + gap * 3, laterRating(card)),
        )
    }

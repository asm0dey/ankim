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
            val forgetful = List(100) { listOf(PastReview(3, 0f), PastReview(1, 3f), PastReview(3, 1f), PastReview(1, 4f)) }
            val tuned = Fsrs(Fsrs.tune(forgetful))
            tuned.next(null, 0f, Rating.GOOD).s90 shouldBeLessThan fsrs.next(null, 0f, Rating.GOOD).s90
        }
        test("tuning with too few reviews gives the library defaults") {
            val tuned = Fsrs(Fsrs.tune(listOf(listOf(PastReview(3, 0f)))))
            tuned.next(null, 0f, Rating.GOOD) shouldBe fsrs.next(null, 0f, Rating.GOOD)
        }
    })

private infix fun Float.shouldBeAbout(expected: Float) = this shouldBe (expected plusOrMinus expected * 0.001f)

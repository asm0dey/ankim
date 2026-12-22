package io.github.asm0dey.ankim.fsrs

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A few of the FsrsSpec tests, against the library built for the phone. */
@RunWith(AndroidJUnit4::class)
class FsrsDeviceTest {
    private val fsrs = Fsrs()

    @Test
    fun firstGoodOnANewCard() {
        val s = fsrs.next(null, 0f, Rating.GOOD)
        assertAbout(3.9221f, s.memory.stability)
        assertAbout(3.5307243f, s.memory.difficulty)
        assertAbout(3.13768f, s.memory.stabilityFast)
        assertAbout(4.7777247f, s.intervalDays)
        assertAbout(4.7777247f, s.s90)
    }

    @Test
    fun partDaysCount() {
        val first = fsrs.next(null, 0f, Rating.GOOD)
        assertAbout(10.59087f, fsrs.next(first.memory, 0.01f, Rating.GOOD).intervalDays)
    }

    @Test
    fun tuningMovesTheParametersTowardsTheLearner() {
        val day = 86_400_000L
        val forgetful = List(100) { card -> List(4) { DatedReview((card + it * 3) * day, if (it == 0) 3 else 1) } }
        val tuned = Fsrs(Fsrs.tune(forgetful))
        assertTrue(tuned.next(null, 0f, Rating.GOOD).s90 < fsrs.next(null, 0f, Rating.GOOD).s90)
    }

    private fun assertAbout(
        expected: Float,
        actual: Float,
    ) = assertEquals(expected, actual, expected * 0.001f)
}

package io.github.asm0dey.ankim.fsrs

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The first two tests of FsrsSpec, against the library built for the phone. */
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

    private fun assertAbout(
        expected: Float,
        actual: Float,
    ) = assertEquals(expected, actual, expected * 0.001f)
}

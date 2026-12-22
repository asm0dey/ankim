package io.github.asm0dey.ankim.fsrs

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** A JVM loads a native library into one class loader only; this shares that JVM with [FsrsSpec]. */
@RunWith(AndroidJUnit4::class)
class FsrsRobolectricTest {
    @Test
    fun `the library also works from Android tests`() {
        assertEquals(4.7777247f, Fsrs().next(null, 0f, Rating.GOOD).intervalDays, 0.005f)
    }
}

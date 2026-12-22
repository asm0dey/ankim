package io.github.asm0dey.ankim

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import io.github.asm0dey.ankim.session.TuneWorker
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId
import java.util.TimeZone

@RunWith(AndroidJUnit4::class)
class AppContainerTest {
    private val app = ApplicationProvider.getApplicationContext<AnkimApp>()
    private val zone = TimeZone.getDefault()

    @After
    fun reset() {
        TimeZone.setDefault(zone)
    }

    @Test
    fun `the clock follows the phone to another time zone`() {
        val clock = app.container.clock
        for (place in listOf("Asia/Tokyo", "America/Lima")) {
            TimeZone.setDefault(TimeZone.getTimeZone(place))
            clock.zone shouldBe ZoneId.of(place)
        }
    }

    @Test
    fun `WorkManager can start the tuning`() =
        runBlocking<Unit> {
            val worker =
                TestListenableWorkerBuilder<TuneWorker>(app)
                    .setWorkerFactory(app.workManagerConfiguration.workerFactory)
                    .build()
            worker.doWork() shouldBe ListenableWorker.Result.success()
            // With no reviews yet, it leaves everything as it was.
            app.container.settings.lastTunedAt
                .first() shouldBe null
        }
}

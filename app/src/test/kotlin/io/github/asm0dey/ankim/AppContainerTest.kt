package io.github.asm0dey.ankim

import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import io.github.asm0dey.ankim.backup.DATABASE
import io.github.asm0dey.ankim.backup.SETTINGS
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.ankimDatabase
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

    @Test
    fun `settings that can't be read are the usual ones, and the progress is still there`() =
        runBlocking<Unit> {
            val db = ankimDatabase(app, DATABASE).build()
            db.dao().insertDeck(Deck(name = "Spanish", enabled = true, language = "es"))
            db.close()
            app.preferencesDataStoreFile(SETTINGS).run {
                parentFile!!.mkdirs()
                writeBytes(ByteArray(300) { -1 })
            }

            app.container.settings.dailyMinutes
                .first() shouldBe 15
            app.container.settings.setDailyMinutes(20)
            app.container.settings.dailyMinutes
                .first() shouldBe 20
            app.container.db
                .dao()
                .decks()
                .single()
                .name shouldBe "Spanish"
        }
}

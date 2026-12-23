package io.github.asm0dey.ankim.reminder

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.AnkimApp
import io.github.asm0dey.ankim.data.KurtRow
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Session
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.studyDay
import io.github.asm0dey.ankim.session.StudyFixture
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.longs.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class ReminderReceiverTest {
    @get:Rule
    val study = StudyFixture()

    private val app = ApplicationProvider.getApplicationContext<AnkimApp>()
    private val alarms = shadowOf(app.getSystemService(AlarmManager::class.java))
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val notifications = shadowOf(manager)
    private val reminders by lazy { Reminders(app, study.runner(), study.dao, study.settings, study.clock) }

    private fun reminder(): Notification? = notifications.getNotification(REMINDER)

    private fun text() = reminder()?.extras?.getString(Notification.EXTRA_TEXT)

    private fun alarm(): Instant? =
        alarms.scheduledAlarms
            .apply {
                (size <= 1) shouldBe true
            }.singleOrNull()
            ?.let { Instant.ofEpochMilli(it.triggerAtMs) }

    private fun at(time: String) = Instant.parse("2026-03-$time:00Z")

    /** Kurt studied yesterday, and usually does at 18:00. */
    private suspend fun prepare(kurt: Kurt = Kurt(20, 5, 5, 2)) {
        study.words(study.deck("Any"), 30)
        study.clock.now = at("02T10:00")
        study.settings.setUsualTime(LocalTime.of(18, 0), 0)
        study.dao.saveKurt(KurtRow(kurt.copy(lastDay = today().minusDays(1))))
    }

    private fun today() = studyDay(study.clock.now, study.clock.zone)

    private suspend fun wakeAt(time: String) {
        study.clock.now = at(time)
        reminders.wake()
    }

    private suspend fun studySession(mode: Mode) {
        val runner = study.runner()
        var state = runner.startOrResume(mode)
        while (!state.canFinish) state = runner.answer(Rating.GOOD, 1_000)
        runner.finish()
    }

    @Test
    fun `twice a day at most, with one alarm at a time`() =
        runBlocking<Unit> {
            prepare()
            reminders.plan()
            alarm() shouldBe at("02T18:00")
            alarms.scheduledAlarms.single().run {
                getType() shouldBe AlarmManager.RTC_WAKEUP
                isAllowWhileIdle shouldBe true
            }
            reminder().shouldBeNull()
            wakeAt("02T18:01")
            val first = text().shouldNotBeNull()
            alarm() shouldBe at("02T20:30")
            wakeAt("02T20:31")
            text() shouldNotBe first
            alarm() shouldBe at("03T18:00")
            manager.cancelAll()
            for (time in listOf("02T20:32", "02T21:30", "02T23:59", "03T02:00", "03T04:01")) {
                wakeAt(time)
                withClue(time) { reminder().shouldBeNull() }
            }
        }

    @Test
    fun `what was shown is still known in a new process`() =
        runBlocking<Unit> {
            prepare()
            wakeAt("02T18:01")
            manager.cancelAll()
            Reminders(app, study.runner(), study.dao, study.settings, study.clock).wake()
            reminder().shouldBeNull()
        }

    @Test
    fun `nothing comes after a session, and the visible one goes`() =
        runBlocking<Unit> {
            for ((day, mode) in listOf("02" to Mode.PRACTICE, "03" to Mode.FLIP)) {
                if (day == "02") prepare()
                wakeAt("${day}T18:01")
                reminder().shouldNotBeNull()
                studySession(mode)
                reminders.plan()
                reminder().shouldBeNull()
                wakeAt("${day}T20:31")
                reminder().shouldBeNull()
            }
            alarm() shouldBe at("04T18:00")
        }

    @Test
    fun `a session after midnight was for the day before`() =
        runBlocking<Unit> {
            prepare()
            study.settings.setEveningTime(LocalTime.of(1, 0))
            study.clock.now = at("03T00:30")
            studySession(Mode.PRACTICE)
            wakeAt("03T01:00")
            reminder().shouldBeNull()
            alarm() shouldBe at("03T18:00")
        }

    @Test
    fun `a day that is safe after a flight west isn't at risk`() =
        runBlocking<Unit> {
            prepare()
            study.dao.saveKurt(KurtRow(Kurt(20, 5, 5, 2, today().plusDays(1))))
            wakeAt("02T18:01")
            reminder().shouldBeNull()
        }

    @Test
    fun `switched off means no alarm, and switched on needs no restart`() =
        runBlocking<Unit> {
            prepare()
            wakeAt("02T18:01")
            study.settings.setRemindersOn(false)
            reminders.plan()
            alarm().shouldBeNull()
            reminder().shouldBeNull()
            study.settings.setRemindersOn(true)
            reminders.plan()
            alarm() shouldBe at("02T20:30")
        }

    @Test
    fun `opening the app doesn't lose a reminder whose alarm is late`() =
        runBlocking<Unit> {
            prepare()
            // As often as the app is opened, or a setting is written.
            for (time in listOf("02T20:35", "02T20:36", "02T20:50")) {
                study.clock.now = at(time)
                reminders.plan()
                withClue(time) { alarm() shouldBe at(time) }
                reminder().shouldBeNull()
            }
            wakeAt("02T20:51")
            reminder().shouldNotBeNull()
            alarm() shouldBe at("03T18:00")
            reminders.plan()
            alarm() shouldBe at("03T18:00")
        }

    @Test
    fun `a late alarm isn't kept after a session, when it is too late, or when nothing can be shown`() =
        runBlocking<Unit> {
            prepare()
            study.clock.now = at("02T22:31")
            reminders.plan()
            alarm() shouldBe at("03T18:00")
            study.clock.now = at("02T20:35")
            notifications.setNotificationsEnabled(false)
            reminders.plan()
            alarm() shouldBe at("03T18:00")
            notifications.setNotificationsEnabled(true)
            reminders.plan()
            alarm() shouldBe at("02T20:35")
            studySession(Mode.FLIP)
            reminders.plan()
            alarm() shouldBe at("03T18:00")
        }

    @Test
    fun `while the app is open a reminder waits, and comes after it`() =
        runBlocking<Unit> {
            prepare()
            reminders.isVisible = true
            for ((time, next) in listOf("02T18:01" to "02T18:06", "02T18:07" to "02T18:12")) {
                wakeAt(time)
                reminder().shouldBeNull()
                alarm() shouldBe at(next)
            }
            reminders.isVisible = false
            wakeAt("02T18:12")
            reminder().shouldNotBeNull()
            alarm() shouldBe at("02T20:30")
        }

    @Test
    fun `a reminder that waited doesn't come after a session, or too late`() =
        runBlocking<Unit> {
            prepare()
            reminders.isVisible = true
            // The evening one is close.
            wakeAt("02T19:40")
            alarm() shouldBe at("02T20:30")
            wakeAt("02T20:31")
            alarm() shouldBe at("02T20:36")
            studySession(Mode.PRACTICE)
            reminders.isVisible = false
            wakeAt("02T20:36")
            reminder().shouldBeNull()
            alarm() shouldBe at("03T18:00")
        }

    @Test
    fun `one failed read doesn't end the planning`() {
        val fails = AtomicBoolean()
        val file = File(app.cacheDir, "failing.preferences_pb")
        val store = PreferenceDataStoreFactory.create { file }
        val failing =
            object : DataStore<Preferences> by store {
                override val data =
                    flow {
                        if (fails.getAndSet(false)) throw IOException("Once")
                        emitAll(store.data)
                    }
            }
        val settings = Settings(failing)
        runBlocking { prepare() }
        Reminders(app, study.runner(), study.dao, settings, study.clock).start()
        waitFor { alarm() == at("02T20:30") }
        fails.set(true)
        runBlocking { settings.setEveningTime(LocalTime.of(21, 0)) }
        waitFor { !fails.get() }
        waitFor { alarm() == at("02T21:00") }
        runBlocking { settings.setEveningTime(LocalTime.of(22, 0)) }
        waitFor { alarm() == at("02T22:00") }
    }

    @Test
    fun `without permission nothing is shown or counted as shown`() =
        runBlocking<Unit> {
            prepare()
            notifications.setNotificationsEnabled(false)
            wakeAt("02T18:01")
            reminder().shouldBeNull()
            alarm() shouldBe at("02T20:30")
            notifications.setNotificationsEnabled(true)
            wakeAt("02T18:05")
            reminder().shouldNotBeNull()
        }

    @Test
    fun `without a deck that is on there is nothing to remind of`() =
        runBlocking<Unit> {
            prepare()
            study.dao.setEnabled(
                study.dao
                    .decks()
                    .single()
                    .id,
                false,
            )
            wakeAt("02T18:01")
            reminder().shouldBeNull()
            alarm() shouldBe at("02T20:30")
        }

    @Test
    fun `there is no reminder of a practice that has nothing in it`() =
        runBlocking<Unit> {
            prepare()
            study.useUpNewCards()
            wakeAt("02T18:01")
            reminder().shouldBeNull()
            alarm() shouldBe at("02T20:30")
            wakeAt("03T18:01")
            reminder().shouldNotBeNull()
        }

    @Test
    fun `the learned time comes from sessions after the choice`() =
        runBlocking<Unit> {
            prepare()

            suspend fun session(
                day: Int,
                time: String,
                isFinished: Boolean = true,
            ) {
                val start = at("%02dT%s".format(day, time))
                val end = start.toEpochMilli().takeIf { isFinished }
                study.dao.insertSession(
                    Session(0, studyDay(start, study.clock.zone).toEpochDay(), start.toEpochMilli(), end, Mode.FLIP, "{}"),
                )
            }
            for (day in 2..6) {
                session(day, "07:00", isFinished = false)
                session(day, "09:00")
                session(day, "21:00")
            }
            study.clock.now = at("06T23:00")
            reminders.plan()
            alarm() shouldBe at("07T09:00")
            study.settings.setUsualTime(LocalTime.of(18, 0), at("05T08:00").toEpochMilli())
            reminders.plan()
            alarm() shouldBe at("07T18:00")
            // Too long ago
            study.settings.setLearnsTimeSince(0)
            study.clock.now = at("20T05:00")
            reminders.plan()
            alarm() shouldBe at("20T18:00")
        }

    @Test
    fun `starts from another time zone don't count`() =
        runBlocking<Unit> {
            prepare()
            for (daysAgo in 1L..5L) {
                val start = at("02T18:00").minus(Duration.ofDays(daysAgo))
                val day = studyDay(start, study.clock.zone).toEpochDay()
                study.dao.insertSession(Session(0, day, start.toEpochMilli(), start.toEpochMilli(), Mode.FLIP, "{}"))
            }
            study.clock.place = ZoneId.of("Asia/Tokyo")
            reminders.wake(isElsewhere = true)
            // 18:00 in Tokyo, not 03:00.
            study.clock.now = at("02T05:00")
            reminders.plan()
            alarm() shouldBe at("02T09:00")
        }

    @Test
    fun `it opens Practice, goes with the day, and has its own channel`() =
        runBlocking<Unit> {
            prepare()
            wakeAt("02T20:31")
            val shown = reminder().shouldNotBeNull()
            shown.timeoutAfter shouldBe Duration.between(at("02T20:31"), at("03T04:00")).toMillis()
            shown.fullScreenIntent.shouldBeNull()
            (shown.flags and Notification.FLAG_AUTO_CANCEL) shouldNotBe 0
            shadowOf(shown.contentIntent).run {
                isActivity shouldBe true
                savedIntent.action shouldBe PRACTICE
                (flags and PendingIntent.FLAG_IMMUTABLE) shouldNotBe 0
            }
            manager.getNotificationChannel(shown.channelId).run {
                name shouldBe "Reminders"
                importance shouldBe NotificationManager.IMPORTANCE_DEFAULT
            }
        }

    private fun send(intent: Intent) {
        app.sendBroadcast(intent.setPackage(app.packageName))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun waitFor(condition: () -> Boolean) {
        val end = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (!condition()) {
            check(System.nanoTime() < end) { "Still not satisfied" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Test
    fun `restart, update and a changed clock or time zone set the alarm`() {
        val same = PendingIntent.getBroadcast(app, 0, Intent(app, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        for (action in listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
        )) {
            app.getSystemService(AlarmManager::class.java).cancel(same)
            alarms.scheduledAlarms.shouldBeEmpty()
            send(Intent(action))
            withClue(action) {
                // The default evening reminder, and not just the one that tries again.
                waitFor { alarm()?.atZone(ZoneId.systemDefault())?.toLocalTime() == LocalTime.of(20, 30) }
            }
        }
        runBlocking {
            app.container.settings.learnsTimeSince
                .first() shouldNotBe 0L
        }
    }

    @Test
    fun `a database that can't be read doesn't crash, and there is another try`() {
        app.container.db.close()
        val before = System.currentTimeMillis()
        send(Intent(app, ReminderReceiver::class.java))
        waitFor { alarm() != null }
        Thread.sleep(500)
        val hour = Duration.ofHours(1).toMillis()
        (alarm()!!.toEpochMilli() - before) shouldBeInRange hour..hour + 60_000
    }

    @Test
    fun `the receiver isn't open to other apps`() {
        val info = app.packageManager.getReceiverInfo(ComponentName(app, ReminderReceiver::class.java), 0)
        info.exported shouldBe false
    }
}

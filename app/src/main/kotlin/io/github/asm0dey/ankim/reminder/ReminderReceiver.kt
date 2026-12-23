package io.github.asm0dey.ankim.reminder

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.edit
import io.github.asm0dey.ankim.AnkimApp
import io.github.asm0dey.ankim.MainActivity
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.AnkimDao
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.KurtToday
import io.github.asm0dey.ankim.kurt.finishSession
import io.github.asm0dey.ankim.kurt.seenOn
import io.github.asm0dey.ankim.kurt.startsAt
import io.github.asm0dey.ankim.kurt.studyDay
import io.github.asm0dey.ankim.session.SessionRunner
import io.github.asm0dey.ankim.session.Today
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

/** The action of an intent to [MainActivity] that opens Practice. */
const val PRACTICE = "io.github.asm0dey.ankim.PRACTICE"

/** Id of the notification. */
internal const val REMINDER = 2

/** Name of the channel, and of the file that knows the last reminder. */
internal const val REMINDERS = "reminders"

private const val TAG = "Reminders"
private const val SHOWN_AT = "shown_at"
private const val SHOWN_KIND = "shown_kind"

/** Until the next try, when something went wrong. */
private const val RETRY_MS = 3_600_000L

/** Until the next look, when a reminder is due while the app is open. */
private const val HOLD_MS = 300_000L

/** Android gives a receiver 10 seconds. */
private const val PATIENCE_MS = 8_000L

private const val LEARNING_DAYS = 14L

/** Kurt's reminders: one alarm for the next one, and one notification. */
class Reminders(
    private val context: Context,
    private val runner: SessionRunner,
    private val dao: AnkimDao,
    private val settings: Settings,
    private val clock: Clock,
) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    // Not in the settings: a restored backup must not forget what was shown today.
    private val shown = context.getSharedPreferences(REMINDERS, Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val scope = CoroutineScope(Dispatchers.IO)
    private var planning: Job? = null

    /** Whether the user has the app in front. Someone who is here, or is studying, needs no reminder. */
    @Volatile
    var isVisible = false

    init {
        // At once, so that the user finds it in Android's settings.
        notifications.createNotificationChannel(
            NotificationChannel(REMINDERS, context.getString(R.string.settings_reminders), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    /** Plans now, and again after each session and each change of the settings. For each start of the app. */
    fun start() {
        planning?.cancel()
        planning =
            combine(
                settings.remindersOn,
                settings.usualTime,
                settings.learnsTimeSince,
                settings.eveningTime,
                dao.kurtChanges(),
            ) { on, usual, since, evening, kurt -> listOf(on, usual, since, evening, kurt) }
                .distinctUntilChanged()
                .onEach { plan() }
                .retryWhen { cause, attempt ->
                    Log.w(TAG, "No reminder is planned", cause)
                    // Soon at first. If it goes on, rarely enough to cost nothing.
                    delay((attempt + 1).coerceAtMost(60) * 1_000)
                    cause is Exception
                }.launchIn(scope)
    }

    /**
     * For everything that Android wakes the app for: shows what is due, also if its alarm got lost, and plans the next one.
     * While the app is open, it only looks again later.
     *
     * [isElsewhere] when the time zone has changed. What the clock there says about earlier sessions means nothing here.
     */
    suspend fun wake(isElsewhere: Boolean = false) =
        mutex.withLock {
            if (isElsewhere) settings.setLearnsTimeSince(clock.millis())
            val day = look()
            val due = due(day)
            if (due != null && isVisible) {
                setAlarm(context, clock.millis() + HOLD_MS)
            } else {
                due?.let { show(it, day) }
                planNext(day)
            }
        }

    /** Sets the alarm for the next reminder, and takes away one that isn't true any more. */
    suspend fun plan() =
        mutex.withLock {
            val day = look()
            // Android can be late with an alarm. This one takes its place, so it must not skip what is still to come.
            if (due(day) != null) setAlarm(context, clock.millis()) else planNext(day)
        }

    /** What can and should be shown now. */
    private suspend fun due(day: Day): Nudge? {
        val canShow =
            day.isAtRisk && settings.remindersOn.first() && !areBlocked(context) && runner.today() == Today.EXERCISES
        return if (canShow) dueNudge(day.now, day.usual, day.evening, lastShown()) else null
    }

    private suspend fun planNext(day: Day) {
        val isOn = settings.remindersOn.first()
        if (!isOn || !day.isAtRisk) notifications.cancel(REMINDER)
        if (isOn) {
            // Also when Android blocks notifications, so that nothing has to be done when it stops.
            setAlarm(context, nextNudge(day.now, day.usual, day.evening, studiedToday = !day.isAtRisk).first.toInstant().toEpochMilli())
        } else {
            context.getSystemService(AlarmManager::class.java).cancel(alarm(context))
        }
    }

    private class Day(
        val now: ZonedDateTime,
        val date: LocalDate,
        val kurt: KurtToday,
        /** Whether a session would still make Kurt grow. */
        val isAtRisk: Boolean,
        val usual: LocalTime?,
        val evening: LocalTime,
    )

    private suspend fun look(): Day {
        val now = clock.instant().atZone(clock.zone)
        val today = studyDay(now.toInstant(), now.zone)
        val kurt = dao.kurt()?.toKurt() ?: Kurt()
        val usual = usualTime(dao.recentStarts(settings.learnsTimeSince.first(), clock), settings.usualTime.first())
        return Day(now, today, kurt.seenOn(today), kurt.finishSession(today).grew, usual, settings.eveningTime.first())
    }

    private fun lastShown(): Shown? =
        shown.getString(SHOWN_KIND, null)?.let { Shown(Instant.ofEpochMilli(shown.getLong(SHOWN_AT, 0)), Nudge.valueOf(it)) }

    private fun show(
        kind: Nudge,
        day: Day,
    ) {
        // Before it is shown: rather none than the same one twice.
        shown.edit(commit = true) {
            putLong(SHOWN_AT, day.now.toInstant().toEpochMilli())
            putString(SHOWN_KIND, kind.name)
        }
        val text = nudgeText(kind, day.kurt, day.date, context.resources)
        val open = Intent(context, MainActivity::class.java).setAction(PRACTICE)
        val endOfDay = day.date.plusDays(1).startsAt(day.now.zone)
        notifications.notify(
            REMINDER,
            Notification
                .Builder(context, REMINDERS)
                .setSmallIcon(R.drawable.ic_kurt)
                .setContentTitle(context.getString(R.string.kurt))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
                .setAutoCancel(true)
                // Tomorrow it wouldn't be true any more.
                .setTimeoutAfter(endOfDay.toEpochMilli() - day.now.toInstant().toEpochMilli())
                .build(),
        )
    }
}

/** When the first session of each of the last days began, by the clock here. */
private suspend fun AnkimDao.recentStarts(
    since: Long,
    clock: Clock,
): List<LocalTime> {
    val today = studyDay(clock.instant(), clock.zone).toEpochDay()
    return firstStarts(today - LEARNING_DAYS + 1, today, since).map { Instant.ofEpochMilli(it).atZone(clock.zone).toLocalTime() }
}

/** The usual time that reminders take instead of the chosen one. Null while there is none. */
suspend fun AnkimDao.learnedTime(
    since: Long,
    clock: Clock,
): LocalTime? = learnedTime(recentStarts(since, clock))

/** Whether Android shows no reminders, because the user switched off all notifications of the app or just these. */
fun areBlocked(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    return !manager.areNotificationsEnabled() ||
        manager.getNotificationChannel(REMINDERS)?.importance == NotificationManager.IMPORTANCE_NONE
}

/** The same for all alarms, so that a new one takes the place of the old one. */
private fun alarm(context: Context) =
    PendingIntent.getBroadcast(context, 0, Intent(context, ReminderReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)

/** Not to the minute, but also while the phone is dozing. */
private fun setAlarm(
    context: Context,
    at: Long,
) = context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm(context))

/** For the alarm, and for everything that deletes alarms or makes them wrong: a restart, an update, another time or time zone. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val app = context.applicationContext as AnkimApp
        val isElsewhere = intent.action == Intent.ACTION_TIMEZONE_CHANGED
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            val work =
                launch {
                    try {
                        // First, in case the app doesn't get to the end: without an alarm, Kurt would be silent for good.
                        setAlarm(app, System.currentTimeMillis() + RETRY_MS)
                        app.container.reminders.wake(isElsewhere)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "No reminder now", e)
                    }
                }
            // Opening the database can take longer, and can't be interrupted. It goes on, if Android lets it.
            withTimeoutOrNull(PATIENCE_MS) { work.join() }
            pending.finish()
        }
    }
}

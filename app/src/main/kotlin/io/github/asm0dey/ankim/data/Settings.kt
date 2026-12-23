package io.github.asm0dey.ankim.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.time.LocalTime

class Settings(
    private val store: DataStore<Preferences>,
) {
    val dailyMinutes: Flow<Int> = store.data.map { it[DAILY_MINUTES] ?: 15 }

    suspend fun setDailyMinutes(minutes: Int) {
        store.edit { it[DAILY_MINUTES] = minutes }
    }

    val usualTime: Flow<LocalTime?> = store.data.map { p -> p[USUAL_TIME]?.let(LocalTime::parse) }

    /** Epoch milliseconds. Only sessions after it tell when the user really studies. */
    val learnsTimeSince: Flow<Long> = store.data.map { it[LEARNS_TIME_SINCE] ?: 0 }

    /** The user's wish wins over what was learned until [now]. */
    suspend fun setUsualTime(
        time: LocalTime?,
        now: Long,
    ) {
        store.edit {
            if (time == null) {
                it.remove(USUAL_TIME)
            } else {
                it[USUAL_TIME] = time.toString()
                it[LEARNS_TIME_SINCE] = now
            }
        }
    }

    suspend fun setLearnsTimeSince(at: Long) {
        store.edit { it[LEARNS_TIME_SINCE] = at }
    }

    val eveningTime: Flow<LocalTime> = store.data.map { p -> p[EVENING_TIME]?.let(LocalTime::parse) ?: LocalTime.of(20, 30) }

    suspend fun setEveningTime(time: LocalTime) {
        store.edit { it[EVENING_TIME] = time.toString() }
    }

    val remindersOn: Flow<Boolean> = store.data.map { it[REMINDERS_ON] ?: true }

    suspend fun setRemindersOn(on: Boolean) {
        store.edit { it[REMINDERS_ON] = on }
    }

    /** Whether the user doesn't want to hear on the home screen that Android blocks the reminders. */
    val blockedHintClosed: Flow<Boolean> = store.data.map { it[BLOCKED_HINT_CLOSED] ?: false }

    suspend fun setBlockedHintClosed() {
        store.edit { it[BLOCKED_HINT_CLOSED] = true }
    }

    val newItemsPaused: Flow<Boolean> = store.data.map { it[NEW_ITEMS_PAUSED] ?: false }

    suspend fun setNewItemsPaused(paused: Boolean) {
        store.edit { it[NEW_ITEMS_PAUSED] = paused }
    }

    /** Whether the user has gone through the first steps. */
    val welcomeSeen: Flow<Boolean> = store.data.map { it[WELCOME_SEEN] ?: false }

    suspend fun setWelcomeSeen() {
        store.edit { it[WELCOME_SEEN] = true }
    }

    /** Empty means the library defaults, as [io.github.asm0dey.ankim.fsrs.Fsrs] takes it. */
    val fsrsParameters: Flow<FloatArray> =
        store.data.map { p ->
            p[FSRS_PARAMETERS]?.split(',')?.map(String::toFloat)?.toFloatArray() ?: floatArrayOf()
        }

    suspend fun setFsrsParameters(parameters: FloatArray) {
        store.edit {
            if (parameters.isEmpty()) it.remove(FSRS_PARAMETERS) else it[FSRS_PARAMETERS] = parameters.joinToString(",")
        }
    }

    /** Epoch milliseconds. */
    val lastTunedAt: Flow<Long?> = store.data.map { it[LAST_TUNED_AT] }

    suspend fun setLastTunedAt(at: Long) {
        store.edit { it[LAST_TUNED_AT] = at }
    }
}

private val DAILY_MINUTES = intPreferencesKey("daily_minutes")
private val USUAL_TIME = stringPreferencesKey("usual_time")
private val LEARNS_TIME_SINCE = longPreferencesKey("learns_time_since")
private val EVENING_TIME = stringPreferencesKey("evening_time")
private val REMINDERS_ON = booleanPreferencesKey("reminders_on")
private val BLOCKED_HINT_CLOSED = booleanPreferencesKey("blocked_hint_closed")
private val NEW_ITEMS_PAUSED = booleanPreferencesKey("new_items_paused")
private val WELCOME_SEEN = booleanPreferencesKey("welcome_seen")
private val FSRS_PARAMETERS = stringPreferencesKey("fsrs_parameters")
private val LAST_TUNED_AT = longPreferencesKey("last_tuned_at")

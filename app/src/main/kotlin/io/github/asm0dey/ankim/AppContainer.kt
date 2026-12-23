package io.github.asm0dey.ankim

import android.app.Application
import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import io.github.asm0dey.ankim.backup.Backup
import io.github.asm0dey.ankim.backup.DATABASE
import io.github.asm0dey.ankim.backup.SETTINGS
import io.github.asm0dey.ankim.backup.finishRestore
import io.github.asm0dey.ankim.data.DamagedDatabase
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.data.ankimDatabase
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.importer.DeckFiles
import io.github.asm0dey.ankim.importer.ImportJob
import io.github.asm0dey.ankim.importer.ImportWorker
import io.github.asm0dey.ankim.reminder.Reminders
import io.github.asm0dey.ankim.session.SessionEnd
import io.github.asm0dey.ankim.session.SessionRunner
import io.github.asm0dey.ankim.session.TuneWorker
import io.github.asm0dey.ankim.session.Tuner
import io.github.asm0dey.ankim.session.Voice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/** Everything that lives as long as the app. */
class AppContainer(
    context: Context,
) {
    // Before anything is opened. First, because a restore writes over what is damaged.
    val damaged = DamagedDatabase(context, DATABASE)

    init {
        if (finishRestore(context)) damaged.isReplaced()
    }

    val clock: Clock = PhoneClock
    val db = ankimDatabase(context, DATABASE).openHelperFactory(damaged.openHelpers).build()

    // Without the defaults in place of a file that can't be read, the app couldn't start, and the progress would be out of reach.
    val settings =
        Settings(
            PreferenceDataStoreFactory.create(ReplaceFileCorruptionHandler { emptyPreferences() }) {
                context.preferencesDataStoreFile(SETTINGS)
            },
        )

    /** Recordings and pictures of all decks. */
    val mediaDir = File(context.filesDir, "media")
    val backup = Backup(context, db, mediaDir).also { CoroutineScope(Dispatchers.IO).launch { it.clear() } }
    val voice = Voice(context, mediaDir)
    val runner = SessionRunner(db, { Fsrs(settings.fsrsParameters.first()) }, settings, clock, voice::canSay)
    val tuner = Tuner(db, settings, clock)

    val reminders = Reminders(context, runner, db.dao(), settings, clock)

    val deckFiles = DeckFiles(context.contentResolver, File(context.cacheDir, "import")).also { it.clear() }
    val importJob = ImportJob(context, db, { Fsrs(settings.fsrsParameters.first()) }, mediaDir)

    /** The session that has just ended, for the screen that says so. */
    var finished: Finished? = null
}

class Finished(
    val end: SessionEnd,
    val mode: Mode,
)

/** [Clock.systemDefaultZone] would keep the time zone in which the app was started. */
private object PhoneClock : Clock() {
    override fun instant(): Instant = Instant.now()

    override fun getZone(): ZoneId = ZoneId.systemDefault()

    override fun withZone(zone: ZoneId): Clock = system(zone)
}

class AnkimApp :
    Application(),
    Configuration.Provider {
    val container by lazy { AppContainer(this) }

    override val workManagerConfiguration get() = Configuration.Builder().setWorkerFactory(Workers()).build()

    private inner class Workers : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? =
            when (workerClassName) {
                TuneWorker::class.java.name -> TuneWorker(appContext, workerParameters, container.tuner)
                ImportWorker::class.java.name -> ImportWorker(appContext, workerParameters, container.importJob)
                else -> null
            }
    }
}

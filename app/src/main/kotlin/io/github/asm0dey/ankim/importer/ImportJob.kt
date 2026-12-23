package io.github.asm0dey.ankim.importer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.asm0dey.ankim.MainActivity
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Converters
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.fsrs.Fsrs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

private const val TAG = "ImportJob"

sealed interface ImportState {
    data object Idle : ImportState

    data class Running(
        val progress: Float,
        val isCancelling: Boolean = false,
    ) : ImportState

    data class Done(
        val summary: ImportSummary,
    ) : ImportState

    /** Nothing was changed. */
    data object Cancelled : ImportState

    /** Nothing was changed. The [reason] is a sentence to show to the user, null when the phone is full. */
    data class Failed(
        val reason: String?,
    ) : ImportState
}

/** What the user chose. For a text file, there is one deck and no mapping. */
data class ImportPlan(
    val decks: List<DeckChoice>,
    val mappings: List<NoteMapping>,
)

/**
 * The import that goes on when the user leaves the screen. WorkManager starts it again if the app is killed, so the file and
 * the plan are kept until it is over. An import that was killed has changed nothing.
 */
class ImportJob(
    private val context: Context,
    private val db: AnkimDatabase,
    private val fsrs: suspend () -> Fsrs,
    private val mediaDir: File,
) {
    private val directory = File(context.cacheDir, "import/job")
    private val deck = File(directory, "deck")
    private val plan = File(directory, "plan")

    // The plan is left when the app was killed. Then WorkManager goes on with the import, sooner or later.
    private val current = MutableStateFlow<ImportState>(if (plan.exists()) ImportState.Running(0f) else ImportState.Idle)
    val state: StateFlow<ImportState> = current.asStateFlow()

    /** Whether a worker has taken over, which then says how it ended. */
    private var isTaken = false

    /** When the app starts. WorkManager may have the work already, unless the app was killed just before it got it. */
    fun resume() {
        if (plan.exists()) enqueue(ExistingWorkPolicy.KEEP)
    }

    /** Takes [file] away from where it is. */
    suspend fun start(
        file: File,
        chosen: ImportPlan,
    ) {
        synchronized(this) {
            check(current.value !is ImportState.Running) { "One import at a time" }
            isTaken = false
            current.value = ImportState.Running(0f)
        }
        try {
            withContext(NonCancellable + Dispatchers.IO) {
                directory.deleteRecursively()
                directory.mkdirs()
                if (!file.renameTo(deck)) throw IOException("The deck file can't be moved")
                plan.writeText(chosen.toJson())
            }
        } catch (e: IOException) {
            Log.w(TAG, "The import can't start", e)
            directory.deleteRecursively()
            current.value = ImportState.Failed(null)
            return
        }
        enqueue(ExistingWorkPolicy.REPLACE)
    }

    private fun enqueue(policy: ExistingWorkPolicy) {
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, policy, OneTimeWorkRequestBuilder<ImportWorker>().build())
    }

    fun cancel() {
        current.update { if (it is ImportState.Running) it.copy(isCancelling = true) else it }
        // A worker says itself when it has cleaned up. One that hasn't started yet never will.
        WorkManager.getInstance(context).cancelUniqueWork(WORK).result.addListener({
            synchronized(this) {
                if (!isTaken && current.value is ImportState.Running) {
                    directory.deleteRecursively()
                    current.value = ImportState.Cancelled
                }
            }
        }, Runnable::run)
    }

    /** The user has seen how it ended. */
    fun seen() = current.update { if (it is ImportState.Running) it else ImportState.Idle }

    /** [isGivenUp] tells after a cancellation whether that was the user, and not the system that will go on with it later. */
    internal suspend fun run(isGivenUp: suspend () -> Boolean) {
        synchronized(this) {
            // Nothing is left to do after a cancellation, or if it has ended since it was asked for again.
            if (current.value == ImportState.Cancelled || (current.value !is ImportState.Running && !plan.exists())) return
            isTaken = true
            current.update { it as? ImportState.Running ?: ImportState.Running(0f) }
        }
        var done: ImportState? = null
        val end =
            try {
                withContext(Dispatchers.IO) { ImportState.Done(import()).also { done = it } }
            } catch (_: CancellationException) {
                // It can come too late, when everything is saved.
                done ?: if (withContext(NonCancellable) { isGivenUp() }) ImportState.Cancelled else ImportState.Running(0f)
            } catch (_: NotEnoughSpace) {
                ImportState.Failed(null)
            } catch (e: BadDeckFile) {
                ImportState.Failed(e.reason)
            } catch (e: Exception) {
                Log.e(TAG, "The import failed", e)
                ImportState.Failed("Something went wrong on this phone.")
            }
        // If the system stopped it, it starts over.
        if (end !is ImportState.Running) directory.deleteRecursively()
        current.value = end
    }

    private suspend fun import(): ImportSummary {
        if (!deck.exists() || !plan.exists()) throw BadDeckFile("The file is no longer there. Choose it again.")
        val chosen = planFrom(plan.readText())
        val importer = DeckImporter(db, fsrs(), mediaDir)
        if (!deck.isZip()) {
            val (name, _, language) = chosen.decks.single()
            return importer.importMarkdown(name, decode(deck.readBytes()).orEmpty(), language)
        }
        val caller = currentCoroutineContext()
        return AnkiPackage.open(deck, directory) { caller.ensureActive() }.use { pkg ->
            importer.import(pkg, chosen.decks, chosen.mappings, ::showProgress)
        }
    }

    private fun showProgress(progress: Float) = current.update { if (it is ImportState.Running) it.copy(progress = progress) else it }
}

private const val WORK = "import"
private const val CHANNEL = "import"
private const val NOTIFICATION = 1

/** Notifications that come faster than this are dropped by Android. */
private const val PAUSE_MS = 500L

/** Needs a [androidx.work.WorkerFactory] that knows the [ImportJob]. */
class ImportWorker(
    context: Context,
    params: WorkerParameters,
    private val job: ImportJob,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        coroutineScope {
            val notifying =
                launch {
                    job.state.collect {
                        if (it is ImportState.Running) show(it)
                        delay(PAUSE_MS)
                    }
                }
            job.run(::isGivenUp)
            notifying.cancel()
            Result.success()
        }

    /** A foreground service, so that Android doesn't stop the import after some minutes. */
    private suspend fun show(state: ImportState.Running) {
        try {
            val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
            setForeground(ForegroundInfo(NOTIFICATION, notification(state), type))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not allowed when the system starts it again in the background. The import goes on without.
            Log.i(TAG, "No foreground service", e)
        }
    }

    private fun notification(state: ImportState.Running): Notification {
        val context = applicationContext
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.import_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = Intent(context, MainActivity::class.java)
        val cancel = WorkManager.getInstance(context).createCancelPendingIntent(id)
        return Notification
            .Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(if (state.isCancelling) R.string.import_cancelling else R.string.import_adding))
            .setProgress(100, (state.progress * 100).roundToInt(), false)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, context.getString(R.string.cancel), cancel).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    /** WorkManager writes this down a moment after it has stopped the work. */
    private suspend fun isGivenUp(): Boolean {
        val info =
            withTimeoutOrNull(10_000) {
                WorkManager.getInstance(applicationContext).getWorkInfoByIdFlow(id).first { it?.state != WorkInfo.State.RUNNING }
            }
        return info == null || info.state == WorkInfo.State.CANCELLED
    }
}

private fun ImportPlan.toJson(): String =
    JSONObject()
        .put(
            "decks",
            JSONArray(
                decks.map {
                    JSONObject().put("name", it.name).put("ids", JSONArray(it.ankiDeckIds)).putOpt("language", it.language)
                },
            ),
        ).put(
            "mappings",
            JSONArray(
                mappings.map {
                    JSONObject()
                        .put("type", it.noteTypeKey)
                        .put("isWords", it.isWords)
                        .put("word", it.wordField)
                        .putOpt("meaning", it.meaningField)
                        .put("extras", Converters().fromExtraFields(it.extraFields))
                        .putOpt("example", it.exampleField)
                        .putOpt("note", it.noteField)
                        .putOpt("audio", it.audioField)
                        .putOpt("image", it.imageField)
                },
            ),
        ).toString()

private fun planFrom(json: String): ImportPlan {
    fun JSONObject.text(name: String) = if (has(name)) getString(name) else null

    fun <T> JSONArray.map(element: (JSONObject) -> T) = List(length()) { element(getJSONObject(it)) }

    val plan = JSONObject(json)
    return ImportPlan(
        plan.getJSONArray("decks").map { deck ->
            val ids = deck.getJSONArray("ids")
            DeckChoice(deck.getString("name"), List(ids.length(), ids::getLong).toSet(), deck.text("language"))
        },
        plan.getJSONArray("mappings").map {
            NoteMapping(
                noteTypeKey = it.getString("type"),
                isWords = it.getBoolean("isWords"),
                wordField = it.getString("word"),
                meaningField = it.text("meaning"),
                extraFields = Converters().toExtraFields(it.getString("extras")),
                exampleField = it.text("example"),
                noteField = it.text("note"),
                audioField = it.text("audio"),
                imageField = it.text("image"),
            )
        },
    )
}

package io.github.asm0dey.ankim.ui

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.backup.Backup
import io.github.asm0dey.ankim.backup.BadBackup
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.NotSaved
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.data.saving
import io.github.asm0dey.ankim.importer.NotEnoughSpace
import io.github.asm0dey.ankim.importer.removeDeck
import io.github.asm0dey.ankim.reminder.areBlocked
import io.github.asm0dey.ankim.reminder.learnedTime
import io.github.asm0dey.ankim.ui.theme.ClayButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import android.provider.Settings as PhoneSettings
import android.text.format.DateFormat as PhoneFormat

class SettingsViewModel(
    private val db: AnkimDatabase,
    val settings: Settings,
    private val mediaDir: File,
    private val backup: Backup,
    private val files: ContentResolver,
    private val clock: Clock,
) : ViewModel() {
    /** Null until they are loaded. */
    var decks by mutableStateOf<List<Deck>?>(null)
        private set

    /** Whether cards refer to files that aren't there. Android's own backup leaves them out. */
    var isMissingMedia by mutableStateOf(false)
        private set

    /** What goes on, as a string to show. All of it can take a while, because it waits for an import. */
    var busy by mutableStateOf<Int?>(null)
        private set
    private var work: Job? = null

    /** How a backup or a restore ended, until the user has seen it. */
    var news by mutableStateOf<BackupNews?>(null)
        private set

    /** The usual time as learned, while the reminders take that one. */
    val learned = settings.learnsTimeSince.map { db.dao().learnedTime(it, clock) }

    suspend fun load() {
        decks = db.dao().decks()
        isMissingMedia = withContext(Dispatchers.IO) { db.dao().usedMedia().any { !File(mediaDir, it).exists() } }
    }

    fun setUsualTime(time: LocalTime?) = save { setUsualTime(time, clock.millis()) }

    /** Until the user has seen it. */
    var notSaved by mutableStateOf<NotSaved?>(null)

    fun save(change: suspend Settings.() -> Unit) {
        viewModelScope.launch { saving({ notSaved = it }) { settings.change() } }
    }

    fun setEnabled(
        deck: Deck,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            saving({ notSaved = it }) {
                db.dao().setEnabled(deck.id, enabled)
                load()
            }
        }
    }

    fun remove(deck: Deck) =
        work(R.string.settings_removing) {
            saving({ notSaved = it }) {
                removeDeck(db, mediaDir, deck.id)
                load()
            }
        }

    fun saveBackup(target: Uri) =
        work(R.string.backup_saving) {
            // The picker makes an empty file, unless the user chose one that is there.
            val isNew = withContext(Dispatchers.IO) { size(target) == 0L }
            var isTouched = false
            var isSaved = false
            try {
                val leftOut =
                    backup.save {
                        isTouched = true
                        try {
                            // The old file can be longer.
                            files.openOutputStream(target, "wt") ?: throw IOException("The other app gives no file")
                        } catch (e: Exception) {
                            // It can have been emptied already.
                            isTouched = !hasContent(target)
                            throw e
                        }
                    }
                isSaved = true
                news = BackupNews.Saved(leftOut)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The other app can throw anything.
                Log.w("Settings", "The backup can't be saved", e)
            } finally {
                if (!isSaved) {
                    val isGone = isNew && withContext(NonCancellable + Dispatchers.IO) { delete(target) }
                    val isHalf = isTouched && !isGone
                    // Someone who cancels knows that there is no backup, but not that an older one is gone.
                    if (isHalf || currentCoroutineContext().isActive) news = BackupNews.NotSaved(isHalf)
                }
            }
        }

    /** Null if the other app doesn't know. */
    private fun size(file: Uri): Long? =
        try {
            files.query(file, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
            }
        } catch (e: Exception) {
            Log.w("Settings", "The size of the file isn't known", e)
            null
        }

    /** False if nobody can tell. */
    private fun hasContent(file: Uri): Boolean =
        try {
            files.openInputStream(file)?.use { it.read() >= 0 } ?: false
        } catch (e: Exception) {
            Log.w("Settings", "The file can't be read", e)
            false
        }

    private fun delete(target: Uri): Boolean =
        try {
            DocumentsContract.deleteDocument(files, target)
        } catch (e: Exception) {
            Log.w("Settings", "The incomplete backup stays", e)
            false
        }

    // It is closed below. Lint doesn't see that, because it is opened on another thread.
    @SuppressLint("Recycle")
    fun restore(source: Uri) =
        work(R.string.backup_restoring) {
            news =
                try {
                    val input =
                        withContext(Dispatchers.IO) { files.openInputStream(source) } ?: throw IOException("The other app gives no file")
                    input.use { backup.restore(it) }
                    BackupNews.Restored
                } catch (e: CancellationException) {
                    throw e
                } catch (e: BadBackup) {
                    BackupNews.NotRestored(e.reason)
                } catch (_: NotEnoughSpace) {
                    BackupNews.NotRestored(null)
                } catch (e: Exception) {
                    Log.w("Settings", "The backup can't be read", e)
                    BackupNews.NotRestored("This file can't be opened. Save it on your phone and choose it from there.")
                }
        }

    fun cancel() {
        work?.cancel()
    }

    fun newsSeen() {
        news = null
    }

    private fun work(
        what: Int,
        action: suspend () -> Unit,
    ) {
        if (busy != null) return
        busy = what
        work =
            viewModelScope.launch {
                try {
                    action()
                } finally {
                    busy = null
                }
            }
    }
}

sealed interface BackupNews {
    /** Without [leftOut] media, which are missing or damaged here. */
    data class Saved(
        val leftOut: Int,
    ) : BackupNews

    /** [isHalf] when the chosen file has lost what was in it. */
    data class NotSaved(
        val isHalf: Boolean,
    ) : BackupNews

    /** The app has to start again. */
    data object Restored : BackupNews

    /** The [reason] is null when the phone is full. */
    data class NotRestored(
        val reason: String?,
    ) : BackupNews
}

private enum class Asked { MINUTES, USUAL, EVENING }

@Composable
fun SettingsScreen(
    model: SettingsViewModel,
    onNotices: () -> Unit,
    onRestart: () -> Unit,
    onLeave: () -> Unit,
) {
    LaunchedEffect(model) { model.load() }
    var asked by rememberSaveable { mutableStateOf<Asked?>(null) }
    var removing by rememberSaveable { mutableStateOf<Long?>(null) }
    val settings = model.settings
    // Null for a moment, until they are read.
    val minutes by settings.dailyMinutes.collectAsStateWithLifecycle(null)
    val remindersOn by settings.remindersOn.collectAsStateWithLifecycle(null)
    val usual by settings.usualTime.collectAsStateWithLifecycle(null)
    val learned by model.learned.collectAsStateWithLifecycle(null)
    val evening by settings.eveningTime.collectAsStateWithLifecycle(null)
    val decks = model.decks
    Page(
        stringResource(R.string.settings),
        buttons = { ClayButton(stringResource(R.string.back), onLeave, Modifier.fillMaxWidth()) },
    ) {
        Group {
            ValueRow(stringResource(R.string.settings_minutes), minutes?.let { minutesText(it) }.orEmpty()) { asked = Asked.MINUTES }
        }
        Body(stringResource(R.string.settings_minutes_why))
        Group {
            SwitchRow(
                stringResource(R.string.settings_reminders),
                stringResource(R.string.settings_reminders_detail),
                remindersOn == true,
                { on -> model.save { setRemindersOn(on) } },
            )
            if (remindersOn == true) {
                ValueRow(stringResource(R.string.settings_usual), usual?.let { timeText(it) } ?: stringResource(R.string.time_unknown)) {
                    asked = Asked.USUAL
                }
                ValueRow(stringResource(R.string.settings_evening), evening?.let { timeText(it) }.orEmpty()) { asked = Asked.EVENING }
            }
        }
        if (remindersOn == true) {
            learned?.takeIf { it != usual }?.let { Body(stringResource(R.string.settings_learned, timeText(it))) }
            Blocked()
        }
        if (!decks.isNullOrEmpty()) {
            Section(stringResource(R.string.settings_decks))
            Body(stringResource(R.string.settings_decks_why))
            for (deck in decks) {
                val name = deckName(deck.name)
                Group {
                    SwitchRow(name, null, deck.enabled, { model.setEnabled(deck, it) })
                    val remove = stringResource(R.string.settings_remove_deck, name)
                    QuietButton(
                        stringResource(R.string.settings_remove),
                        { removing = deck.id },
                        Modifier.padding(horizontal = 16.dp).semantics { contentDescription = remove },
                    )
                }
            }
        }
        if (model.isMissingMedia) Body(stringResource(R.string.settings_missing_media))
        Section(stringResource(R.string.backup))
        BackupRows(model)
        Group { ValueRow(stringResource(R.string.settings_licenses), null, onNotices) }
    }
    when (asked) {
        Asked.MINUTES -> {
            ChoiceDialog(
                stringResource(R.string.settings_minutes),
                (5..60 step 5).map { Choice(it, minutesText(it)) },
                minutes ?: 0,
                onChoose = {
                    model.save { setDailyMinutes(it) }
                    asked = null
                },
                onClose = { asked = null },
            )
        }

        Asked.USUAL -> {
            TimeDialog(stringResource(R.string.settings_usual), usual, model::setUsualTime, { asked = null }, true)
        }

        Asked.EVENING -> {
            TimeDialog(stringResource(R.string.settings_evening), evening, { model.save { setEveningTime(it!!) } }, { asked = null })
        }

        null -> {}
    }
    decks?.find { it.id == removing }?.let { deck ->
        ConfirmDialog(
            stringResource(R.string.settings_remove_title, deckName(deck.name)),
            stringResource(R.string.settings_remove_why),
            stringResource(R.string.settings_remove),
            onConfirm = {
                removing = null
                model.remove(deck)
            },
            onClose = { removing = null },
        )
    }
    model.busy?.let { busy ->
        BusyDialog(stringResource(busy), onCancel = model::cancel.takeIf { busy != R.string.settings_removing })
    }
    News(model, onRestart)
    model.notSaved?.let { NotSavedDialog(it) { model.notSaved = null } }
}

@Composable
private fun BackupRows(model: SettingsViewModel) {
    var asksRestore by rememberSaveable { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(CreateDocument("application/zip")) { uri: Uri? -> uri?.let(model::saveBackup) }
    val open = rememberLauncherForActivityResult(OpenDocument()) { uri: Uri? -> uri?.let(model::restore) }
    Group {
        ValueRow(stringResource(R.string.backup_save), stringResource(R.string.backup_save_detail)) {
            save.launch("ankim-${LocalDate.now()}.zip")
        }
        ValueRow(stringResource(R.string.backup_restore), stringResource(R.string.backup_restore_detail)) { asksRestore = true }
    }
    if (asksRestore) {
        ConfirmDialog(
            stringResource(R.string.backup_restore_title),
            stringResource(R.string.backup_restore_why),
            stringResource(R.string.backup_restore_confirm),
            onConfirm = {
                asksRestore = false
                // Few apps keep the type of a file, so every file can be chosen.
                open.launch(arrayOf("*/*"))
            },
            onClose = { asksRestore = false },
        )
    }
}

@Composable
private fun News(
    model: SettingsViewModel,
    onRestart: () -> Unit,
) {
    when (val news = model.news) {
        null -> {}

        BackupNews.Restored -> {
            BusyDialog(stringResource(R.string.backup_restarting), onCancel = null)
            LaunchedEffect(Unit) { onRestart() }
        }

        is BackupNews.Saved -> {
            val missing = news.leftOut.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.backup_left_out, it, it) }
            val text = listOfNotNull(missing, stringResource(R.string.backup_saved_detail)).joinToString("\n\n")
            NewsDialog(stringResource(R.string.backup_saved), text, model::newsSeen)
        }

        is BackupNews.NotSaved -> {
            val text =
                if (news.isHalf) {
                    stringResource(R.string.backup_half_saved)
                } else {
                    "${stringResource(R.string.backup_not_saved)}\n\n${stringResource(R.string.import_unchanged)}"
                }
            NewsDialog(stringResource(R.string.import_failed), text, model::newsSeen)
        }

        is BackupNews.NotRestored -> {
            val title = stringResource(if (news.reason == null) R.string.import_no_space else R.string.import_failed)
            val text = news.reason ?: stringResource(R.string.import_no_space_detail)
            NewsDialog(title, "$text\n\n${stringResource(R.string.import_unchanged)}", model::newsSeen)
        }
    }
}

@Composable
private fun Section(title: String) =
    Text(
        title,
        Modifier.semantics { heading() },
        color = MaterialTheme.colorScheme.onBackground,
        style = MaterialTheme.typography.titleLarge,
    )

@Composable
private fun minutesText(minutes: Int) = pluralStringResource(R.plurals.minutes, minutes, minutes)

/** If Android is in the way of reminders. The user is only asked once, on the welcome, and can change it here. */
@Composable
private fun Blocked() {
    if (!isBlocked()) return
    val context = LocalContext.current
    Body(stringResource(R.string.settings_blocked))
    ClayButton(stringResource(R.string.settings_allow), { openNotificationSettings(context) }, Modifier.fillMaxWidth())
}

/** Looks again when the user comes back from Android's settings. */
@Composable
internal fun isBlocked(): Boolean {
    val context = LocalContext.current
    var isBlocked by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        isBlocked = areBlocked(context)
        onPauseOrDispose {}
    }
    return isBlocked
}

internal fun openNotificationSettings(context: Context) =
    context.startActivity(
        Intent(PhoneSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(PhoneSettings.EXTRA_APP_PACKAGE, context.packageName),
    )

/** As this phone writes it, with 12 or 24 hours. */
@Composable
internal fun timeText(time: LocalTime): String {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val format =
        remember(context, locale) {
            val hours = if (PhoneFormat.is24HourFormat(context)) "Hmm" else "hmm"
            DateTimeFormatter.ofPattern(PhoneFormat.getBestDateTimePattern(locale, hours), locale)
        }
    return format.format(time)
}

/** Every half hour. With [canBeUnknown], null can be chosen, too. */
@Composable
internal fun TimeDialog(
    title: String,
    chosen: LocalTime?,
    onChoose: (LocalTime?) -> Unit,
    onClose: () -> Unit,
    canBeUnknown: Boolean = false,
) {
    val unknown = if (canBeUnknown) listOf(Choice<LocalTime?>(null, stringResource(R.string.time_unknown))) else emptyList()
    val times = List(48) { LocalTime.of(it / 2, it % 2 * 30) }
    ChoiceDialog(
        title,
        unknown + times.map { Choice(it, timeText(it)) },
        chosen,
        onChoose = {
            onChoose(it)
            onClose()
        },
        onClose = onClose,
    )
}

/** What the licenses of the libraries demand. */
@Composable
fun NoticesScreen(onLeave: () -> Unit) {
    val title = stringResource(R.string.settings_licenses)
    val context = LocalContext.current
    val paragraphs by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { context.assets.open("NOTICE").use { it.reader().readText() } }.split("\n\n")
    }
    Column(
        Modifier
            .fillMaxSize()
            .semantics { paneTitle = title }
            .safeDrawingPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { PageTitle(title) }
            items(paragraphs) {
                Text(it.trim(), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
            }
        }
        ClayButton(stringResource(R.string.back), onLeave, Modifier.fillMaxWidth())
    }
}

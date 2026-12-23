package io.github.asm0dey.ankim.ui

import android.content.Intent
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
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.importer.removeDeck
import io.github.asm0dey.ankim.ui.theme.ClayButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import android.provider.Settings as PhoneSettings
import android.text.format.DateFormat as PhoneFormat

class SettingsViewModel(
    private val db: AnkimDatabase,
    val settings: Settings,
    private val mediaDir: File,
) : ViewModel() {
    /** Null until they are loaded. */
    var decks by mutableStateOf<List<Deck>?>(null)
        private set

    /** It can take a while, because it waits for an import. */
    var isRemoving by mutableStateOf(false)
        private set

    suspend fun load() {
        decks = db.dao().decks()
    }

    fun save(change: suspend Settings.() -> Unit) {
        viewModelScope.launch { settings.change() }
    }

    fun setEnabled(
        deck: Deck,
        enabled: Boolean,
    ) {
        viewModelScope.launch {
            db.dao().setEnabled(deck.id, enabled)
            load()
        }
    }

    fun remove(deck: Deck) {
        if (isRemoving) return
        isRemoving = true
        viewModelScope.launch {
            removeDeck(db, mediaDir, deck.id)
            load()
            isRemoving = false
        }
    }
}

private enum class Asked { MINUTES, USUAL, EVENING }

@Composable
fun SettingsScreen(
    model: SettingsViewModel,
    onNotices: () -> Unit,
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
        if (remindersOn == true) Blocked()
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
            TimeDialog(stringResource(R.string.settings_usual), usual, { model.save { setUsualTime(it) } }, { asked = null }, true)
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
    if (model.isRemoving) BusyDialog(stringResource(R.string.settings_removing))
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
    val context = LocalContext.current
    var isBlocked by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        isBlocked = !NotificationManagerCompat.from(context).areNotificationsEnabled()
        onPauseOrDispose {}
    }
    if (!isBlocked) return
    Body(stringResource(R.string.settings_blocked))
    ClayButton(
        stringResource(R.string.settings_allow),
        {
            context.startActivity(
                Intent(PhoneSettings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(PhoneSettings.EXTRA_APP_PACKAGE, context.packageName),
            )
        },
        Modifier.fillMaxWidth(),
    )
}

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

package io.github.asm0dey.ankim.ui

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.AnkimDao
import io.github.asm0dey.ankim.data.DeckProgress
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.session.Growth
import io.github.asm0dey.ankim.session.growth
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.github.asm0dey.ankim.ui.theme.ClayButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter

data class Progress(
    val decks: List<DeckProgress>,
    val growth: Growth,
)

class ProgressViewModel(
    private val dao: AnkimDao,
    private val fsrs: suspend () -> Fsrs,
    private val clock: Clock,
) : ViewModel() {
    var progress by mutableStateOf<Progress?>(null)
        private set

    suspend fun load() {
        progress = withContext(Dispatchers.Default) { Progress(dao.deckProgress(), growth(dao, fsrs(), clock.millis())) }
    }

    fun dayOf(time: Long) = Instant.ofEpochMilli(time).atZone(clock.zone).toLocalDate()
}

@Composable
fun ProgressScreen(
    model: ProgressViewModel,
    onLeave: () -> Unit,
) {
    LaunchedEffect(model) { model.load() }
    // Null for all decks.
    var chosen by rememberSaveable { mutableStateOf<Long?>(null) }
    var isAsked by rememberSaveable { mutableStateOf(false) }
    val progress = model.progress
    val all = stringResource(R.string.progress_all_decks)
    Page(
        stringResource(R.string.progress_title),
        buttons = { ClayButton(stringResource(R.string.back), onLeave, Modifier.fillMaxWidth()) },
    ) {
        if (progress == null) return@Page
        val growth = progress.growth
        val decks = progress.decks.filter { chosen == null || it.deckId == chosen }
        if (progress.decks.size > 1) {
            val name = if (chosen == null) all else decks.firstOrNull()?.let { deckName(it.name) }
            Group { ValueRow(stringResource(R.string.progress_deck), name) { isAsked = true } }
        }
        val known = decks.sumOf { it.known }
        Column {
            Text(
                pluralStringResource(R.plurals.words_known, known, known),
                color = MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.displaySmall,
            )
            Gained(known - decks.sumOf { growth.weekAgo[it.deckId] ?: 0 }, MaterialTheme.colorScheme.onBackground)
        }
        Body(stringResource(R.string.progress_known_why))
        val weeks = growth.ends.indices.map { week -> decks.sumOf { growth.known[it.deckId]?.get(week) ?: 0 } }
        if (weeks.size > 1) {
            Group { Weeks(growth.ends.map { dayText(model, it) }, weeks) }
        } else {
            Body(stringResource(R.string.progress_first_week))
        }
        for (deck in decks) Group { DeckWords(deck, growth.weekAgo[deck.deckId] ?: 0) }
    }
    if (isAsked && progress != null) {
        ChoiceDialog(
            stringResource(R.string.progress_deck),
            listOf(Choice<Long?>(null, all)) + progress.decks.map { Choice(it.deckId, deckName(it.name)) },
            chosen,
            onChoose = {
                chosen = it
                isAsked = false
            },
            onClose = { isAsked = false },
        )
    }
}

@Composable
private fun dayText(
    model: ProgressViewModel,
    time: Long,
): String {
    val locale = LocalConfiguration.current.locales[0]
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "MMMd"), locale).format(model.dayOf(time))
}

@Composable
private fun Gained(
    words: Int,
    colour: Color,
) {
    if (words != 0) Text(stringResource(R.string.progress_gained, words), color = colour, style = MaterialTheme.typography.titleMedium)
}

/** One bar for the end of each week. */
@Composable
private fun Weeks(
    days: List<String>,
    known: List<Int>,
) {
    val scheme = MaterialTheme.colorScheme
    val most = known.max().coerceAtLeast(1)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth().height(96.dp), Arrangement.spacedBy(4.dp), Alignment.Bottom) {
            for ((day, words) in days.zip(known)) {
                val spoken = stringResource(R.string.progress_week, day, words)
                Box(Modifier.weight(1f).fillMaxHeight().semantics { contentDescription = spoken }, Alignment.BottomCenter) {
                    Box(
                        Modifier
                            .widthIn(max = 24.dp)
                            .fillMaxWidth()
                            // A single word must still be seen.
                            .height(if (words == 0) 0.dp else (96.dp * words / most).coerceAtLeast(4.dp))
                            .background(scheme.primary, RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)),
                    )
                }
            }
        }
        HorizontalDivider(color = scheme.outlineVariant)
        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), Arrangement.SpaceBetween) {
            for (week in listOf(0, days.lastIndex)) {
                Text(
                    stringResource(R.string.progress_week, days[week], known[week]),
                    color = scheme.onSurface,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

@Composable
private fun DeckWords(
    deck: DeckProgress,
    weekAgo: Int,
) {
    val scheme = MaterialTheme.colorScheme
    val strength = AnkimTheme.colors.strength
    val parts =
        listOf(
            Triple(R.string.progress_very_strong, deck.veryStrong, strength[0]),
            Triple(R.string.progress_strong, deck.strong, strength[1]),
            Triple(R.string.progress_growing, deck.growing, strength[2]),
            Triple(R.string.progress_weak, deck.weak, strength[3]),
            Triple(R.string.progress_new, deck.unseen, scheme.surfaceVariant),
        ).filter { it.second > 0 }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(deckName(deck.name), color = scheme.onSurface, style = MaterialTheme.typography.titleMedium)
        if (parts.isNotEmpty()) {
            Column {
                DeckText(pluralStringResource(R.plurals.words_known, deck.known, deck.known))
                Gained(deck.known - weekAgo, scheme.onSurface)
            }
        }
        Row(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(4.dp)), Arrangement.spacedBy(2.dp)) {
            for ((_, count, colour) in parts) Box(Modifier.weight(count.toFloat()).fillMaxHeight().background(colour))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((label, count, colour) in parts) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(colour, RoundedCornerShape(3.dp)))
                    DeckText(stringResource(label, count))
                }
            }
        }
        if (deck.gaps > 0) DeckText(stringResource(R.string.progress_gaps, deck.knownGaps, deck.gaps))
        if (deck.forms > 0) DeckText(stringResource(R.string.progress_forms, deck.knownForms, deck.forms))
    }
}

@Composable
private fun DeckText(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelMedium)

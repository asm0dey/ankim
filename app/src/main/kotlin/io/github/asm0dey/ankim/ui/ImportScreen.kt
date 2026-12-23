package io.github.asm0dey.ankim.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.importer.DeckNode
import io.github.asm0dey.ankim.importer.ImportState
import io.github.asm0dey.ankim.importer.ImportSummary
import io.github.asm0dey.ankim.importer.cleanField
import io.github.asm0dey.ankim.importer.leads
import io.github.asm0dey.ankim.importer.mapNote
import io.github.asm0dey.ankim.ui.theme.ClayButton
import java.text.Collator
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ImportScreen(
    model: ImportViewModel,
    onLeave: () -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? -> uri?.let(model::open) }
    // Few apps know a type for decks, so every file can be chosen. What it is shows when it is read.
    val choose = { picker.launch(arrayOf("*/*")) }
    val back = { if (!model.back()) onLeave() }
    BackHandler(onBack = back)
    when (val now = state) {
        is ImportState.Running -> {
            Waiting(
                stringResource(if (now.isCancelling) R.string.import_cancelling else R.string.import_adding),
                now.progress,
                model::cancel.takeIf { !now.isCancelling },
                stringResource(R.string.import_leave),
                onLeave,
            )
        }

        is ImportState.Done -> {
            Done(now.summary) {
                model.seen()
                if (model.step !is ImportStep.Reading) onLeave()
            }
        }

        is ImportState.Failed -> {
            Failed(now.reason, choose, back)
        }

        ImportState.Cancelled -> {
            Choose(true, choose, back)
        }

        ImportState.Idle -> {
            when (val step = model.step) {
                is ImportStep.Choose -> Choose(step.wasCancelled, choose, back)
                ImportStep.Reading -> Waiting(stringResource(R.string.import_reading), model.progress, model::cancel)
                ImportStep.Decks -> Decks(model, back)
                ImportStep.Looking -> Waiting(stringResource(R.string.import_looking), model.progress, model::cancel)
                ImportStep.Languages -> Languages(model, back)
                is ImportStep.Cards -> Cards(model, step.number, back)
                is ImportStep.Failed -> Failed(step.reason, choose, back)
            }
        }
    }
}

@Composable
private fun Choose(
    wasCancelled: Boolean,
    onChoose: () -> Unit,
    onBack: () -> Unit,
) = Page(
    stringResource(R.string.import_title),
    buttons = {
        ClayButton(stringResource(R.string.import_choose), onChoose, Modifier.fillMaxWidth(), primary = true)
        ClayButton(stringResource(R.string.back), onBack, Modifier.fillMaxWidth())
    },
) {
    if (wasCancelled) News(stringResource(R.string.import_cancelled))
    Body(stringResource(R.string.import_what))
    Body(stringResource(R.string.import_where))
}

/** Read out by TalkBack when it appears. */
@Composable
internal fun News(text: String) =
    Text(
        text,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.onBackground,
        style = MaterialTheme.typography.titleLarge,
    )

@Composable
internal fun Waiting(
    title: String,
    /** 0 while nobody knows. */
    progress: Float,
    /** Null when it is too late. */
    onCancel: (() -> Unit)?,
    detail: String? = null,
    onLeave: (() -> Unit)? = null,
) = Page(
    title,
    buttons = {
        if (onLeave != null) ClayButton(stringResource(R.string.back_home), onLeave, Modifier.fillMaxWidth(), primary = true)
        if (onCancel != null) ClayButton(stringResource(R.string.cancel), onCancel, Modifier.fillMaxWidth())
    },
) {
    val bar = Modifier.fillMaxWidth().heightIn(min = 12.dp)
    val track = MaterialTheme.colorScheme.outlineVariant
    if (progress > 0) {
        LinearProgressIndicator({ progress }, bar, trackColor = track)
        Body(stringResource(R.string.import_percent, (progress * 100).roundToInt()))
    } else {
        LinearProgressIndicator(bar, trackColor = track)
    }
    if (detail != null) Body(detail)
}

@Composable
private fun Done(
    summary: ImportSummary,
    onDone: () -> Unit,
) = Page(
    stringResource(R.string.import_done),
    buttons = { ClayButton(stringResource(R.string.back_home), onDone, Modifier.fillMaxWidth(), primary = true) },
) {
    News(
        listOfNotNull(
            pluralStringResource(R.plurals.import_added, summary.added, summary.added),
            if (summary.updated > 0) pluralStringResource(R.plurals.import_updated, summary.updated, summary.updated) else null,
            if (summary.skipped > 0) pluralStringResource(R.plurals.import_skipped, summary.skipped, summary.skipped) else null,
        ).joinToString(),
    )
    if (summary == ImportSummary(0, 0, 0)) Body(stringResource(R.string.import_nothing_new))
}

@Composable
private fun Failed(
    reason: String?,
    onChoose: () -> Unit,
    onBack: () -> Unit,
) = Page(
    stringResource(if (reason == null) R.string.import_no_space else R.string.import_failed),
    buttons = {
        ClayButton(stringResource(R.string.import_other), onChoose, Modifier.fillMaxWidth(), primary = true)
        ClayButton(stringResource(R.string.back), onBack, Modifier.fillMaxWidth())
    },
) {
    Body(reason ?: stringResource(R.string.import_no_space_detail))
    News(stringResource(R.string.import_unchanged))
}

@Composable
private fun notes(count: Int) = pluralStringResource(R.plurals.import_notes, count, count)

@Composable
private fun Decks(
    model: ImportViewModel,
    onBack: () -> Unit,
) {
    val title = stringResource(R.string.import_which)
    val leads = remember(model.tree, model.ticked) { model.tree.leads(model.ticked).toSet() }
    val shown = remember(model.tree, model.open) { model.tree.flatMap { it.shown(model.open) } }
    val tickedNotes = remember(model.ticked) { model.ticked.sumOf { it.ownNoteCount } }
    Column(
        Modifier
            .fillMaxSize()
            .semantics { paneTitle = title }
            .safeDrawingPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        LazyColumn(Modifier.weight(1f)) {
            item {
                Column(Modifier.padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    PageTitle(title)
                    if (model.tree.any { it.children.isNotEmpty() }) Body(stringResource(R.string.import_tick_hint))
                }
            }
            items(shown) { node -> DeckRow(node, model, node in leads) }
        }
        if (leads.isEmpty()) {
            Body(stringResource(R.string.import_tick_some))
        } else {
            val decks = pluralStringResource(R.plurals.import_decks, leads.size, leads.size)
            Body(stringResource(R.string.import_total, decks, notes(tickedNotes)))
            ClayButton(stringResource(R.string.import_add), { model.decksChosen(check = false) }, Modifier.fillMaxWidth(), primary = true)
            ClayButton(stringResource(R.string.import_check), { model.decksChosen(check = true) }, Modifier.fillMaxWidth())
        }
        ClayButton(stringResource(R.string.back), onBack, Modifier.fillMaxWidth())
    }
}

private fun DeckNode.shown(open: Set<DeckNode>): List<DeckNode> =
    listOf(this) + if (this in open) children.flatMap { it.shown(open) } else emptyList()

/** Deeper levels stay where this one is, or their names would have no room. */
private const val MAX_INDENT = 3

@Composable
private fun DeckRow(
    node: DeckNode,
    model: ImportViewModel,
    isLead: Boolean,
) = Row(Modifier.padding(start = 12.dp * node.depth.coerceAtMost(MAX_INDENT)), verticalAlignment = Alignment.CenterVertically) {
    val branch = remember(node) { node.branch() }
    val count = branch.count { it in model.ticked }
    val tick =
        if (count == 0) {
            ToggleableState.Off
        } else if (count == branch.size) {
            ToggleableState.On
        } else {
            ToggleableState.Indeterminate
        }
    val label = node.label.take(MAX_LABEL)
    Row(
        Modifier
            .weight(1f)
            .clip(RoundedCornerShape(12.dp))
            .triStateToggleable(tick, role = Role.Checkbox) { model.toggle(node) }
            .heightIn(min = 56.dp)
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TriStateCheckbox(tick, onClick = null)
        val notes = notes(node.noteCount)
        Column {
            Text(label, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.titleMedium)
            Text(
                if (isLead) "$notes, ${stringResource(R.string.import_own_deck)}" else notes,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    if (node.children.isNotEmpty()) {
        val isOpen = node in model.open
        val action = stringResource(if (isOpen) R.string.import_close else R.string.import_open, label)
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button) { model.toggleOpen(node) }
                .semantics { contentDescription = action },
            contentAlignment = Alignment.Center,
        ) {
            val color = MaterialTheme.colorScheme.onBackground
            Canvas(Modifier.size(16.dp).rotate(if (isOpen) 180f else 0f)) {
                val tip = Offset(size.width / 2, size.height * 0.75f)
                for (x in listOf(0f, size.width)) drawLine(color, Offset(x, size.height * 0.25f), tip, 3.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

private const val MAX_LABEL = 100

/** The languages that Android knows, by their names. */
@Composable
internal fun languageChoices(none: String): List<Choice<String?>> {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale, none) {
        val order = Collator.getInstance(locale)
        val languages = Locale.getAvailableLocales().mapTo(HashSet()) { it.language } - ""
        listOf(Choice<String?>(null, none)) +
            languages.map { Choice<String?>(it, languageName(it, locale)) }.sortedWith { a, b -> order.compare(a.label, b.label) }
    }
}

private fun languageName(
    tag: String,
    locale: Locale,
) = Locale.forLanguageTag(tag).getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }

@Composable
internal fun languageName(tag: String?): String =
    if (tag == null) stringResource(R.string.import_no_language) else languageName(tag, LocalConfiguration.current.locales[0])

@Composable
private fun Languages(
    model: ImportViewModel,
    onBack: () -> Unit,
) {
    var asked by rememberSaveable { mutableStateOf<Int?>(null) }
    val names = model.names.map { deckName(it) }
    val title = stringResource(if (names.size == 1) R.string.import_language else R.string.import_languages)
    Page(
        title,
        buttons = {
            val next = if (model.isLastPage) R.string.import_add else R.string.next
            ClayButton(stringResource(next), model::languagesChosen, Modifier.fillMaxWidth(), primary = true)
            ClayButton(stringResource(R.string.back), onBack, Modifier.fillMaxWidth())
        },
    ) {
        Body(stringResource(R.string.import_language_why))
        Group {
            names.forEachIndexed { number, name -> ValueRow(name, languageName(model.languages[number])) { asked = number } }
        }
        val first = model.languages.first()
        if (model.languages.distinct().size > 1) {
            QuietButton(stringResource(R.string.import_all_the_same, languageName(first)), { model.setAllLanguages(first) })
        }
    }
    val number = asked ?: return
    ChoiceDialog(
        names[number],
        languageChoices(stringResource(R.string.import_no_language)),
        model.languages[number]?.let { Locale.forLanguageTag(it).language },
        onChoose = {
            model.setLanguage(number, it)
            asked = null
        },
        onClose = { asked = null },
        canSearch = true,
    )
}

/** For people. In the database, levels are separated as in Anki. */
@Composable
internal fun deckName(name: String) = name.replace("::", " › ").ifBlank { stringResource(R.string.import_text_deck) }

@Composable
private fun Cards(
    model: ImportViewModel,
    number: Int,
    onBack: () -> Unit,
) {
    val answer = model.answers[model.asked[number]]
    val type = answer.question.type
    val sides = answer.sides
    // Null, or whether the word is asked for.
    var asked by rememberSaveable(number) { mutableStateOf<Boolean?>(null) }
    Page(
        stringResource(R.string.import_cards_title),
        buttons = {
            val next = if (number + 1 < model.asked.size) R.string.next else R.string.import_add
            ClayButton(stringResource(next), { model.cardsChosen(number) }, Modifier.fillMaxWidth(), primary = true)
            ClayButton(stringResource(R.string.back), onBack, Modifier.fillMaxWidth())
        },
    ) {
        Body(stringResource(R.string.import_cards_of, number + 1, model.asked.size, type.name.take(MAX_LABEL)))
        Samples(answer)
        when (answer.question.fixed) {
            true -> {
                Body(stringResource(R.string.import_fixed_words))
            }

            false -> {
                Body(stringResource(R.string.import_fixed_cards))
            }

            null -> {
                if (answer.canBeWords) {
                    Column(Modifier.selectableGroup()) {
                        Group {
                            RadioRow(stringResource(R.string.import_words), stringResource(R.string.import_words_detail), answer.isWords) {
                                model.change(answer.asWords(true))
                            }
                            RadioRow(
                                stringResource(R.string.import_not_words),
                                stringResource(R.string.import_not_words_detail),
                                !answer.isWords,
                            ) { model.change(answer.copy(isWords = false)) }
                        }
                    }
                }
            }
        }
        if (answer.isWords) {
            Group {
                ValueRow(stringResource(R.string.import_word), answer.word.take(MAX_LABEL)) { asked = true }
                ValueRow(stringResource(R.string.import_meaning), answer.meaning.orEmpty().take(MAX_LABEL)) { asked = false }
            }
            ClayButton(stringResource(R.string.import_swap), { model.change(answer.swapped()) }, Modifier.fillMaxWidth())
            if (sides.extraFields.isNotEmpty()) {
                Text(
                    stringResource(R.string.import_extras),
                    color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.titleLarge,
                )
                Group {
                    for (field in sides.extraFields) {
                        val values =
                            if (field.options.isNotEmpty()) {
                                field.options.joinToString().take(MAX_LABEL)
                            } else {
                                answer
                                    .example(
                                        field.name,
                                    ) { it !in field.ignored }
                                    ?.let { stringResource(R.string.import_extra_example, it) }
                            }
                        SwitchRow(field.name.take(MAX_LABEL), values, field.name !in answer.off, { isOn ->
                            model.change(answer.copy(off = if (isOn) answer.off - field.name else answer.off + field.name))
                        })
                    }
                }
            }
        }
    }
    val isWord = asked ?: return
    ChoiceDialog(
        stringResource(if (isWord) R.string.import_word else R.string.import_meaning),
        type.fields.distinct().map { Choice(it, it.take(MAX_LABEL), answer.example(it) { true }) },
        if (isWord) answer.word else answer.meaning.orEmpty(),
        onChoose = {
            model.change(if (isWord) answer.withWord(it) else answer.withMeaning(it))
            asked = null
        },
        onClose = { asked = null },
    )
}

/** What the first sample with a text in this field has there. */
private fun CardsAnswer.example(
    field: String,
    isGood: (String) -> Boolean,
): String? {
    val at = question.type.fields.indexOf(field)
    return question.samples
        .map { cleanField(it.fields[at]).text }
        .firstOrNull { it.isNotEmpty() && isGood(it) }
        ?.take(MAX_LABEL)
}

/** The sample notes as they will be in the app. */
@Composable
private fun Samples(answer: CardsAnswer) {
    val cards =
        remember(answer) {
            val mapping = answer.mapping
            answer.question.samples.map { mapNote(it, answer.question.type, mapping).firstOrNull() }
        }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (card in cards) {
            Group {
                val padding = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).semantics(mergeDescendants = true) {}
                if (card == null) {
                    RowText(stringResource(R.string.import_sample_skipped), null, padding)
                } else {
                    val noText = stringResource(R.string.import_no_text)
                    RowText(card.front.ifEmpty { noText }, card.back.ifEmpty { noText }, padding)
                }
            }
        }
    }
}

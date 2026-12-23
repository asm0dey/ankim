package io.github.asm0dey.ankim.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.NotSaved
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.github.asm0dey.ankim.ui.theme.ClayButton
import io.github.asm0dey.ankim.ui.theme.clay

/** A screen with a title and, at the bottom, what to do next. */
@Composable
internal fun Page(
    title: String,
    buttons: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) = Column(
    Modifier
        .fillMaxSize()
        .semantics { paneTitle = title }
        .safeDrawingPadding()
        .padding(20.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
) {
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        PageTitle(title)
        content()
    }
    buttons()
}

@Composable
internal fun PageTitle(text: String) =
    Text(
        text,
        Modifier.semantics { heading() },
        color = MaterialTheme.colorScheme.onBackground,
        style = MaterialTheme.typography.headlineSmall,
    )

@Composable
internal fun Body(text: String) = Text(text, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyLarge)

/** White clay for rows that belong together. */
@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) =
    Column(
        Modifier
            .fillMaxWidth()
            .clay(MaterialTheme.colorScheme.surface, AnkimTheme.colors.edge)
            // For the touches on its rows
            .clip(RoundedCornerShape(24.dp))
            .padding(vertical = 8.dp),
        content = content,
    )

/** The two lines of a row. */
@Composable
internal fun RowText(
    label: String,
    detail: String?,
    modifier: Modifier = Modifier,
) = Column(modifier) {
    Text(
        label,
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.titleMedium,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )
    if (detail != null) {
        Text(
            detail,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 6,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val rowPadding = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)

/** What can be changed, with how it is now. */
@Composable
internal fun ValueRow(
    label: String,
    value: String?,
    onClick: () -> Unit,
) = RowText(
    label,
    value,
    Modifier
        .fillMaxWidth()
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp)
        .then(rowPadding),
)

@Composable
internal fun SwitchRow(
    label: String,
    detail: String?,
    isOn: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) = Row(
    modifier
        .fillMaxWidth()
        .toggleable(isOn, role = Role.Switch, onValueChange = onChange)
        .heightIn(min = 48.dp)
        .then(rowPadding),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    RowText(label, detail, Modifier.weight(1f))
    Switch(isOn, onCheckedChange = null)
}

@Composable
internal fun RadioRow(
    label: String,
    detail: String?,
    isChosen: Boolean,
    onChoose: () -> Unit,
) = Row(
    Modifier
        .fillMaxWidth()
        .selectable(isChosen, role = Role.RadioButton, onClick = onChoose)
        .heightIn(min = 48.dp)
        .then(rowPadding),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    RadioButton(isChosen, onClick = null)
    RowText(label, detail, Modifier.weight(1f))
}

internal class Choice<T>(
    val value: T,
    val label: String,
    val detail: String? = null,
)

@Composable
private fun ClayDialog(
    onClose: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) = Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
    Column(
        Modifier
            .safeDrawingPadding()
            .imePadding()
            .padding(16.dp)
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .clay(MaterialTheme.colorScheme.background, AnkimTheme.colors.edge, corner = 28.dp)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/** Picks one of a list, which starts at the one that is [chosen]. */
@Composable
internal fun <T> ChoiceDialog(
    title: String,
    choices: List<Choice<T>>,
    chosen: T,
    onChoose: (T) -> Unit,
    onClose: () -> Unit,
    canSearch: Boolean = false,
) = ClayDialog(onClose) {
    PageTitle(title)
    val search = rememberTextFieldState()
    if (canSearch) {
        OutlinedTextField(search, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.search)) })
    }
    val text = search.text.trim()
    val found = if (text.isEmpty()) choices else choices.filter { it.label.contains(text, ignoreCase = true) }
    val list = rememberLazyListState(choices.indexOfFirst { it.value == chosen }.coerceAtLeast(0))
    LazyColumn(Modifier.weight(1f, fill = false), list) {
        items(found) { choice -> RadioRow(choice.label, choice.detail, choice.value == chosen) { onChoose(choice.value) } }
    }
    ClayButton(stringResource(R.string.cancel), onClose, Modifier.fillMaxWidth())
}

/** Asks before something that can't be undone. */
@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    onConfirm: () -> Unit,
    onClose: () -> Unit,
) = ClayDialog(onClose) {
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageTitle(title)
        Body(text)
    }
    ClayButton(stringResource(R.string.cancel), onClose, Modifier.fillMaxWidth(), primary = true)
    ClayButton(confirm, onConfirm, Modifier.fillMaxWidth(), textColor = MaterialTheme.colorScheme.error)
}

/** While the user has to wait. */
@Composable
internal fun BusyDialog(
    text: String,
    onCancel: (() -> Unit)?,
) = ClayDialog(onClose = {}) {
    News(text)
    LinearProgressIndicator(Modifier.fillMaxWidth().height(12.dp), trackColor = MaterialTheme.colorScheme.outlineVariant)
    if (onCancel != null) ClayButton(stringResource(R.string.cancel), onCancel, Modifier.fillMaxWidth())
}

@Composable
internal fun NewsDialog(
    title: String,
    text: String,
    onClose: () -> Unit,
    /** What the user can do about it. */
    action: @Composable () -> Unit = {},
) = ClayDialog(onClose) {
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PageTitle(title)
        Body(text)
    }
    action()
    ClayButton(stringResource(R.string.close), onClose, Modifier.fillMaxWidth(), primary = true)
}

@Composable
internal fun NotSavedDialog(
    what: NotSaved,
    onClose: () -> Unit,
) = NewsDialog(
    stringResource(if (what.isFull) R.string.import_no_space else R.string.import_failed),
    stringResource(if (what.isFull) R.string.no_space_detail else R.string.not_saved),
    onClose,
)

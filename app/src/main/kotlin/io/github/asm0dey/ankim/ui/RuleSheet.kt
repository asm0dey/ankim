package io.github.asm0dey.ankim.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.ui.theme.ClayButton

/** The deck's explanation. Lines with tabs are the rows of a table. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RuleSheet(
    note: String,
    onClose: () -> Unit,
) = ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
    Column(
        Modifier
            .weight(1f, fill = false)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for (part in parts(note)) {
            if (part.first().size > 1) {
                Table(part)
            } else {
                Text(
                    part.joinToString("\n") { it.single() },
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
    ClayButton(
        stringResource(R.string.close),
        onClose,
        Modifier.fillMaxWidth().padding(20.dp).navigationBarsPadding(),
        primary = true,
    )
}

/** Lines as lists of cells, with neighbouring lines of the same kind together. */
internal fun parts(note: String): List<List<List<String>>> {
    val parts = mutableListOf<MutableList<List<String>>>()
    for (cells in note.trim('\n').lines().map { it.split('\t') }) {
        val last = parts.lastOrNull()
        if (last != null && (last.first().size > 1) == (cells.size > 1)) last += cells else parts += mutableListOf(cells)
    }
    return parts
}

/** Each column is as wide as its widest cell. Cells are placed row by row, as TalkBack reads them. */
@Composable
private fun Table(rows: List<List<String>>) {
    val line = MaterialTheme.colorScheme.outlineVariant
    val columns = rows.maxOf { it.size }
    Layout(
        content = {
            for (row in rows) {
                for (column in 0 until columns) {
                    Text(
                        row.getOrElse(column) { "" },
                        Modifier
                            .drawBehind { drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 2.dp.toPx()) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Start,
                    )
                }
            }
        },
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) { cells, _ ->
        val widest = 240.dp.roundToPx()
        val widths = IntArray(columns) { column -> rows.indices.maxOf { cells[it * columns + column].maxIntrinsicWidth(Int.MAX_VALUE) } }
        widths.forEachIndexed { column, width -> widths[column] = width.coerceAtMost(widest) }
        val heights = IntArray(rows.size) { row -> (0 until columns).maxOf { cells[row * columns + it].minIntrinsicHeight(widths[it]) } }
        val placeables = cells.mapIndexed { i, cell -> cell.measure(Constraints.fixed(widths[i % columns], heights[i / columns])) }
        layout(widths.sum(), heights.sum()) {
            var y = 0
            for (row in rows.indices) {
                var x = 0
                for (column in 0 until columns) {
                    placeables[row * columns + column].placeRelative(x, y)
                    x += widths[column]
                }
                y += heights[row]
            }
        }
    }
}

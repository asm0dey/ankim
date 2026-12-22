package io.github.asm0dey.ankim.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.github.asm0dey.ankim.ui.theme.clay

/** For what isn't the main thing on a screen. */
@Composable
internal fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) = Box(
    modifier
        .clip(RoundedCornerShape(12.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
    contentAlignment = Alignment.Center,
) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onBackground,
        style = MaterialTheme.typography.labelMedium,
        textDecoration = TextDecoration.Underline,
    )
}

/** What a question is about. */
@Composable
internal fun Card(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = Column(
    modifier
        .fillMaxWidth()
        .clay(MaterialTheme.colorScheme.surface, AnkimTheme.colors.edge, corner = 28.dp, depth = 6.dp)
        .padding(horizontal = 16.dp, vertical = 24.dp),
    verticalArrangement = Arrangement.spacedBy(8.dp),
    horizontalAlignment = Alignment.CenterHorizontally,
    content = content,
)

/** Large for a word, smaller for long words and sentences. [language] tells how to hyphenate, and how TalkBack reads it. */
@Composable
internal fun promptStyle(
    text: String,
    language: String?,
): TextStyle {
    val longest = text.split(' ', '\n').maxOf(String::length)
    val style =
        when {
            text.length <= 40 && longest <= 12 -> MaterialTheme.typography.displaySmall
            text.length <= 120 && longest <= 18 -> MaterialTheme.typography.headlineSmall
            else -> MaterialTheme.typography.titleLarge
        }
    return style.copy(
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        // Only when needed, because a hyphenated heading is harder to read.
        hyphens = if (longest > 12) Hyphens.Auto else Hyphens.None,
        lineBreak = LineBreak.Heading,
        localeList = language?.let(::LocaleList),
    )
}

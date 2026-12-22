package io.github.asm0dey.ankim.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.importer.GAP
import io.github.asm0dey.ankim.session.Exercise
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.github.asm0dey.ankim.ui.theme.ClayButton
import kotlinx.coroutines.launch
import kotlin.math.abs

// The middle of the session screen, for each kind of exercise.

/** What is asked, and after the answer the same without the gap. */
@Composable
internal fun Prompt(
    question: SessionUi.Question,
    text: String,
    onListen: () -> Unit,
) = Card {
    val kind = question.track.track.kind
    // A meaning isn't in the deck's language, and a plain card can be in any.
    val language = question.track.language.takeIf { kind == TrackKind.UNDERSTAND || kind == TrackKind.FIELD }
    Text(text, style = promptStyle(text, language))
    // The same word can have several meanings, each with another article.
    if (kind == TrackKind.FIELD) Below(question.item.back)
    val isSoundAnswer = kind != TrackKind.UNDERSTAND
    if (question.canSay && (question.isAnswered || !isSoundAnswer)) QuietButton(stringResource(R.string.listen), onListen)
}

@Composable
private fun Below(text: String) =
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
    )

/** For a word that is heard and not shown. */
@Composable
internal fun Listening(
    onListen: () -> Unit,
    onCantListen: () -> Unit,
) = Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    ClayButton(stringResource(R.string.play_word), onListen, Modifier.fillMaxWidth().heightIn(min = 96.dp), primary = true)
    QuietButton(stringResource(R.string.cant_listen), onCantListen, Modifier.align(Alignment.CenterHorizontally))
}

@Composable
internal fun Options(
    question: SessionUi.Question,
    options: List<String>,
    onPick: (String) -> Unit,
) = Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    val colors = AnkimTheme.colors
    for (option in options) {
        val index = choiceIndex(question, option)
        val color = if (index == null) Color.Unspecified else colors.choices.getOrElse(index) { colors.neutralChoice }
        ClayButton(option, { onPick(option) }, Modifier.fillMaxWidth(), textColor = color)
    }
}

/** The place of a choice field's value among all of them, which decides its colour. Null for other options. */
internal fun choiceIndex(
    question: SessionUi.Question,
    option: String,
): Int? =
    question.item.extras
        .find { it.name == question.exercise.label }
        ?.options
        ?.indexOf(option)
        ?.takeIf { it >= 0 }

/** The sentence with the field in it. When it is answered, the whole sentence. */
@Composable
internal fun GapSentence(
    question: SessionUi.Question,
    gap: Gap,
    typed: TextFieldState,
    onEnter: () -> Unit,
    onListen: () -> Unit,
) = Card {
    val style = promptStyle(gap.sentence.replace(GAP, ""), question.track.language)
    if (question.isAnswered) {
        Text(filled(gap), style = style)
    } else {
        BoxWithConstraints {
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            val width =
                with(density) {
                    val text =
                        maxOf(measurer.measure(gap.hint.orEmpty(), style).size.width, measurer.measure("${typed.text}", style).size.width)
                    // The cursor needs a little room, too.
                    (text.toDp() + GAP_PADDING * 2 + 4.dp).coerceIn(96.dp.coerceAtMost(maxWidth), maxWidth).toSp()
                }
            val height = with(density) { maxOf(style.fontSize.toDp() * 1.25f + 12.dp, 48.dp).toSp() }
            val field =
                InlineTextContent(Placeholder(width, height, PlaceholderVerticalAlign.Center)) {
                    AnswerField(
                        typed,
                        question.track.language,
                        gap.hint,
                        style.copy(textAlign = TextAlign.Start),
                        onEnter,
                        Modifier.fillMaxSize(),
                    )
                }
            val name = stringResource(R.string.gap)
            val sentence =
                remember(gap, name) {
                    buildAnnotatedString {
                        append(gap.sentence.substringBefore(GAP))
                        appendInlineContent(GAP, name)
                        append(gap.sentence.substringAfter(GAP))
                    }
                }
            // A line with the field is higher than the others.
            Text(sentence, style = style.copy(lineHeight = TextUnit.Unspecified), inlineContent = mapOf(GAP to field))
        }
    }
    gap.meaning?.let { Below(it) }
    if (question.isAnswered && question.canSay) QuietButton(stringResource(R.string.listen), onListen)
}

/** The whole sentence, with the answer marked. */
@Composable
private fun filled(gap: Gap): AnnotatedString {
    val mark = SpanStyle(color = AnkimTheme.colors.good, textDecoration = TextDecoration.Underline)
    return buildAnnotatedString {
        append(gap.sentence.substringBefore(GAP))
        withStyle(mark) { append(gap.answer) }
        append(gap.sentence.substringAfter(GAP))
    }
}

/** The sentence, with what is known about the answer in the gap. */
internal fun gapToFlip(
    gap: Gap,
    muted: Color,
): AnnotatedString =
    buildAnnotatedString {
        val hint = gap.hint ?: return@buildAnnotatedString append(gap.sentence)
        append(gap.sentence.substringBefore(GAP))
        // Isolated, because the first letter gives a text its direction, and that must not be one of the hint.
        withStyle(SpanStyle(color = muted)) { append("[…\u00A0(\u2068$hint\u2069)]") }
        append(gap.sentence.substringAfter(GAP))
    }

/** [gapToFlip], with words for the signs that TalkBack doesn't read. */
@Composable
private fun GapToFlip(
    gap: Gap,
    language: String?,
) {
    val shown = gapToFlip(gap, MaterialTheme.colorScheme.onSurfaceVariant)
    val name = gap.hint?.let { stringResource(R.string.gap_with_hint, it) } ?: stringResource(R.string.gap)
    val read = gap.sentence.replace(GAP, "($name)")
    Text(shown, Modifier.clearAndSetSemantics { text = AnnotatedString(read) }, style = promptStyle(shown.text, language))
}

/** A card to tap, and then to swipe: to the left if it was forgotten, to the right if not. */
@Composable
internal fun FlipCard(
    question: SessionUi.Question,
    exercise: Exercise.Flip,
    onFlip: () -> Unit,
    onRate: (Boolean) -> Unit,
    onListen: () -> Unit,
) {
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val far = with(LocalDensity.current) { 96.dp.toPx() }
    val fast = with(LocalDensity.current) { 600.dp.toPx() }
    val kind = question.track.track.kind
    val language = question.track.language
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val tap =
        Modifier.clickable(
            interaction,
            indication = null,
            onClickLabel = stringResource(R.string.flip_card),
            role = Role.Button,
            onClick = onFlip,
        )
    Card(
        Modifier
            .graphicsLayer {
                translationX = offset.value
                rotationZ = offset.value / size.width * 8
            }.draggable(
                rememberDraggableState { scope.launch { offset.snapTo(offset.value + it) } },
                Orientation.Horizontal,
                enabled = question.isFlipped,
                onDragStopped = { velocity ->
                    if (abs(velocity) > fast) {
                        onRate(velocity > 0)
                    } else if (abs(offset.value) > far) {
                        onRate(offset.value > 0)
                    }
                    offset.animateTo(0f)
                },
            ).then(if (focused) Modifier.border(3.dp, MaterialTheme.colorScheme.onBackground, RoundedCornerShape(28.dp)) else Modifier)
            .then(if (question.isFlipped) Modifier else tap)
            // So that TalkBack reads the back as soon as it is there.
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 220.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val gap = question.item.gap?.takeIf { question.isGap }
            val asks = language.takeIf { kind == TrackKind.UNDERSTAND || kind == TrackKind.FIELD }
            val answers = language.takeIf { kind == TrackKind.RECALL || kind == TrackKind.FIELD }
            when {
                !question.isFlipped && gap != null -> {
                    GapToFlip(gap, language)
                }

                !question.isFlipped -> {
                    Text(exercise.front, style = promptStyle(exercise.front, asks))
                }

                gap != null -> {
                    Text(filled(gap), style = promptStyle(exercise.back, language))
                }

                else -> {
                    Below(exercise.front)
                    Text(exercise.back, style = promptStyle(exercise.back, answers))
                }
            }
            if (gap != null) gap.meaning?.let { Below(it) }
            if (kind == TrackKind.FIELD) Below(question.item.back)
            if (question.isFlipped && question.picture != null) {
                // Leaves room for the texts and the buttons.
                val highest =
                    with(LocalDensity.current) {
                        LocalWindowInfo.current.containerSize.height
                            .toDp()
                    } * 0.22f
                Picture(question.picture, Modifier.heightIn(max = highest))
            }
        }
    }
    if (question.isFlipped && question.canSay) QuietButton(stringResource(R.string.listen), onListen, Modifier.fillMaxWidth())
}

/** For an answer that isn't in a sentence. */
@Composable
internal fun wordFieldStyle(): TextStyle = MaterialTheme.typography.titleLarge

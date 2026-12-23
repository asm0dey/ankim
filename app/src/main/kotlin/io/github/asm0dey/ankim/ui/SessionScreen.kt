package io.github.asm0dey.ankim.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.session.Exercise
import io.github.asm0dey.ankim.session.SessionEnd
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.github.asm0dey.ankim.ui.theme.ClayButton
import kotlinx.coroutines.delay

@Composable
fun SessionScreen(
    model: SessionViewModel,
    onLeave: () -> Unit,
    onOver: (SessionEnd) -> Unit,
) {
    // Outside of the question, so that it is there again after the app was killed.
    val typed = rememberTextFieldState()
    LifecycleStartEffect(model) {
        model.onShown()
        onStopOrDispose { model.onHidden() }
    }
    when (val ui = model.ui) {
        SessionUi.Loading -> Loading()
        is SessionUi.NothingToStudy -> NothingToStudy(ui.hasNewTomorrow, onLeave)
        is SessionUi.NotSaved -> NotSaved(ui.isFull, model::tryAgain, onLeave)
        is SessionUi.Over -> LaunchedEffect(ui) { onOver(ui.end) }
        is SessionUi.Question -> QuestionScreen(model, ui, typed, onLeave)
    }
}

@Composable
private fun Loading() {
    var isSlow by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(400)
        isSlow = true
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { if (isSlow) CircularProgressIndicator() }
}

@Composable
private fun NothingToStudy(
    hasNewTomorrow: Boolean,
    onLeave: () -> Unit,
) = Message(
    stringResource(R.string.nothing_to_study),
    stringResource(if (hasNewTomorrow) R.string.new_tomorrow else R.string.nothing_to_study_more),
) {
    ClayButton(stringResource(R.string.back_home), onLeave, Modifier.fillMaxWidth(), primary = true)
}

@Composable
private fun NotSaved(
    isFull: Boolean,
    onTryAgain: () -> Unit,
    onLeave: () -> Unit,
) = Message(
    stringResource(if (isFull) R.string.import_no_space else R.string.import_failed),
    stringResource(if (isFull) R.string.session_no_space else R.string.session_not_saved),
) {
    ClayButton(stringResource(R.string.try_again), onTryAgain, Modifier.fillMaxWidth(), primary = true)
    ClayButton(stringResource(R.string.back_home), onLeave, Modifier.fillMaxWidth())
}

/** Instead of a question. */
@Composable
private fun Message(
    title: String,
    text: String,
    buttons: @Composable () -> Unit,
) = Column(
    Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp),
    verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
) {
    val scheme = MaterialTheme.colorScheme
    Text(
        title,
        Modifier.semantics { heading() },
        color = scheme.onBackground,
        style = MaterialTheme.typography.headlineSmall,
    )
    Text(
        text,
        color = scheme.onBackground,
        style = MaterialTheme.typography.bodyLarge,
    )
    buttons()
}

@Composable
private fun QuestionScreen(
    model: SessionViewModel,
    question: SessionUi.Question,
    typed: TextFieldState,
    onLeave: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    var rule by rememberSaveable { mutableStateOf<String?>(null) }

    fun feel(isRight: Boolean) = haptics.performHapticFeedback(if (isRight) HapticFeedbackType.Confirm else HapticFeedbackType.Reject)

    fun feelVerdict() {
        val rating = (model.ui as? SessionUi.Question)?.verdict?.rating
        if (rating != null) feel(rating != Rating.AGAIN)
    }

    fun check(isEnter: Boolean) {
        // Enter on an empty field is a slip. The button says "I don't know" then.
        if (isEnter && typed.text.isBlank()) return
        if (model.type(question, "${typed.text}")) {
            typed.clearText()
            feelVerdict()
        }
    }

    // After the last answer there is no session to leave any more.
    BackHandler(model.isOver) { model.goOn(question) }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .imePadding(),
    ) {
        val highestPanel = maxHeight * 0.7f
        val isTyping = question.exercise is Exercise.Type && !question.isAnswered
        // A phone on its side: above the keyboard there is only room for the question.
        val isLow = isTyping && maxHeight < LOW && WindowInsets.ime.getBottom(LocalDensity.current) > 0

        @Composable
        fun CheckButton(modifier: Modifier) =
            ClayButton(
                stringResource(if (typed.text.isBlank()) R.string.dont_know else R.string.check),
                { check(isEnter = false) },
                modifier,
                primary = typed.text.isNotBlank(),
            )
        Column(Modifier.fillMaxSize().padding(top = 12.dp)) {
            if (!isLow) {
                TopBar(
                    question,
                    model.mode,
                    onClose = { if (model.isOver) model.goOn(question) else onLeave() },
                    onSwitch = { if (model.switchMode(question)) typed.clearText() },
                )
            }
            Notice(question)
            key(question.number) {
                Middle(
                    question,
                    model.isQuiet,
                    typed,
                    Modifier.weight(1f),
                    onPick = { if (model.pick(question, it)) feelVerdict() },
                    onEnter = { check(isEnter = true) },
                    onFlip = { model.flip(question) },
                    onRate = { if (model.rate(question, it)) feel(it) },
                    onListen = { model.say(question) },
                    onCantListen = { model.cantListen(question) },
                    onRule = { rule = question.item.note },
                    below = { if (isLow) CheckButton(Modifier.fillMaxWidth()) },
                )
                when {
                    question.isAnswered -> {
                        VerdictPanel(
                            question,
                            Modifier.heightIn(max = highestPanel),
                            onContinue = { model.goOn(question) },
                            onKnow = { model.know(question) },
                            onRule = { rule = question.item.note },
                            onWrong = { model.remove(question) },
                        )
                    }

                    isTyping -> {
                        if (!isLow) CheckButton(Modifier.bottom())
                    }

                    question.isFlipped -> {
                        FlipButtons(
                            question,
                            onRate = { if (model.rate(question, it)) feel(it) },
                            onKnow = { model.know(question) },
                            onWrong = { model.remove(question) },
                        )
                    }
                }
            }
        }
    }
    rule?.let { RuleSheet(it, onClose = { rule = null }) }
}

private val LOW = 280.dp

/** For buttons that are always at the bottom, above the keyboard. */
private fun Modifier.bottom() = navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp).fillMaxWidth()

@Composable
private fun TopBar(
    question: SessionUi.Question,
    mode: Mode,
    onClose: () -> Unit,
    onSwitch: () -> Unit,
) = Row(
    Modifier.padding(horizontal = 20.dp),
    horizontalArrangement = Arrangement.spacedBy(12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val close = stringResource(R.string.close_session)
    ClayButton("✕", onClose, Modifier.widthIn(min = 48.dp).semantics { contentDescription = close })
    val done = question.done + if (question.isRight) 1 else 0
    val progress by animateFloatAsState(done.toFloat() / question.total.coerceAtLeast(1), tween(300), label = "progress")
    Box(
        Modifier
            .weight(1f)
            .height(16.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surface)
            .progressSemantics(done.toFloat() / question.total.coerceAtLeast(1)),
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)))
    }
    val toFlip = mode == Mode.PRACTICE
    val long = stringResource(if (toFlip) R.string.to_flip_long else R.string.to_practice_long)
    QuietButton(
        stringResource(if (toFlip) R.string.to_flip else R.string.to_practice),
        onSwitch,
        // Gone after the answer, but its room stays: otherwise the bar would grow, and shrink again with the next question.
        Modifier
            .layout { button, constraints ->
                val placeable = button.measure(constraints)
                layout(placeable.width, placeable.height) { if (!question.isAnswered) placeable.place(0, 0) }
            }.then(if (question.isAnswered) Modifier.clearAndSetSemantics {} else Modifier.semantics { contentDescription = long }),
    )
}

/** Always there, so that TalkBack reads what it is changed to. */
@Composable
private fun Notice(question: SessionUi.Question) {
    val text = if (question.isAnswered) null else question.verdict?.note ?: question.notice?.let { stringResource(it) }
    Box(Modifier.padding(horizontal = 20.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        if (text != null) {
            Text(
                text,
                Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@Composable
private fun Middle(
    question: SessionUi.Question,
    isQuiet: Boolean,
    typed: TextFieldState,
    modifier: Modifier,
    onPick: (String) -> Unit,
    onEnter: () -> Unit,
    onFlip: () -> Unit,
    onRate: (Boolean) -> Unit,
    onListen: () -> Unit,
    onCantListen: () -> Unit,
    onRule: () -> Unit,
    below: @Composable () -> Unit,
) {
    val exercise = question.exercise
    val isHidden = question.saysFirst && !isQuiet && !question.isAnswered
    val title = title(question, isHidden)
    val picture = question.picture.takeIf { question.isAnswered }
    AbovePicture(
        picture,
        modifier
            .semantics { paneTitle = title }
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        // After the answer a picture needs the room more.
        if (picture == null) {
            Text(
                title,
                Modifier.semantics { heading() },
                color = MaterialTheme.colorScheme.onBackground,
                style = MaterialTheme.typography.headlineSmall,
            )
        }
        when (exercise) {
            is Exercise.Pick -> {
                if (isHidden) Listening(onListen, onCantListen) else Prompt(question, exercise.prompt, onListen)
            }

            is Exercise.Type -> {
                val gap = question.item.gap?.takeIf { question.isGap }
                if (gap == null) Prompt(question, exercise.prompt, onListen) else GapSentence(question, gap, typed, onEnter, onListen)
                if (gap == null && !question.isAnswered) {
                    AnswerField(typed, question.track.language, exercise.hint, wordFieldStyle(), onEnter, Modifier.fillMaxWidth())
                }
            }

            is Exercise.Flip -> {
                FlipCard(question, exercise, onFlip, onRate, onListen)
                Text(
                    stringResource(if (question.isFlipped) R.string.swipe_to_rate else R.string.tap_to_flip),
                    Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
        }
        if (question.item.note != null && !question.isAnswered) QuietButton(stringResource(R.string.show_rule), onRule)
        if (exercise is Exercise.Pick && !question.isAnswered) Options(question, exercise.options, onPick)
        below()
    }
}

/** What the user does. */
@Composable
private fun title(
    question: SessionUi.Question,
    isHidden: Boolean,
): String {
    val label = question.exercise.label
    val kind = question.track.track.kind
    return when (question.exercise) {
        is Exercise.Pick -> {
            when {
                isHidden -> stringResource(R.string.hear)
                label != null -> stringResource(R.string.pick_field, label)
                kind == TrackKind.RECALL -> stringResource(R.string.pick_word)
                else -> stringResource(R.string.pick_meaning)
            }
        }

        is Exercise.Type -> {
            when {
                label != null -> stringResource(R.string.type_field, label)
                kind == TrackKind.GAP -> stringResource(R.string.fill_gap)
                else -> stringResource(R.string.type_word)
            }
        }

        is Exercise.Flip -> {
            if (label != null) stringResource(R.string.know_field, label) else stringResource(R.string.know_it)
        }
    }
}

@Composable
private fun FlipButtons(
    question: SessionUi.Question,
    onRate: (Boolean) -> Unit,
    onKnow: () -> Unit,
    onWrong: () -> Unit,
) = Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    if (question.offersKnown) QuietButton(stringResource(R.string.i_know_this), onKnow)
    if (question.canBeWrong) QuietButton(stringResource(R.string.exercise_wrong), onWrong)
    Row(Modifier.bottom(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ClayButton(stringResource(R.string.forgot), { onRate(false) }, Modifier.weight(1f))
        ClayButton(stringResource(R.string.knew_it), { onRate(true) }, Modifier.weight(1f), primary = true)
    }
}

private val RISE: Dp = 40.dp

/** Slides in from below with what is right. */
@Composable
private fun VerdictPanel(
    question: SessionUi.Question,
    modifier: Modifier,
    onContinue: () -> Unit,
    onKnow: () -> Unit,
    onRule: () -> Unit,
    onWrong: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val answer = rightAnswer(question)
    val title = if (question.isRight) stringResource(R.string.right) else stringResource(R.string.wrong, answer)
    val rise = remember { Animatable(1f) }
    LaunchedEffect(Unit) { rise.animateTo(0f, tween(200)) }
    Column(
        modifier
            .graphicsLayer { translationY = rise.value * RISE.toPx() }
            .fillMaxWidth()
            .background(scheme.surface, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .semantics { paneTitle = title }
            .navigationBarsPadding()
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, color = if (question.isRight) AnkimTheme.colors.good else scheme.error, style = typography.titleLarge)
            val word = question.item.front.takeIf { question.item.kind == ItemKind.WORD && (question.isRight || it != answer) }
            val lines =
                listOfNotNull(
                    question.verdict?.note,
                    if (question.verdict?.rating == Rating.HARD) stringResource(R.string.spelling, answer) else word,
                    if (question.isRight || question.isRemoved) null else stringResource(R.string.again_soon),
                )
            for (line in lines) Text(line, color = scheme.onSurface, style = typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                if (question.offersKnown) QuietButton(stringResource(R.string.i_know_this), onKnow)
                if (question.item.note != null) QuietButton(stringResource(R.string.show_rule), onRule)
                if (question.canBeWrong && !question.isRemoved) QuietButton(stringResource(R.string.exercise_wrong), onWrong)
            }
            if (question.isRemoved) {
                Text(
                    stringResource(R.string.exercise_removed),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = scheme.onSurface,
                    style = typography.bodyLarge,
                )
            }
        }
        ClayButton(stringResource(R.string.continue_session), onContinue, Modifier.fillMaxWidth(), primary = true)
    }
}

private fun rightAnswer(question: SessionUi.Question) =
    when (val exercise = question.exercise) {
        is Exercise.Pick -> exercise.answer
        is Exercise.Type -> exercise.accepted.first()
        is Exercise.Flip -> exercise.back
    }

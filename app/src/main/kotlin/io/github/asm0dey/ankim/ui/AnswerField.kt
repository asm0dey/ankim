package io.github.asm0dey.ankim.ui

import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.dp
import io.github.asm0dey.ankim.R

/** Compose can only turn off corrections, but suggestions would answer for the user, too. */
@OptIn(ExperimentalComposeUiApi::class)
private val withoutSuggestions =
    PlatformTextInputInterceptor { request, next ->
        next.startInputMethod(
            object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo) =
                    request.createInputConnection(outAttributes).also {
                        outAttributes.inputType = outAttributes.inputType or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    }
            },
        )
    }

/** Where an answer is typed. Has the focus from the start. Shows the [hint] until something is typed. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun AnswerField(
    typed: TextFieldState,
    language: String?,
    hint: String?,
    style: TextStyle,
    onEnter: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    val label = if (hint == null) stringResource(R.string.your_answer) else stringResource(R.string.your_answer_from, hint)
    LaunchedEffect(Unit) { focus.requestFocus() }
    InterceptPlatformTextInput(withoutSuggestions) {
        BasicTextField(
            typed,
            modifier
                .focusRequester(focus)
                // Only while it is empty, because TalkBack would read it instead of what was typed.
                .semantics { if (typed.text.isEmpty()) contentDescription = label },
            textStyle = style.copy(color = scheme.onSurface),
            keyboardOptions =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Done,
                    hintLocales = language?.let(::LocaleList),
                ),
            onKeyboardAction = { onEnter() },
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(scheme.primary),
            decorator = { field ->
                Box(
                    Modifier
                        .border(3.dp, scheme.outline, RoundedCornerShape(16.dp))
                        .heightIn(min = 48.dp)
                        .padding(horizontal = GAP_PADDING, vertical = 4.dp),
                    contentAlignment = Alignment.CenterStart,
                    propagateMinConstraints = true,
                ) {
                    // As wide as the field, because a text can start on either side.
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (typed.text.isEmpty() && hint != null) {
                            Text(hint, Modifier.fillMaxWidth(), color = scheme.onSurfaceVariant, style = style, maxLines = 1)
                        }
                        Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) { field() }
                    }
                }
            },
        )
    }
}

/** On either side of the text in the field. */
internal val GAP_PADDING = 14.dp

package io.github.asm0dey.ankim.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.KurtToday
import io.github.asm0dey.ankim.kurt.Mood
import io.github.asm0dey.ankim.ui.theme.ClayButton
import java.time.LocalTime

private val MORNING = LocalTime.of(8, 0)
private val NOON = LocalTime.of(12, 30)
private val EVENING = LocalTime.of(19, 0)

/** The first steps with Kurt: when, whether he may remind the user, and what to study. */
@Composable
fun WelcomeScreen(
    /** Null when the user doesn't know. */
    onTime: (LocalTime?) -> Unit,
    onReminders: (Boolean) -> Unit,
    /** With whether to add a deck now. */
    onDone: (Boolean) -> Unit,
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    BackHandler(step > 0) { step-- }
    when (step) {
        0 -> {
            When {
                onTime(it)
                step = 1
            }
        }

        1 -> {
            Remind {
                onReminders(it)
                step = 2
            }
        }

        else -> {
            Page(
                stringResource(R.string.welcome_deck),
                buttons = {
                    ClayButton(stringResource(R.string.import_title), { onDone(true) }, Modifier.fillMaxWidth(), primary = true)
                    ClayButton(stringResource(R.string.welcome_later), { onDone(false) }, Modifier.fillMaxWidth())
                },
            ) {
                Body(stringResource(R.string.welcome_deck_why))
                NewKurt()
            }
        }
    }
}

@Composable
private fun NewKurt() = KurtScene(KurtToday(Kurt(), Mood.NEW, studiedToday = false))

@Composable
private fun When(onTime: (LocalTime?) -> Unit) {
    var asksOther by rememberSaveable { mutableStateOf(false) }
    // All answers are equal, so none is the main button.
    Page(stringResource(R.string.welcome_when), buttons = {}) {
        Body(stringResource(R.string.welcome_hello))
        NewKurt()
        for ((label, time) in listOf(
            R.string.welcome_morning to MORNING,
            R.string.welcome_noon to NOON,
            R.string.welcome_evening to EVENING,
        )) {
            ClayButton(stringResource(label, timeText(time)), { onTime(time) }, Modifier.fillMaxWidth())
        }
        ClayButton(stringResource(R.string.welcome_other_time), { asksOther = true }, Modifier.fillMaxWidth())
        ClayButton(stringResource(R.string.time_unknown), { onTime(null) }, Modifier.fillMaxWidth())
    }
    if (asksOther) TimeDialog(stringResource(R.string.welcome_when), MORNING, onTime, { asksOther = false })
}

@Composable
private fun Remind(onAnswer: (Boolean) -> Unit) {
    val context = LocalContext.current
    // Whatever Android says, the user's wish is saved. Settings show if something is in the way.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onAnswer(true) }
    Page(
        stringResource(R.string.welcome_remind),
        buttons = {
            ClayButton(
                stringResource(R.string.welcome_remind_yes),
                {
                    val needsPermission =
                        Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                            PackageManager.PERMISSION_GRANTED
                    if (needsPermission) permission.launch(Manifest.permission.POST_NOTIFICATIONS) else onAnswer(true)
                },
                Modifier.fillMaxWidth(),
                primary = true,
            )
            ClayButton(stringResource(R.string.welcome_remind_no), { onAnswer(false) }, Modifier.fillMaxWidth())
        },
    ) {
        Body(stringResource(R.string.welcome_remind_why))
        NewKurt()
    }
}

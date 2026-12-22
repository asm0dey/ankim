package io.github.asm0dey.ankim.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.kurt.Growth
import io.github.asm0dey.ankim.kurt.KurtToday
import io.github.asm0dey.ankim.kurt.Mood
import io.github.asm0dey.ankim.session.SessionEnd
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.github.asm0dey.ankim.ui.theme.ClayButton
import io.github.asm0dey.ankim.ui.theme.clay

@Composable
fun SessionEndScreen(
    end: SessionEnd,
    onDone: () -> Unit,
    onMore: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val growth = end.growth
    val title = stringResource(title(growth))
    Column(
        Modifier
            .fillMaxSize()
            .semantics { paneTitle = title }
            .safeDrawingPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                title,
                Modifier.semantics { heading() },
                color = scheme.onBackground,
                style = MaterialTheme.typography.headlineSmall,
            )
            KurtScene(KurtToday(growth.after, Mood.HAPPY, studiedToday = true), growth = growth)
            if (growth.cubeWon) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clay(scheme.surface, AnkimTheme.colors.edge)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IceCube(Modifier.size(40.dp))
                    Text(stringResource(R.string.end_cube), color = scheme.onSurface, style = MaterialTheme.typography.titleMedium)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.end_safe), color = scheme.onBackground, style = MaterialTheme.typography.titleLarge)
                if (end.answered > 0) {
                    Line(
                        if (end.missed == 0) {
                            stringResource(R.string.end_none_missed, end.answered)
                        } else {
                            stringResource(R.string.end_missed, end.answered, end.missed)
                        },
                    )
                }
                Line(
                    if (end.sessionsLeftInPlan == 0) {
                        stringResource(R.string.end_plan_done)
                    } else {
                        pluralStringResource(R.plurals.end_plan_left, end.sessionsLeftInPlan, end.sessionsLeftInPlan)
                    },
                )
            }
        }
        ClayButton(stringResource(R.string.end_done), onDone, Modifier.fillMaxWidth(), primary = true)
        ClayButton(stringResource(R.string.end_more), onMore, Modifier.fillMaxWidth())
    }
}

@Composable
private fun Line(text: String) = Text(text, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyLarge)

private fun title(growth: Growth) =
    when {
        !growth.grew -> R.string.end_bonus
        growth.thawed && growth.newStripe -> R.string.end_thawed_stripe
        growth.thawed -> R.string.end_thawed
        growth.newStripe -> R.string.end_grew_stripe
        else -> R.string.end_grew
    }

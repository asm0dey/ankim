package io.github.asm0dey.ankim.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.AnkimDao
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.NotSaved
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.data.saving
import io.github.asm0dey.ankim.importer.ImportState
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.KurtToday
import io.github.asm0dey.ankim.kurt.Mood
import io.github.asm0dey.ankim.kurt.seenOn
import io.github.asm0dey.ankim.kurt.studyDay
import io.github.asm0dey.ankim.session.SessionRunner
import io.github.asm0dey.ankim.session.Today
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.github.asm0dey.ankim.ui.theme.ClayButton
import io.github.asm0dey.ankim.ui.theme.clay
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.LocalDate

data class Home(
    val today: KurtToday,
    /** Kurt as he was after the last session. */
    val last: Kurt,
    val hasDeck: Boolean,
    /** Of a session that was left in the middle today. */
    val left: Mode?,
    /** Null until it is known. */
    val toStudy: Today?,
)

/** How long home waits to appear at once, with everything in its place. */
private const val PATIENCE_MS = 300L

class HomeViewModel(
    private val runner: SessionRunner,
    private val dao: AnkimDao,
    private val settings: Settings,
    private val clock: Clock,
) : ViewModel() {
    var home by mutableStateOf<Home?>(null)
        private set

    /** The day on which [home] was read. */
    private var day: LocalDate? = null

    /**
     * What there is to study can take a second to find out in a large deck. [isBack] when nothing but the time can have changed
     * since the last time.
     */
    suspend fun load(isBack: Boolean = false) =
        coroutineScope {
            val today = studyDay(clock.instant(), clock.zone)
            val toStudy = async { runner.today() }
            val kurt = dao.kurt()?.toKurt() ?: Kurt()
            val left = dao.lastSession()?.takeIf { it.finishedAt == null && it.day == today.toEpochDay() && dao.score(it.id).answered > 0 }
            val known = home?.toStudy.takeIf { isBack && day == today }
            val read = Home(kurt.seenOn(today), kurt, dao.hasDeck(), left?.mode, known)
            if (withTimeoutOrNull(PATIENCE_MS) { toStudy.join() } == null) home = read
            home = read.copy(toStudy = toStudy.await())
            day = today
        }

    /** Until the user has seen it. */
    var notSaved by mutableStateOf<NotSaved?>(null)

    /** What the user said on the welcome. */
    fun save(change: suspend Settings.() -> Unit) {
        viewModelScope.launch { saving({ notSaved = it }) { settings.change() } }
    }
}

@Composable
fun HomeScreen(
    home: Home,
    /** Of the import that goes on, or whose end the user hasn't seen. */
    adding: ImportState,
    onStudy: (Mode) -> Unit,
    onAddDeck: () -> Unit,
    onSettings: () -> Unit,
    onProgress: () -> Unit,
    hint: @Composable () -> Unit = {},
) {
    val kurt = home.today.kurt
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val add = addLabel(adding)
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                if (home.hasDeck || add != R.string.home_add_another) QuietButton(stringResource(add), onAddDeck)
                if (home.hasDeck) QuietButton(stringResource(R.string.home_progress), onProgress)
                QuietButton(stringResource(R.string.settings), onSettings)
            }
            Note(home)
            hint()
            KurtScene(home.today)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (kurt.streak > 0) Chip { ChipText(pluralStringResource(R.plurals.streak, kurt.streak, kurt.streak)) }
                if (kurt.bestStreak > 0) Chip { ChipText(stringResource(R.string.best_streak, kurt.bestStreak)) }
                if (home.hasDeck) {
                    Chip {
                        IceCube(Modifier.size(24.dp))
                        ChipText(pluralStringResource(R.plurals.cubes, kurt.cubes, kurt.cubes))
                    }
                }
            }
        }
        if (home.hasDeck) {
            // Until it is known, the buttons only keep their place.
            val isKnown = home.toStudy != null
            val hasExercises = !isKnown || home.toStudy == Today.EXERCISES
            val main = home.left?.takeIf { hasExercises } ?: Mode.PRACTICE
            val study = { mode: Mode -> if (isKnown) onStudy(mode) }
            Column(
                if (isKnown) Modifier else Modifier.alpha(0f).clearAndSetSemantics {},
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (hasExercises) {
                    ClayButton(stringResource(mainLabel(home.left)), { study(main) }, Modifier.fillMaxWidth(), primary = true)
                }
                if (main == Mode.PRACTICE) {
                    ClayButton(stringResource(R.string.home_flip), { study(Mode.FLIP) }, Modifier.fillMaxWidth())
                } else {
                    ClayButton(stringResource(R.string.home_practice_other), { study(Mode.PRACTICE) }, Modifier.fillMaxWidth())
                }
            }
        } else {
            ClayButton(stringResource(R.string.home_add_deck), onAddDeck, Modifier.fillMaxWidth(), primary = true)
        }
    }
}

private fun addLabel(adding: ImportState) =
    when (adding) {
        ImportState.Idle, ImportState.Cancelled -> R.string.home_add_another
        is ImportState.Running -> R.string.home_adding
        is ImportState.Done -> R.string.home_added
        is ImportState.Failed -> R.string.home_not_added
    }

private fun mainLabel(left: Mode?) =
    when (left) {
        null -> R.string.home_practice
        Mode.PRACTICE -> R.string.home_continue_practice
        Mode.FLIP -> R.string.home_continue_flip
    }

@Composable
private fun Note(home: Home) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clay(scheme.surface, AnkimTheme.colors.edge, depth = 4.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(stringResource(R.string.kurt), color = scheme.onSurface, style = MaterialTheme.typography.titleMedium)
        Text(says(home), color = scheme.onSurface, style = MaterialTheme.typography.bodyMedium)
        if (home.hasDeck) {
            val kurt = home.today.kurt
            val next = if (kurt.hasRoomForCube) R.plurals.next_stripe_and_cube else R.plurals.next_stripe
            Text(
                pluralStringResource(next, kurt.daysToStripe, kurt.daysToStripe),
                color = scheme.onSurface,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (home.hasDeck && home.toStudy == Today.NEW_TOMORROW) {
            Text(stringResource(R.string.new_tomorrow), color = scheme.onSurface, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** If Android is in the way of reminders. */
@Composable
internal fun BlockedHint(onClose: () -> Unit) {
    if (!isBlocked()) return
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .clay(scheme.surface, AnkimTheme.colors.edge, depth = 4.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(stringResource(R.string.home_blocked), color = scheme.onSurface, style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.settings_blocked), color = scheme.onSurface, style = MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            QuietButton(stringResource(R.string.settings_allow), { openNotificationSettings(context) })
            QuietButton(stringResource(R.string.home_blocked_close), onClose)
        }
    }
}

@Composable
private fun says(home: Home): String {
    val kurt = home.today.kurt
    val length = pluralStringResource(R.plurals.kurt_days_long, kurt.length, kurt.length)
    return when {
        !home.hasDeck -> {
            stringResource(R.string.says_no_deck)
        }

        home.today.studiedToday -> {
            stringResource(R.string.says_studied, length)
        }

        home.toStudy == null -> {
            stringResource(R.string.says_looking)
        }

        // The others ask for a session.
        home.toStudy != Today.EXERCISES -> {
            stringResource(R.string.nothing_to_study)
        }

        else -> {
            when (home.today.mood) {
                Mood.NEW -> {
                    stringResource(R.string.says_new)
                }

                Mood.FROZEN -> {
                    val days = pluralStringResource(R.plurals.days, kurt.length, kurt.length)
                    pluralStringResource(R.plurals.says_frozen, home.last.cubes - kurt.cubes, days)
                }

                Mood.SAD -> {
                    stringResource(if (home.last.stripes > 0) R.string.says_lost_stripe else R.string.says_missed_you)
                }

                Mood.HAPPY -> {
                    val earnsStripe = kurt.copy(length = kurt.length + 1).stripes > kurt.stripes
                    stringResource(if (earnsStripe) R.string.says_stripe else R.string.says_grow, length)
                }
            }
        }
    }
}

@Composable
private fun Chip(content: @Composable RowScope.() -> Unit) =
    Row(
        Modifier
            .clay(MaterialTheme.colorScheme.surface, AnkimTheme.colors.edge, corner = 16.dp, depth = 4.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )

@Composable
private fun ChipText(text: String) = Text(text, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelMedium)

/** Only decoration: always beside its name. */
@Composable
internal fun IceCube(modifier: Modifier = Modifier) =
    Canvas(modifier) {
        scale(size.width / 48, Offset.Zero) {
            drawRoundRect(Color(0xFF7CC8F5), Offset(3f, 3f), Size(42f, 42f), CornerRadius(9f))
            drawRoundRect(Color(0xFF2F86BF), Offset(3f, 3f), Size(42f, 42f), CornerRadius(9f), Stroke(2.5f))
            drawLine(Color.White, Offset(9f, 14f), Offset(15f, 9f), 3f, StrokeCap.Round)
            drawFlake(Offset(24f, 25f), 1.1f, Color.White)
        }
    }

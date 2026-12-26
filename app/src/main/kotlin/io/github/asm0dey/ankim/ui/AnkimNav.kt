package io.github.asm0dey.ankim.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.net.Uri
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.asm0dey.ankim.AppContainer
import io.github.asm0dey.ankim.Finished
import io.github.asm0dey.ankim.MainActivity
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.importer.ImportState
import io.github.asm0dey.ankim.importer.detectLanguage
import io.github.asm0dey.ankim.kurt.studyDay
import io.github.asm0dey.ankim.ui.theme.ClayButton
import kotlinx.coroutines.flow.first

private const val HOME = "home"
private const val SESSION = "session/{$MODE}"
private const val END = "end"
private const val IMPORT = "import"
private const val SETTINGS = "settings"
private const val NOTICES = "notices"
private const val PROGRESS = "progress"

private fun session(mode: Mode) = "session/$mode"

private const val FADE = 200

/**
 * All screens. Home is always at the bottom. A file that another app has [opened] goes to the import. A user who [isReminded]
 * goes to Practice, unless a session is running.
 */
@Composable
fun AnkimNav(
    app: AppContainer,
    opened: Uri? = null,
    onOpened: () -> Unit = {},
    isReminded: Boolean = false,
    onReminded: () -> Unit = {},
) {
    val nav = rememberNavController()
    // Whether the session was opened by a reminder, not by the user's own choice.
    var isFromReminder by rememberSaveable { mutableStateOf(false) }

    fun study(
        mode: Mode,
        fromReminder: Boolean = false,
    ) {
        isFromReminder = fromReminder
        nav.navigate(session(mode)) { popUpTo(HOME) }
    }

    fun home() {
        nav.popBackStack(HOME, inclusive = false)
    }

    NavHost(nav, HOME, enterTransition = { fadeIn(tween(FADE)) }, exitTransition = { fadeOut(tween(FADE)) }) {
        composable(HOME) { entry ->
            val model = viewModel { HomeViewModel(app.runner, app.db.dao(), app.settings, app.clock) }

            suspend fun load(isBack: Boolean = false) {
                try {
                    model.load(isBack)
                } catch (e: SQLiteDatabaseCorruptException) {
                    // The app starts again then.
                    if (!app.damaged.needsRestart.value) throw e
                }
            }
            // Each time that it is shown: a session, or the night, may have changed Kurt.
            LaunchedEffect(entry) {
                var isBack = false
                entry.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    load(isBack)
                    isBack = true
                }
            }
            val adding by app.importJob.state.collectAsStateWithLifecycle()
            LaunchedEffect(adding is ImportState.Done) { if (adding is ImportState.Done) load() }
            val welcomeSeen by app.settings.welcomeSeen.collectAsStateWithLifecycle(null)
            val remindersOn by app.settings.remindersOn.collectAsStateWithLifecycle(false)
            val hintClosed by app.settings.blockedHintClosed.collectAsStateWithLifecycle(true)
            model.notSaved?.let { NotSavedDialog(it) { model.notSaved = null } }
            val home = model.home ?: return@composable
            when {
                home.hasDeck || welcomeSeen == true -> {
                    HomeScreen(
                        home,
                        adding,
                        onStudy = { mode -> entry.ifInFront { study(mode) } },
                        onAddDeck = { entry.ifInFront { nav.navigate(IMPORT) } },
                        onSettings = { entry.ifInFront { nav.navigate(SETTINGS) } },
                        onProgress = { entry.ifInFront { nav.navigate(PROGRESS) } },
                        hint = { if (remindersOn && !hintClosed) BlockedHint(onClose = { model.save { setBlockedHintClosed() } }) },
                    )
                }

                welcomeSeen == false -> {
                    WelcomeScreen(
                        onTime = { time -> model.save { setUsualTime(time, app.clock.millis()) } },
                        onReminders = { on -> model.save { setRemindersOn(on) } },
                        onDone = { addsDeck ->
                            model.save { setWelcomeSeen() }
                            if (addsDeck) entry.ifInFront { nav.navigate(IMPORT) }
                        },
                    )
                }
            }
        }
        composable(SESSION) { entry ->
            val model = viewModel { SessionViewModel(app.runner, app.db.dao(), app.voice, app.mediaDir, createSavedStateHandle()) }
            if (isFromReminder && model.ui is SessionUi.NothingToStudy) {
                LaunchedEffect(Unit) { home() }
            } else {
                SessionScreen(
                    model,
                    onLeave = { entry.ifInFront(::home) },
                    onOver = { end ->
                        app.finished = Finished(end, model.mode)
                        nav.navigate(END) { popUpTo(HOME) }
                    },
                )
            }
        }
        composable(END) { entry ->
            // What it says is true only on the day of the session.
            LaunchedEffect(entry) {
                entry.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    val day =
                        app.finished
                            ?.end
                            ?.growth
                            ?.after
                            ?.lastDay
                    val isOld = day != null && day < studyDay(app.clock.instant(), app.clock.zone)
                    // A reminder may have opened Practice already.
                    if (isOld && nav.currentDestination?.route == END) home()
                }
            }
            val finished = app.finished
            if (finished == null) {
                // The app was killed since. What there was to see is on the home screen, too.
                LaunchedEffect(Unit) { home() }
            } else {
                SessionEndScreen(
                    finished.end,
                    onDone = { entry.ifInFront(::home) },
                    onMore = { entry.ifInFront { study(finished.mode) } },
                )
            }
        }
        composable(IMPORT) { entry ->
            val context = LocalContext.current.applicationContext
            val model = viewModel { ImportViewModel(app.db.dao(), app.deckFiles, app.importJob) { detectLanguage(context, it) } }
            LaunchedEffect(opened) {
                opened?.let(model::open)
                onOpened()
            }
            ImportScreen(model, onLeave = { entry.ifInFront(::home) })
        }
        composable(SETTINGS) { entry ->
            val context = LocalContext.current.applicationContext
            val model = viewModel { SettingsViewModel(app.db, app.settings, app.mediaDir, app.backup, context.contentResolver, app.clock) }
            SettingsScreen(
                model,
                onNotices = { entry.ifInFront { nav.navigate(NOTICES) } },
                onRestart = { restart(context) },
                onLeave = { entry.ifInFront(::home) },
            )
        }
        composable(PROGRESS) { entry ->
            ProgressScreen(
                viewModel {
                    ProgressViewModel(app.db.dao(), { Fsrs(app.settings.fsrsParameters.first()) }, app.clock)
                },
                onLeave = { entry.ifInFront(::home) },
            )
        }
        composable(NOTICES) { entry -> NoticesScreen(onLeave = { entry.ifInFront { nav.popBackStack() } }) }
    }
    val context = LocalContext.current.applicationContext
    val needsRestart by app.damaged.needsRestart.collectAsStateWithLifecycle()
    LaunchedEffect(needsRestart) { if (needsRestart) restart(context) }
    val isDamageNew by app.damaged.isNew.collectAsStateWithLifecycle()
    if (isDamageNew) {
        NewsDialog(stringResource(R.string.damaged), stringResource(R.string.damaged_detail), app.damaged::seen) {
            ClayButton(
                stringResource(R.string.backup_restore),
                {
                    app.damaged.seen()
                    nav.navigate(SETTINGS) { popUpTo(HOME) }
                },
                Modifier.fillMaxWidth(),
            )
        }
    }
    LaunchedEffect(opened) {
        if (opened != null && nav.currentDestination?.route != IMPORT) nav.navigate(IMPORT) { popUpTo(HOME) }
    }
    LaunchedEffect(isReminded) {
        if (isReminded) {
            if (nav.currentDestination?.route != SESSION) study(Mode.PRACTICE, fromReminder = true)
            onReminded()
        }
    }
}

/** Database, settings and voice are open in many places. Only a new process has none of the old data. */
private fun restart(context: Context) {
    context.startActivity(Intent.makeRestartActivityTask(ComponentName(context, MainActivity::class.java)))
    Runtime.getRuntime().exit(0)
}

/** Not while screens change places, when a second tap can land on the wrong one. */
private fun NavBackStackEntry.ifInFront(action: () -> Unit) {
    if (lifecycle.currentState == Lifecycle.State.RESUMED) action()
}

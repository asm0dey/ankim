package io.github.asm0dey.ankim.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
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
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.importer.ImportState
import io.github.asm0dey.ankim.importer.detectLanguage

private const val HOME = "home"
private const val SESSION = "session/{$MODE}"
private const val END = "end"
private const val IMPORT = "import"
private const val SETTINGS = "settings"
private const val NOTICES = "notices"

private fun session(mode: Mode) = "session/$mode"

private const val FADE = 200

/** All screens. Home is always at the bottom. A file that another app has [opened] goes to the import. */
@Composable
fun AnkimNav(
    app: AppContainer,
    opened: Uri? = null,
    onOpened: () -> Unit = {},
) {
    val nav = rememberNavController()

    fun study(mode: Mode) = nav.navigate(session(mode)) { popUpTo(HOME) }

    fun home() {
        nav.popBackStack(HOME, inclusive = false)
    }

    NavHost(nav, HOME, enterTransition = { fadeIn(tween(FADE)) }, exitTransition = { fadeOut(tween(FADE)) }) {
        composable(HOME) { entry ->
            val model = viewModel { HomeViewModel(app.db.dao(), app.settings, app.clock) }
            // Each time that it is shown: a session, or the night, may have changed Kurt.
            LaunchedEffect(entry) { entry.repeatOnLifecycle(Lifecycle.State.STARTED) { model.load() } }
            val adding by app.importJob.state.collectAsStateWithLifecycle()
            LaunchedEffect(adding is ImportState.Done) { if (adding is ImportState.Done) model.load() }
            val welcomeSeen by app.settings.welcomeSeen.collectAsStateWithLifecycle(null)
            val home = model.home ?: return@composable
            when {
                home.hasDeck || welcomeSeen == true -> {
                    HomeScreen(
                        home,
                        adding,
                        onStudy = { mode -> entry.ifInFront { study(mode) } },
                        onAddDeck = { entry.ifInFront { nav.navigate(IMPORT) } },
                        onSettings = { entry.ifInFront { nav.navigate(SETTINGS) } },
                    )
                }

                welcomeSeen == false -> {
                    WelcomeScreen(
                        onTime = { time -> model.save { setUsualTime(time) } },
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
            SessionScreen(
                model,
                onLeave = { entry.ifInFront(::home) },
                onOver = { end ->
                    app.finished = Finished(end, model.mode)
                    nav.navigate(END) { popUpTo(HOME) }
                },
            )
        }
        composable(END) { entry ->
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
            val model = viewModel { SettingsViewModel(app.db, app.settings, app.mediaDir, app.backup, context.contentResolver) }
            SettingsScreen(
                model,
                onNotices = { entry.ifInFront { nav.navigate(NOTICES) } },
                onRestart = { restart(context) },
                onLeave = { entry.ifInFront(::home) },
            )
        }
        composable(NOTICES) { entry -> NoticesScreen(onLeave = { entry.ifInFront { nav.popBackStack() } }) }
    }
    LaunchedEffect(opened) {
        if (opened != null && nav.currentDestination?.route != IMPORT) nav.navigate(IMPORT) { popUpTo(HOME) }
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

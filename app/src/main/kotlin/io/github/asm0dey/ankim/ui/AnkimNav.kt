package io.github.asm0dey.ankim.ui

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.asm0dey.ankim.AppContainer
import io.github.asm0dey.ankim.Finished
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.ui.theme.ClayButton

private const val HOME = "home"
private const val SESSION = "session/{$MODE}"
private const val END = "end"
private const val IMPORT = "import"

private fun session(mode: Mode) = "session/$mode"

private const val FADE = 200

/** All screens. Home is always at the bottom. */
@Composable
fun AnkimNav(app: AppContainer) {
    val nav = rememberNavController()

    fun study(mode: Mode) = nav.navigate(session(mode)) { popUpTo(HOME) }

    fun home() {
        nav.popBackStack(HOME, inclusive = false)
    }

    NavHost(nav, HOME, enterTransition = { fadeIn(tween(FADE)) }, exitTransition = { fadeOut(tween(FADE)) }) {
        composable(HOME) { entry ->
            val model = viewModel { HomeViewModel(app.db.dao(), app.clock) }
            // Each time that it is shown: a session, or the night, may have changed Kurt.
            LaunchedEffect(entry) { entry.repeatOnLifecycle(Lifecycle.State.STARTED) { model.load() } }
            model.home?.let { home ->
                HomeScreen(
                    home,
                    onStudy = { mode -> entry.ifInFront { study(mode) } },
                    onAddDeck = { entry.ifInFront { nav.navigate(IMPORT) } },
                )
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
        composable(IMPORT) { entry -> ImportPlaceholder { entry.ifInFront(::home) } }
    }
}

/** Not while screens change places, when a second tap can land on the wrong one. */
private fun NavBackStackEntry.ifInFront(action: () -> Unit) {
    if (lifecycle.currentState == Lifecycle.State.RESUMED) action()
}

@Composable
private fun ImportPlaceholder(onBack: () -> Unit) =
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically),
    ) {
        Text(
            stringResource(R.string.import_later),
            color = MaterialTheme.colorScheme.onBackground,
            style = MaterialTheme.typography.headlineSmall,
        )
        ClayButton(stringResource(R.string.back_home), onBack, Modifier.fillMaxWidth(), primary = true)
    }

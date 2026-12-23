package io.github.asm0dey.ankim.ui

import android.os.SystemClock
import android.view.ViewConfiguration
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.data.AnkimDao
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.StudyTrack
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.data.saving
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.session.Exercise
import io.github.asm0dey.ankim.session.SessionEnd
import io.github.asm0dey.ankim.session.SessionRunner
import io.github.asm0dey.ankim.session.SessionState
import io.github.asm0dey.ankim.session.Today
import io.github.asm0dey.ankim.session.Verdict
import io.github.asm0dey.ankim.session.Voice
import io.github.asm0dey.ankim.session.checkTyped
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** The argument of the route, and what is saved when the user changes to the other mode. */
const val MODE = "mode"

/** What the session screen shows. */
sealed interface SessionUi {
    data object Loading : SessionUi

    data class NothingToStudy(
        /** Whether it is only the limit for today that holds cards back. */
        val hasNewTomorrow: Boolean,
    ) : SessionUi

    data class Over(
        val end: SessionEnd,
    ) : SessionUi

    data class Question(
        val exercise: Exercise,
        val item: Item,
        val track: StudyTrack,
        val done: Int,
        val total: Int,
        val canKnow: Boolean,
        /** Whether there is a sound for it. It can give the answer away. */
        val canSay: Boolean,
        /** Only for after the answer, because it can give that away. */
        val picture: ImageBitmap?,
        /** Tells apart the questions of a session, also when the same one comes back. */
        val number: Int = 0,
        /** What just happened to the question before. */
        @param:StringRes val notice: Int? = null,
        /** With a rating it is answered. Without one the user tries again. */
        val verdict: Verdict? = null,
        val isFlipped: Boolean = false,
        val isRemoved: Boolean = false,
    ) : SessionUi {
        val isAnswered get() = verdict?.rating != null
        val isRight get() = isAnswered && verdict?.rating != Rating.AGAIN

        /** Only once the user has seen that they are right. */
        val offersKnown get() = canKnow && !isRemoved && (isRight || isFlipped)
        val isGap get() = track.track.kind == TrackKind.GAP

        /** The app made it from an example, and can have been mistaken. */
        val canBeWrong get() = isGap && item.kind == ItemKind.WORD

        val saysFirst get() = exercise is Exercise.Pick && exercise.sayFirst
    }

    /** The last step may be lost. */
    data class NotSaved(
        val isFull: Boolean,
    ) : SessionUi
}

/**
 * What the user can do in a session. Each action names the question that the user saw: if it isn't there any more, or only
 * just appeared, the tap was meant for something else and does nothing.
 */
class SessionViewModel(
    private val runner: SessionRunner,
    private val dao: AnkimDao,
    private val voice: Voice,
    private val mediaDir: File,
    private val saved: SavedStateHandle,
) : ViewModel() {
    var ui by mutableStateOf<SessionUi>(SessionUi.Loading)
        private set

    /** The user can't listen now, so nothing makes a sound by itself until the session is left. */
    var isQuiet by mutableStateOf(false)
        private set

    /** The last answer was given, and Kurt has grown already. */
    var isOver by mutableStateOf(false)
        private set

    val mode get() = Mode.valueOf(checkNotNull(saved[MODE]))

    /** What comes after the answered question. */
    private var next: Deferred<SessionUi>? = null
    private var isMoving = false
    private var questions = 0

    /** When what is on the screen appeared. */
    private var changedAt = 0L

    // How long the user has looked at the question.
    private var isInFront = true
    private var lookingSince = 0L
    private var lookedMs = 0L

    init {
        move { arrive(runner.startOrResume(mode)) }
    }

    fun pick(
        question: SessionUi.Question,
        option: String,
    ) = act(question) {
        val exercise = question.exercise
        if (exercise is Exercise.Pick && !question.isAnswered) {
            answer(question, Verdict(if (option == exercise.answer) Rating.GOOD else Rating.AGAIN))
        }
    }

    /** An empty text says that the user doesn't know. */
    fun type(
        question: SessionUi.Question,
        text: String,
    ) = act(question) {
        val exercise = question.exercise
        if (exercise is Exercise.Type && !question.isAnswered) answer(question, checkTyped(text, exercise))
    }

    fun flip(question: SessionUi.Question) =
        act(question) {
            change(question.copy(isFlipped = true))
            if (!isQuiet) say(question)
        }

    fun rate(
        question: SessionUi.Question,
        knewIt: Boolean,
    ) = act(question) {
        if (question.isFlipped) {
            val rating = if (knewIt) Rating.GOOD else Rating.AGAIN
            val duration = stopWatch()
            move { arrive(runner.answer(rating, duration)) }
        }
    }

    /** The user knew it before they ever saw it here. */
    fun know(question: SessionUi.Question) =
        act(question) {
            val then = next
            if (question.offersKnown) {
                move(R.string.known) {
                    if (then == null) return@move arrive(runner.know())
                    val planned = then.await()
                    if (planned is SessionUi.NotSaved) return@move planned
                    val state = runner.knowAnswered(question.exercise.trackId)
                    // Kurt has grown already, and that is still to be shown.
                    planned as? SessionUi.Over ?: arrive(state)
                }
            }
        }

    /** Takes the exercise out of study for good. */
    fun remove(question: SessionUi.Question) =
        act(question) {
            val track = question.exercise.trackId
            val then = next
            if (then != null && question.isAnswered) {
                change(question.copy(isRemoved = true))
                next =
                    prepare {
                        val planned = then.await()
                        if (planned is SessionUi.NotSaved) return@prepare planned
                        dao.removeTrack(track)
                        // Otherwise the removed exercise could be the next one.
                        planned as? SessionUi.Over ?: arrive(runner.startOrResume(mode))
                    }
            } else {
                move(R.string.exercise_removed) {
                    dao.removeTrack(track)
                    arrive(runner.startOrResume(mode))
                }
            }
        }

    fun goOn(question: SessionUi.Question) = act(question) { next?.let { move { it.await() } } }

    /** What was saved is in the database, so the session goes on where that ends. */
    fun tryAgain() {
        if (ui is SessionUi.NotSaved && !isMoving) {
            // It can be the next session that starts.
            isOver = false
            move { arrive(runner.startOrResume(mode)) }
        }
    }

    fun switchMode(question: SessionUi.Question) =
        act(question) {
            if (!question.isAnswered) {
                val other = if (mode == Mode.PRACTICE) Mode.FLIP else Mode.PRACTICE
                saved[MODE] = other.name
                move { arrive(runner.switchMode(other)) }
            }
        }

    fun cantListen(question: SessionUi.Question) =
        act(question) {
            isQuiet = true
            voice.stop()
            changedAt = SystemClock.elapsedRealtime()
        }

    fun say(question: SessionUi.Question) = voice.say(question.item, question.track.language, question.isGap)

    fun onShown() {
        if (!isInFront) lookingSince = SystemClock.elapsedRealtime()
        val isBack = !isInFront
        isInFront = true
        // Since then, another day can have begun, or cards were added.
        if (isBack && ui is SessionUi.NothingToStudy && !isMoving) move { arrive(runner.startOrResume(mode)) }
    }

    fun onHidden() {
        if (isInFront) lookedMs += SystemClock.elapsedRealtime() - lookingSince
        isInFront = false
        voice.stop()
    }

    override fun onCleared() = voice.stop()

    /** Whether the user meant it. */
    private fun act(
        question: SessionUi.Question,
        action: () -> Unit,
    ): Boolean {
        val isSeen = SystemClock.elapsedRealtime() - changedAt >= ViewConfiguration.getDoubleTapTimeout()
        val isMeant = question === ui && isSeen && !isMoving
        if (isMeant) action()
        return isMeant
    }

    private fun answer(
        question: SessionUi.Question,
        verdict: Verdict,
    ) {
        change(question.copy(verdict = verdict, notice = null))
        val rating = verdict.rating ?: return
        val duration = stopWatch()
        val then = prepare { arrive(runner.answer(rating, duration)) }
        next = then
        viewModelScope.launch { if (then.await() is SessionUi.Over) isOver = true }
        if (!isQuiet && !question.saysFirst) say(question)
    }

    private fun stopWatch(): Long = lookedMs + if (isInFront) SystemClock.elapsedRealtime() - lookingSince else 0

    /** Goes to the end also when the screen is left, so that no answer is lost. */
    private suspend fun finishing(step: suspend () -> SessionUi): SessionUi =
        withContext(NonCancellable + Dispatchers.Default) { saving({ SessionUi.NotSaved(it.isFull) }, step) }

    private fun prepare(step: suspend () -> SessionUi): Deferred<SessionUi> {
        val prepared = viewModelScope.async { finishing(step) }
        viewModelScope.launch {
            // At once: until then, the answer looks as if it was saved.
            if (prepared.await() is SessionUi.NotSaved && next === prepared && !isMoving) move { prepared.await() }
        }
        return prepared
    }

    /** Until the next question is there, the old one stays and takes no more taps. */
    private fun move(
        @StringRes notice: Int? = null,
        step: suspend () -> SessionUi,
    ) {
        isMoving = true
        viewModelScope.launch {
            val arrived = finishing(step)
            isMoving = false
            next = null
            voice.stop()
            change(if (arrived is SessionUi.Question) arrived.copy(number = ++questions, notice = notice) else arrived)
            lookedMs = 0
            lookingSince = changedAt
            if (arrived is SessionUi.Question && arrived.saysFirst && isInFront && !isQuiet) say(arrived)
        }
    }

    private fun change(to: SessionUi) {
        ui = to
        changedAt = SystemClock.elapsedRealtime()
    }

    private suspend fun arrive(state: SessionState): SessionUi {
        if (state.canFinish) return SessionUi.Over(runner.finish())
        val exercise = state.exercise ?: return SessionUi.NothingToStudy(runner.today() == Today.NEW_TOMORROW)
        val item = checkNotNull(state.item)
        val track = checkNotNull(state.track)
        val canSay = voice.canSay(item, track.language, isSentence = track.track.kind == TrackKind.GAP)
        val picture = item.image?.let { readPicture(mediaDir, it) }
        return SessionUi.Question(exercise, item, track, state.done, state.total, state.canKnow, canSay, picture)
    }
}

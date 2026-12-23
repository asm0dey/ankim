package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.KurtRow
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Review
import io.github.asm0dey.ankim.data.Session
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.data.Started
import io.github.asm0dey.ankim.data.StudyTrack
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.data.write
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.fsrs.Scheduled
import io.github.asm0dey.ankim.kurt.Growth
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.finishSession
import io.github.asm0dey.ankim.kurt.startsAt
import io.github.asm0dey.ankim.kurt.studyDay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlin.random.Random

private const val MILLIS_PER_DAY = 86_400_000.0

private const val FIRST_DAYS = 7
private const val AVERAGE_DAYS = 14
private const val PLANNED_DAYS = 14
private const val STARTED_DAYS = 7

/** What "I know this" gives, whatever the parameters are: an item that was never studied says nothing about the user's memory. */
private const val KNOWN_DAYS = 54.0

/** By how much the due dates of known items differ, either way: a hundred of them shouldn't come back on one day. */
private const val SPREAD = 0.2

/** Without an [exercise] the session is over, or there was nothing to study. [canFinish] tells which. */
data class SessionState(
    val exercise: Exercise?,
    val item: Item?,
    /** How many tracks were answered right in the end. */
    val done: Int,
    val total: Int,
    /**
     * Whether none of the item's tracks was ever answered. Then [SessionRunner.know] is possible, and after a right answer
     * [SessionRunner.knowAnswered].
     */
    val canKnow: Boolean,
    /** Whether the session is over and something was studied or known: it is time for [SessionRunner.finish]. */
    val canFinish: Boolean,
    /** What the [exercise] asks for, with the language of its deck. */
    val track: StudyTrack? = null,
)

/** What there is to study today. */
enum class Today {
    /** Practice has something in it. */
    EXERCISES,

    /** Only new cards are left, and the limit holds them back until tomorrow. */
    NEW_TOMORROW,
    NOTHING,
}

/** [answered] and [missed] count tracks. [missed] are those that were wrong at least once. */
data class SessionEnd(
    val growth: Growth,
    val answered: Int,
    val missed: Int,
    val sessionsLeftInPlan: Int,
)

/**
 * Runs one session at a time. All of its state is in the database, so that a session survives the app.
 *
 * [fsrs] is asked for each time, because tuning changes it. [canSay] tells whether a word can be played or read
 * aloud.
 */
class SessionRunner(
    private val db: AnkimDatabase,
    private val fsrs: suspend () -> Fsrs,
    private val settings: Settings,
    private val clock: Clock,
    private val canSay: (item: Item, language: String?) -> Boolean,
) {
    private val dao = db.dao()
    private val mutex = Mutex()

    /** The words of each deck, as they were when the session was started or resumed. */
    private val words = HashMap<Long, List<Item>>()

    /** What the user sees, and so what the next answer is for. */
    @Volatile
    private var shown: Question? = null

    /** A session that was left today goes on in [mode]. */
    suspend fun startOrResume(mode: Mode): SessionState =
        mutex.withLock {
            words.clear()
            val current =
                db.write {
                    val now = clock.instant()
                    val today = studyDay(now, clock.zone)
                    val last = leftOn(today)
                    val left = last?.let { load(it.copy(mode = mode)) }
                    if (left != null && left.plan.isBegun) {
                        save(left)
                    } else {
                        dao.queueUnlocked(now.toEpochMilli(), itemId = null)
                        val plan = Plan(plan(now, today, settings::setNewItemsPaused).map { it.id }, done = 0, answers = 0, known = 0)
                        val session = Session(last?.id ?: 0, today.toEpochDay(), now.toEpochMilli(), null, mode, plan.toJson())
                        if (last == null) load(session.copy(id = dao.insertSession(session))) else save(load(session))
                    }
                }
            show(current)
        }

    /**
     * For all who offer Practice, or say why there is none. Only reads, and without a transaction: that would wait for the
     * end of an import.
     */
    suspend fun today(): Today =
        withContext(Dispatchers.Default) {
            val now = clock.instant()
            val today = studyDay(now, clock.zone)
            val left = leftOn(today)?.let { load(it).plan }
            when {
                left?.isBegun == true || plan(now, today).isNotEmpty() -> Today.EXERCISES
                freshInTurns(today.plusDays(1)).isNotEmpty() -> Today.NEW_TOMORROW
                else -> Today.NOTHING
            }
        }

    suspend fun switchMode(mode: Mode): SessionState =
        mutex.withLock {
            show(db.write { save(load(openSession().copy(mode = mode))) })
        }

    suspend fun answer(
        rating: Rating,
        durationMs: Long,
    ): SessionState {
        require(rating != Rating.EASY) { "Known items go through know()" }
        return onShown { current, next ->
            val plan = current.plan
            record(next.track, rating, durationMs, current.session.id)
            val rest = plan.left.drop(1)
            val isRight = rating != Rating.AGAIN
            // At the end, so that it is only the next question when it is the last one.
            val left = if (isRight) rest else rest + next.track.id
            plan.copy(left = left, done = plan.done + if (isRight) 1 else 0, answers = plan.answers + 1)
        }
    }

    /**
     * The user knew this item before it was ever asked. It comes back in months, and another new item takes its place. Does
     * nothing without [SessionState.canKnow].
     */
    suspend fun know(): SessionState =
        onShown { current, next ->
            val plan = current.plan
            if (!current.canKnow) return@onShown plan
            recordKnown(current.tracks, clock.millis(), current.session.id, answered = null)
            val left = withAnother(plan.left.drop(1), next.deckId, current.session.id)
            plan.copy(left = left, answers = plan.answers + 1, known = plan.known + 1)
        }

    /**
     * Like [know], but after the first answer to the item, which was right and was given to [trackId]. That answer becomes the
     * one of a known item. Does nothing if it wasn't like that. A session that is finished stays as it is.
     */
    suspend fun knowAnswered(trackId: Long): SessionState =
        mutex.withLock {
            show(
                db.write {
                    val current = load(checkNotNull(dao.lastSession()) { "There is no session" })
                    val session = current.session
                    val track = dao.studyTracks(listOf(trackId)).singleOrNull() ?: return@write current
                    val tracks = dao.tracks(track.track.itemId)
                    val answer = dao.reviews(trackId).singleOrNull()
                    val isFirst = !track.track.imported && tracks.all { it.id == trackId || it.lastReviewAt == null }
                    val isRight = answer?.rating == Rating.GOOD || answer?.rating == Rating.HARD
                    if (answer == null || !isRight || !isFirst || answer.sessionId != session.id) return@write current
                    recordKnown(tracks, answer.at, session.id, answer)
                    if (session.finishedAt != null) return@write current
                    val plan = current.plan
                    val left = withAnother(plan.left, track.deckId, session.id)
                    save(load(session.copy(plan = plan.copy(left = left, done = plan.done - 1, known = plan.known + 1).toJson())))
                },
            )
        }

    /** Within a transaction, for all [tracks] of an item. One of them can have been [answered] already. */
    private suspend fun recordKnown(
        tracks: List<Track>,
        at: Long,
        sessionId: Long,
        answered: Review?,
    ) {
        val result = fsrs().next(null, 0f, Rating.EASY)
        val known = tracks.filter { !it.removed }.map { it.after(result, at, Rating.EASY).copy(startedAt = at) }
        val others = known.filter { it.id != answered?.trackId }
        dao.recordAnswers(others.map { Review(0, it.id, at, Rating.EASY, durationMs = 0, sessionId) }, known)
        if (answered != null) dao.markKnown(answered.id)
    }

    /** [left] after a new item that takes the place of a known one, if there is any. */
    private suspend fun withAnother(
        left: List<Long>,
        deckId: Long,
        sessionId: Long,
    ): List<Long> {
        val today = studyDay(clock.instant(), clock.zone)
        return listOfNotNull(dao.anotherNewTrack(today.startMs(), today.endMs(), deckId, sessionId, left)) + left
    }

    /**
     * Changes the plan by an answer to the question on the screen. Records nothing if that was answered already, or can't be
     * studied any more.
     */
    private suspend fun onShown(answer: suspend (Current, StudyTrack) -> Plan): SessionState {
        // Before waiting for the lock: a second tap is for the same question as the first.
        val question = checkNotNull(shown) { "No session was started" }
        return mutex.withLock {
            val next =
                db.write {
                    val current = load(checkNotNull(dao.session(question.sessionId)))
                    val track = current.track
                    if (track == null || current.session.finishedAt != null || current.question != question) {
                        save(current)
                    } else {
                        save(load(current.session.copy(plan = answer(current, track).toJson())))
                    }
                }
            show(next)
        }
    }

    /** Only with [SessionState.canFinish]. Finishing it again changes nothing. */
    suspend fun finish(): SessionEnd =
        mutex.withLock {
            db.write {
                val session = checkNotNull(dao.lastSession()) { "There is no session" }
                val plan = load(session).plan
                check(plan.isStudied) { "Nothing was studied" }
                val now = clock.instant()
                val today = studyDay(now, clock.zone)
                val kurt = dao.kurt()?.toKurt() ?: Kurt()
                val growth =
                    if (session.finishedAt != null) {
                        Growth(kurt, kurt, grew = false, newStripe = false, cubeWon = false)
                    } else {
                        check(plan.left.isEmpty()) { "The session isn't over" }
                        dao.updateSession(session.copy(finishedAt = now.toEpochMilli(), plan = plan.toJson()))
                        kurt.finishSession(today).also { dao.saveKurt(KurtRow(it.after)) }
                    }
                val score = dao.score(session.id)
                val planned = (settings.dailyMinutes.first() * 60f / SESSION_SECONDS).roundToInt()
                val finished = dao.sessionsFinishedBetween(today.startMs(), today.endMs())
                SessionEnd(growth, score.answered, score.missed, (planned - finished).coerceAtLeast(0))
            }
        }

    private suspend fun leftOn(today: LocalDate) = dao.lastSession()?.takeIf { it.finishedAt == null && it.day == today.toEpochDay() }

    private suspend fun openSession() = checkNotNull(dao.lastSession()?.takeIf { it.finishedAt == null }) { "No session is open" }

    private fun LocalDate.startMs() = startsAt(clock.zone).toEpochMilli()

    /** Not 24 hours after the start, because of daylight saving. */
    private fun LocalDate.endMs() = plusDays(1).startMs()

    private suspend fun plan(
        now: Instant,
        today: LocalDate,
        savePaused: suspend (Boolean) -> Unit = {},
    ): List<Track> {
        val nowMs = now.toEpochMilli()
        val dayStart = today.startMs()
        val target = settings.dailyMinutes.first()
        val fsrs = fsrs()

        fun List<StudyTrack>.withRecall() =
            filter { it.hasQuestion }.mapNotNull {
                val memory = it.track.memory ?: return@mapNotNull null
                DueTrack(it.track, it.front, fsrs.recallProbability(memory, it.track.elapsedDays(nowMs)))
            }

        val due = dao.dueTracks(nowMs).withRecall()
        val started = dao.startedBetween(dayStart, today.endMs())
        val minutesPerDay = minutesPerDay(today)
        val load =
            Load(
                secondsPerAnswer = secondsPerAnswer(dao.lastDurations(TIMED_ANSWERS)),
                minutesPerDay = minutesPerDay?.coerceAtMost(target.toFloat()) ?: target.toFloat(),
                dueCount = due.size,
                newToday = started.newItems + started.followUps,
                plannedPerDay =
                    dao.plannedReviews(nowMs + PLANNED_DAYS * MILLIS_PER_DAY.toLong(), PLANNED_DAYS) / PLANNED_DAYS * dao.answersPerVisit(),
                startedPerDay = if (minutesPerDay == null) 0f else dao.startedPerDay(today.toEpochDay(), STARTED_DAYS),
                rightShare = dao.rightShare(),
            )
        val wasPaused = settings.newItemsPaused.first()
        val isPaused = pauseNewItems(wasPaused, load)
        if (isPaused != wasPaused) savePaused(isPaused)
        val limit = if (isPaused) 0 else newItemLimit(load)

        // Whoever goes on after a session wants more than that.
        val sessionsToday = dao.sessionsFinishedBetween(dayStart, today.endMs())
        val size = sessionSize(load)
        val score = dao.scoreBetween(dayStart, today.endMs())
        val extra = if (sessionsToday > 0 && !isPaused) extraStarts(load, score.answered, score.missed) else 0

        val fresh = if (extra > 0 || limit > load.newToday) freshInTurns(today) else emptyList()
        // Without the starts of today, or else it would change from session to session.
        val perNewItem = followUpsPerNewItem(fresh.count { it.isFollowUp }, limit)
        val before = startedBefore(dao.lastWereFollowUps(dayStart), perNewItem)

        fun pick(early: List<DueTrack>) =
            pickTracks(
                due,
                fresh,
                early,
                size,
                limit - load.newToday,
                Started(before.newItems + started.newItems, before.followUps + started.followUps),
                perNewItem,
                extra,
            )
        // There can be thousands of early ones, so they are only read when there is room.
        val picked = pick(emptyList()).takeIf { it.size == size } ?: pick(dao.earlyTracks(nowMs, dayStart).withRecall())
        // Cards that were learned together are due together, and nobody should know them by their order.
        // By id first, or else the order would change with the time of the day.
        return picked.sortedBy { it.id }.shuffled(Random(dayStart + sessionsToday))
    }

    private suspend fun freshInTurns(today: LocalDate): List<FreshTrack> {
        val fresh = dao.freshTracks(today.startMs(), today.endMs()).filter { it.hasQuestion }
        return inTurns(fresh.map { FreshTrack(it.track, it.deckId, it.front, it.isFollowUp) }, dao.lastStarts(before = today.endMs()))
    }

    /** The average of the last days before [today], as far back as there was something to study. Null in the first days. */
    private suspend fun minutesPerDay(today: LocalDate): Float? {
        val first = dao.firstReviewAt() ?: return null
        val days = ChronoUnit.DAYS.between(studyDay(Instant.ofEpochMilli(first), clock.zone), today)
        if (days < FIRST_DAYS) return null
        val counted = days.coerceAtMost(AVERAGE_DAYS.toLong())
        return dao.studiedMs(today.minusDays(counted).startMs(), today.startMs(), MAX_ANSWER_MS) / 60_000f / counted
    }

    /** Within a transaction. [track] must have been read in it. */
    private suspend fun record(
        track: Track,
        rating: Rating,
        durationMs: Long,
        sessionId: Long,
    ) {
        val now = clock.millis()
        val answered =
            track.after(fsrs().next(track.memory, track.elapsedDays(now), rating), now, rating).copy(
                startedAt =
                    track.startedAt ?: now,
            )
        dao.recordAnswer(Review(0, track.id, now, rating, durationMs.coerceAtLeast(0), sessionId), answered)
        if (track.kind == TrackKind.UNDERSTAND) dao.queueUnlocked(now, track.itemId)
    }

    /** The session without the tracks that can't be studied any more. */
    private suspend fun load(session: Session): Current {
        val saved = planFrom(session.plan)
        val tracks = dao.studyTracks(saved.left).filter { it.hasQuestion }.associateBy { it.track.id }
        val plan = saved.copy(left = saved.left.filter(tracks::containsKey))
        val track = plan.left.firstOrNull()?.let(tracks::getValue)
        val itemId = track?.track?.itemId ?: return Current(session, plan, null, null, emptyList())
        return Current(session, plan, track, dao.item(itemId), dao.tracks(itemId))
    }

    private suspend fun save(current: Current): Current {
        dao.updateSession(current.session.copy(plan = current.plan.toJson()))
        return current
    }

    private suspend fun show(current: Current): SessionState {
        val (session, plan, next, item) = current
        val exercise =
            if (next == null || item == null) {
                null
            } else {
                val track = next.track
                val needsWords = session.mode == Mode.PRACTICE && track.kind != TrackKind.GAP && track.kind != TrackKind.PLAIN
                val pool = if (needsWords) words.getOrPut(item.deckId) { dao.words(item.deckId) } else emptyList()
                withContext(Dispatchers.Default) {
                    // The same after a restart, and another one when the question comes back.
                    val random = Random(session.id shl 32 or plan.answers.toLong())
                    exerciseFor(track, item, pool, session.mode, canSay(item, next.language), random)
                }
            }
        shown = current.question
        val canFinish = plan.left.isEmpty() && plan.isStudied
        return SessionState(exercise, item, plan.done, plan.total, current.canKnow, canFinish, next)
    }
}

/** [answers] tells apart the times when the same track is asked. */
private data class Question(
    val sessionId: Long,
    val answers: Int,
    val trackId: Long?,
)

private data class Current(
    val session: Session,
    val plan: Plan,
    /** What is asked next. */
    val track: StudyTrack?,
    val item: Item?,
    /** All of the [item]. */
    val tracks: List<Track>,
) {
    val canKnow get() = item != null && tracks.all { it.lastReviewAt == null }
    val question get() = Question(session.id, plan.answers, track?.track?.id)
}

/** What [Session.plan] holds. */
internal data class Plan(
    /** Ids of tracks in the order in which they are asked. */
    val left: List<Long>,
    val done: Int,
    val answers: Int,
    /** Items that were marked as known, and so left the session. */
    val known: Int,
) {
    val total get() = done + left.size
    val isStudied get() = done + known > 0

    /**
     * Whether it goes on, also when it only has to be finished. Without an answer it is planned anew: the user may have
     * changed the decks.
     */
    val isBegun get() = isStudied || (answers > 0 && left.isNotEmpty())

    fun toJson() =
        JSONObject()
            .put("left", JSONArray(left))
            .put("done", done)
            .put("answers", answers)
            .put("known", known)
            .toString()
}

internal fun planFrom(json: String): Plan =
    JSONObject(json).run {
        val left = getJSONArray("left")
        Plan(List(left.length(), left::getLong), getInt("done"), getInt("answers"), getInt("known"))
    }

/** Never negative, whatever happened to the clock. */
fun daysBetween(
    from: Long,
    to: Long,
): Float = ((to - from) / MILLIS_PER_DAY).toFloat().coerceAtLeast(0f)

private fun Track.elapsedDays(now: Long) = lastReviewAt?.let { daysBetween(it, now) } ?: 0f

/**
 * The track after a review at [at] with this [rating] and result. [Rating.EASY] is "I know this" here, never an answer from
 * Anki. [wasKnown] when it isn't the first one of the track.
 */
fun Track.after(
    result: Scheduled,
    at: Long,
    rating: Rating,
    wasKnown: Boolean = false,
): Track {
    val days =
        if (rating == Rating.EASY) {
            val again = if (wasKnown) result.intervalDays.toDouble() else 0.0
            maxOf(KNOWN_DAYS, again) * (1 - SPREAD + 2 * SPREAD * Random(id).nextDouble())
        } else {
            result.intervalDays.toDouble()
        }
    return copy(
        memory = result.memory,
        s90 = result.s90,
        lastReviewAt = at,
        dueAt = at + (days * MILLIS_PER_DAY).toLong(),
    )
}

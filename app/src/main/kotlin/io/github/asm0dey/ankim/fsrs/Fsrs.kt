package io.github.asm0dey.ankim.fsrs

/** Compare cards by [Scheduled.s90], not by the raw [stability]: in FSRS-7 stability alone isn't a number of days. */
data class Memory(
    val stability: Float,
    val difficulty: Float,
    val stabilityFast: Float,
)

enum class Rating(
    val value: Int,
) {
    AGAIN(1),
    HARD(2),
    GOOD(3),

    /** Only for an item that the user knew before studying it here. */
    EASY(4),
}

/** [s90] is the number of days until recall drops to 90%. */
data class Scheduled(
    val memory: Memory,
    val intervalDays: Float,
    val s90: Float,
)

/** [rating] is 1 to 4, as in Anki. [daysSincePrevious] is 0 for a card's first review. */
data class PastReview(
    val rating: Int,
    val daysSincePrevious: Float,
)

/** A review for [Fsrs.tune]. [at] is in epoch milliseconds; [rating] is 1 to 4, as in Anki. */
data class DatedReview(
    val at: Long,
    val rating: Int,
)

/** The FSRS-7 scheduler. Empty [parameters] mean the library defaults. Bad input throws a [RuntimeException]. */
class Fsrs(
    private val parameters: FloatArray = floatArrayOf(),
) {
    /** [memory] is null for a new card. */
    fun next(
        memory: Memory?,
        elapsedDays: Float,
        rating: Rating,
    ): Scheduled {
        val state = memory?.run { floatArrayOf(stability, difficulty, stabilityFast) } ?: floatArrayOf()
        return scheduled(FsrsNative.next(parameters, state, elapsedDays, rating.value))
    }

    fun replay(history: List<PastReview>): Scheduled = scheduled(FsrsNative.replay(parameters, history.ratings(), history.days()))

    fun recallProbability(
        memory: Memory,
        elapsedDays: Float,
    ): Float = FsrsNative.recall(parameters, memory.stability, memory.difficulty, memory.stabilityFast, elapsedDays)

    companion object {
        /**
         * Parameters fitted to these review histories, one list per card. Slow: keep it off the main thread.
         *
         * Recent reviews count far more than old ones. That goes by [DatedReview.at]: neither the order of the
         * cards nor the order of a card's reviews matters.
         */
        fun tune(cards: List<List<DatedReview>>): FloatArray {
            val reviews = cards.flatten()
            return FsrsNative.tune(
                LongArray(reviews.size) { reviews[it].at },
                IntArray(reviews.size) { reviews[it].rating },
                IntArray(cards.size) { cards[it].size },
            )
        }
    }
}

private fun List<PastReview>.ratings() = IntArray(size) { this[it].rating }

private fun List<PastReview>.days() = FloatArray(size) { this[it].daysSincePrevious }

private fun scheduled(values: FloatArray) = Scheduled(Memory(values[0], values[1], values[2]), values[3], values[4])

/** Implemented in `rust/ankim-fsrs`. */
private object FsrsNative {
    init {
        System.loadLibrary("ankim_fsrs")
    }

    external fun next(
        parameters: FloatArray,
        memory: FloatArray,
        elapsedDays: Float,
        rating: Int,
    ): FloatArray

    external fun replay(
        parameters: FloatArray,
        ratings: IntArray,
        days: FloatArray,
    ): FloatArray

    external fun recall(
        parameters: FloatArray,
        stability: Float,
        difficulty: Float,
        stabilityFast: Float,
        elapsedDays: Float,
    ): Float

    external fun tune(
        at: LongArray,
        ratings: IntArray,
        lengths: IntArray,
    ): FloatArray
}

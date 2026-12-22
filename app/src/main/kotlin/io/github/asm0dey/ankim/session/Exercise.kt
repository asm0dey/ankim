package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.importer.GAP
import io.github.asm0dey.ankim.importer.beforeWord
import kotlin.math.abs
import kotlin.random.Random

/** One question. Everything else to show with it is in the [Item]. */
sealed interface Exercise {
    val trackId: Long
    val itemId: Long

    /** What is asked about the word: the name of the deck's field. Null when it is the word or its meaning. */
    val label: String?

    data class Pick(
        override val trackId: Long,
        override val itemId: Long,
        val prompt: String,
        val options: List<String>,
        /** One of [options]. */
        val answer: String,
        /** Whether [prompt] is read aloud before it is shown. */
        val sayFirst: Boolean,
        override val label: String? = null,
    ) : Exercise

    /** To be checked with [checkTyped]. */
    data class Type(
        override val trackId: Long,
        override val itemId: Long,
        /** Has [GAP] where the answer belongs if it is a sentence with a gap. */
        val prompt: String,
        val hint: String?,
        val accepted: List<String>,
        val allowTypo: Boolean,
        override val label: String? = null,
    ) : Exercise

    data class Flip(
        override val trackId: Long,
        override val itemId: Long,
        val front: String,
        val back: String,
        override val label: String? = null,
    ) : Exercise
}

private const val LEARNING_DAYS = 3f
private const val STRONG_DAYS = 21f

private const val OPTIONS = 4

/** Nobody reads longer options. */
private const val MAX_OPTION = 300

/** The best options come from this many random ones, so that they aren't the same every time. */
private const val SAMPLE = 50

/** How many are looked at before giving up. */
private const val MAX_SAMPLED = 300

private const val MAX_TYPED_WORDS = 3
private const val MAX_TYPED_LENGTH = 20

private val whitespace = Regex("""\s+""")
private val punctuation = Regex("""[\p{P}\p{S}]+""")

/** Wrong options come from [pool], items of the same deck. [canSpeak] tells whether the word can be played or read aloud. */
fun exerciseFor(
    track: Track,
    item: Item,
    pool: List<Item>,
    mode: Mode,
    canSpeak: Boolean,
    random: Random,
): Exercise {
    val s90 = if (track.memory == null) 0f else track.s90
    val isNew = s90 < LEARNING_DAYS

    fun flip(
        front: String,
        back: String,
        label: String? = null,
    ) = Exercise.Flip(track.id, item.id, front, back, label)

    return when (track.kind) {
        TrackKind.UNDERSTAND -> {
            val options = if (mode == Mode.FLIP || s90 >= STRONG_DAYS) null else options(item.back, item, pool, random) { it.back }
            options?.let { Exercise.Pick(track.id, item.id, item.front, it, item.back, sayFirst = canSpeak && !isNew) }
                ?: flip(item.front, item.back)
        }

        TrackKind.RECALL -> {
            val hasValue = item.valueBefore() != null
            when {
                mode == Mode.FLIP -> {
                    null
                }

                isNew -> {
                    options(item.front, item, pool, random) { other -> other.front.takeIf { (other.valueBefore() != null) == hasValue } }
                        ?.let { Exercise.Pick(track.id, item.id, item.back, it, item.front, sayFirst = false) }
                }

                isTypable(item.front) -> {
                    val accepted = acceptedWords(item)
                    Exercise.Type(track.id, item.id, item.back, null, accepted, allowTypo = !isOtherValueATypo(item, accepted))
                }

                else -> {
                    null
                }
            } ?: flip(item.back, item.front)
        }

        TrackKind.FIELD -> {
            // The word may have changed since the track was made.
            val extra = item.extras.find { it.name == track.field } ?: return flip(item.front, item.back)
            val prompt = if (beforeWord(item.front, listOf(extra)) != null) item.front.withoutStart(extra.value) else item.front
            when {
                mode == Mode.FLIP -> {
                    null
                }

                extra.options.isNotEmpty() -> {
                    extra.options
                        .filter { it == extra.value || checkTyped(it, listOf(extra.value), allowTypo = false).rating == Rating.AGAIN }
                        .distinct()
                        .takeIf { it.size > 1 && extra.value in it && extra.value.isNotBlank() }
                }

                isNew -> {
                    options(extra.value, item, pool, random) { other -> other.extras.find { it.name == extra.name }?.value }
                }

                isTypable(extra.value) -> {
                    return Exercise.Type(track.id, item.id, prompt, null, listOf(extra.value), allowTypo = false, label = extra.name)
                }

                else -> {
                    null
                }
            }?.let { Exercise.Pick(track.id, item.id, prompt, it, extra.value, sayFirst = false, label = extra.name) }
                ?: flip(prompt, extra.value, extra.name)
        }

        TrackKind.GAP -> {
            val gap = item.gap ?: return flip(item.front, item.back)
            if (mode == Mode.FLIP || !isTypable(gap.answer)) {
                flip(gap.sentence, gap.sentence.replace(GAP, gap.answer))
            } else {
                Exercise.Type(track.id, item.id, gap.sentence, gap.hint, listOf(gap.answer), allowTypo = false)
            }
        }

        TrackKind.PLAIN -> {
            flip(item.front, item.back)
        }
    }
}

private fun Item.valueBefore() = beforeWord(front, extras)

private fun String.withoutStart(value: String) = drop(value.length).trim()

/** With and without the value before it. */
private fun acceptedWords(item: Item): List<String> {
    val value = item.valueBefore()?.value ?: return listOf(item.front)
    val word = item.front.withoutStart(value)
    // A value such as "el/la" isn't two answers.
    return listOf("${value.replace(punctuation, " ").trim()} $word", word)
}

private fun isOtherValueATypo(
    item: Item,
    accepted: List<String>,
): Boolean {
    val extra = item.valueBefore() ?: return false
    val word = item.front.withoutStart(extra.value)
    return (extra.options - extra.value).any { checkTyped("$it $word", accepted, allowTypo = true).rating == Rating.HARD }
}

private fun isTypable(answer: String): Boolean {
    val words = withoutOptional(normalized(answer)).split(whitespace).filter(::hasText)
    return answer.isNotBlank() && words.size <= MAX_TYPED_WORDS && words.all { it.codePointCount(0, it.length) <= MAX_TYPED_LENGTH }
}

/** [answer] and the [text]s of other items that can't be right, too. Null when there aren't enough. */
private fun options(
    answer: String,
    item: Item,
    pool: List<Item>,
    random: Random,
    text: (Item) -> String?,
): List<String>? {
    if (listOf(answer, item.front, item.back).any { it.isBlank() || it.length > MAX_OPTION }) return null
    val names = item.extras.map { it.name }
    val fronts = answerKeys(item.word())
    val meanings = answerKeys(item.back)
    val options = mutableListOf(answer)
    val taken = answerKeys(answer).toMutableSet()
    pool
        .filter { it.kind == item.kind && it.front.length <= MAX_OPTION && it.back.length <= MAX_OPTION }
        .mapNotNull { other -> text(other)?.takeIf { it.isNotBlank() && it.length <= MAX_OPTION }?.let { other to it } }
        .shuffled(random)
        .distinctBy { (_, option) -> option }
        .sortedBy { (other) -> other.extras.map { it.name } != names }
        .take(MAX_SAMPLED)
        .chunked(SAMPLE)
        .asSequence()
        .flatMap { sample ->
            sample.sortedWith(
                compareBy({ (other) -> other.extras.map { it.name } != names }, { (_, option) ->
                    abs(option.length - answer.length)
                }),
            )
        }.forEach { (other, option) ->
            if (options.size == OPTIONS) return@forEach
            val keys = answerKeys(option)
            if (keys.any(taken::contains) || answerKeys(other.word()).any(fronts::contains) ||
                answerKeys(other.back).any(meanings::contains)
            ) {
                return@forEach
            }
            options += option
            taken += keys
        }
    return options.takeIf { it.size == OPTIONS }?.shuffled(random)
}

/** Without the value before it, because the same word with another value looks the same. */
private fun Item.word() = valueBefore()?.let { front.withoutStart(it.value) } ?: front

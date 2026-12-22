package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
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
        /** The last one is without a value before the word. */
        val accepted: List<String>,
        val allowTypo: Boolean,
        /** Other words of the deck with the same meaning, as the deck writes them. */
        val alsoFits: List<String> = emptyList(),
        /** Forms and words that are one letter away from the answer, and never a typo. */
        val notTypos: List<String> = emptyList(),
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

/** Wrong values are chosen from this many made-up ones. */
private const val MADE_UP = 5

/** The most frequent changes that are tried on a word. */
private const val MAX_CHANGES = 30

/** A shorter beginning or end can be the same by chance. */
private const val MIN_SAME = 3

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
    val neighbours by lazy { Neighbours(item, pool) }

    fun flip(
        front: String,
        back: String,
        label: String? = null,
    ) = Exercise.Flip(track.id, item.id, front, back, label)

    return when (track.kind) {
        TrackKind.UNDERSTAND -> {
            val isFlip = mode == Mode.FLIP || s90 >= STRONG_DAYS
            val options = if (isFlip) null else neighbours.options(item.back, random) { it.back }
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
                    neighbours
                        .options(item.front, random) { other -> other.front.takeIf { (other.valueBefore() != null) == hasValue } }
                        ?.let { Exercise.Pick(track.id, item.id, item.back, it, item.front, sayFirst = false) }
                }

                isTypable(item.front) -> {
                    val accepted = acceptedWords(item)
                    Exercise.Type(
                        track.id,
                        item.id,
                        item.back,
                        null,
                        accepted,
                        allowTypo = true,
                        neighbours.alsoFits(accepted),
                        neighbours.notTypos(accepted),
                    )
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
                        .filter { it == extra.value || !isRight(it, extra.value) }
                        .distinctBy(::answerKeys)
                        .takeIf { it.size > 1 && extra.value in it && extra.value.isNotBlank() }
                }

                isNew -> {
                    neighbours.values(extra, random)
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

private fun isTypable(answer: String): Boolean {
    val words = withoutOptional(normalized(answer)).split(whitespace).filter(::hasText)
    return answer.isNotBlank() && words.size <= MAX_TYPED_WORDS && words.all { it.codePointCount(0, it.length) <= MAX_TYPED_LENGTH }
}

/** Without the value before it, because the same word with another value looks the same. */
private fun Item.word() = valueBefore()?.let { front.withoutStart(it.value) } ?: front

private class Note(
    val item: Item,
) {
    val word = item.word()
}

/** What the deck says about [item] and the words around it. */
private class Neighbours(
    private val item: Item,
    pool: List<Item>,
) {
    private val word = item.word()

    /** Always in the same order, so that chance alone decides. */
    private val notes =
        pool
            .filter { it.kind == item.kind && it.front.length <= MAX_OPTION && it.back.length <= MAX_OPTION }
            .sortedBy { it.id }
            .map(::Note)

    private val sameWord = AnswerSet(listOf(word)).let { words -> notes.filter { words.shares(it.word) } }
    private val sameMeaning by lazy { AnswerSet(listOf(item.back)).let { meanings -> notes.filter { meanings.shares(it.item.back) } } }

    fun alsoFits(accepted: List<String>): List<String> {
        val right = AnswerSet(accepted).keys
        return sameMeaning.flatMap { acceptedWords(it.item) }.distinct().filterNot { right.containsAll(answerKeys(it)) }
    }

    /** Other values before the word, its forms, and other words, if they are close to an answer. */
    fun notTypos(accepted: List<String>): List<String> {
        val right = AnswerSet(accepted)
        val before = item.valueBefore()
        val withOtherValues = before?.run { options - value }.orEmpty().map { "$it $word" }
        val forms = item.extras.filter { it.options.isEmpty() }.map { it.value }
        val words = (notes.map { it.word } + forms).filter(right::isClose)
        val withValue = if (before == null) emptyList() else words.map { "${before.value} $it" }
        return (withOtherValues.filter(right::isClose) + words + withValue).distinct()
    }

    /** [answer] and the [text]s of other items that can't be right, too. Null when there aren't enough. */
    fun options(
        answer: String,
        random: Random,
        text: (Item) -> String?,
    ): List<String>? = options(answer, emptyList(), answerKeys(answer), random, text)

    /** The value of [extra] and wrong ones: made up, or else those of other words. */
    fun values(
        extra: Extra,
        random: Random,
    ): List<String>? {
        // Another note can have another right value for the same word.
        val values = (sameWord.map { it.item } + item).flatMap { it.extras }.map { it.value }
        val taken = values.filter { it.length <= MAX_OPTION }.flatMapTo(HashSet(), ::answerKeys)
        return options(extra.value, madeUp(extra.name), taken, random) { other -> other.extras.find { it.name == extra.name }?.value }
    }

    private fun options(
        answer: String,
        preferred: List<String>,
        excluded: Set<String>,
        random: Random,
        text: (Item) -> String?,
    ): List<String>? {
        if (listOf(answer, item.front, item.back).any { it.isBlank() || it.length > MAX_OPTION }) return null
        val taken = excluded.toMutableSet()

        fun isNew(option: String): Boolean {
            val keys = answerKeys(option)
            return keys.none(taken::contains).also { if (it) taken += keys }
        }

        val made =
            preferred
                .asSequence()
                .filter { it.length <= MAX_OPTION && isNew(it) }
                .take(MADE_UP)
                .toList()
                .shuffled(random)
        val wrong = (made.asSequence() + others(answer, random, text).filter(::isNew)).take(OPTIONS - 1).toList()
        return (wrong + answer).takeIf { it.size == OPTIONS }?.shuffled(random)
    }

    /** The [text]s of notes with another word and another meaning, those like [answer] first. */
    private fun others(
        answer: String,
        random: Random,
        text: (Item) -> String?,
    ): Sequence<String> {
        // What the word means in any of its notes, and every word for the asked meaning.
        val meanings = AnswerSet(sameWord.map { it.item.back } + item.back)
        val words = AnswerSet(sameMeaning.map { it.word } + word)
        val names = item.extras.map { it.name }
        return notes
            .filter { !words.shares(it.word) && !meanings.shares(it.item.back) }
            .mapNotNull { note -> text(note.item)?.takeIf { it.isNotBlank() && it.length <= MAX_OPTION }?.let { note.item to it } }
            .shuffled(random)
            .distinctBy { (_, option) -> option }
            .sortedBy { (other) -> other.extras.map { it.name } != names }
            .take(MAX_SAMPLED)
            .chunked(SAMPLE)
            .asSequence()
            .flatMap { sample ->
                sample
                    .sortedWith(
                        compareBy({ (other) -> other.extras.map { it.name } != names }, { (_, option) ->
                            abs(option.length - answer.length)
                        }),
                    ).map { it.second }
            }
    }

    /** What the word's value would be if it changed like other words of the deck, the likeliest first. */
    private fun madeUp(field: String): List<String> {
        if (word.length > MAX_OPTION) return emptyList()
        val word = stem(word)
        val last = word.lastOrNull() ?: return emptyList()
        // How often each change happens after the same last letter, and at all.
        val counts = HashMap<Change, IntArray>()
        val values = ArrayList<String>()
        for (note in notes) {
            val value =
                note.item.extras
                    .find { it.name == field }
                    ?.value
                    ?.takeIf { it.length <= MAX_OPTION } ?: continue
            val other = stem(note.word)
            values += value
            val count = counts.getOrPut(changeOf(other, value) ?: continue) { IntArray(2) }
            if (other.last() == last) count[0]++
            count[1]++
        }
        return counts.entries
            .filter { (change) -> word.length > change.removed.length && word.endsWith(change.removed) }
            // One that happens once is an exception.
            .sortedWith(
                compareBy({ (_, count) -> count[1] == 1 }, { (_, count) -> -count[0] }, { (_, count) -> -count[1] }, { "${it.key}" }),
            ).take(MAX_CHANGES)
            .map { (change, count) ->
                val value = change.before + word.dropLast(change.removed.length) + change.added
                val ending = value.takeLast(maxOf(change.added.length + 1, MIN_SAME))
                Triple(value, count[1] == 1, values.none { it.endsWith(ending) })
            }
            // Those that end like a real value come first.
            .sortedWith(compareBy({ it.second }, { it.third }))
            .map { it.first }
    }
}

/** How a word becomes its value: [removed] goes from its end. */
private data class Change(
    val before: String,
    val removed: String,
    val added: String,
)

/** Null when the two have nothing in common, or the value has more than words in it. */
private fun changeOf(
    word: String,
    value: String,
): Change? {
    if (word.isEmpty() || value.isEmpty() || !hasText(value.takeLast(1))) return null
    val start = word.commonPrefixWith(value)
    if (start.length < MIN_SAME) {
        fun sameFrom(at: Int) =
            (0 until minOf(word.length, value.length - at)).firstOrNull { word[it] != value[at + it] }
                ?: minOf(word.length, value.length - at)
        val at = (1..value.lastIndex).maxByOrNull(::sameFrom) ?: 0
        val length = sameFrom(at)
        if (at > 0 && length >= MIN_SAME) return Change(value.take(at), word.drop(length), value.drop(at + length))
    }
    return if (start.isEmpty()) null else Change("", word.drop(start.length), value.drop(start.length))
}

/** Without what isn't a part of the word itself. */
private fun stem(word: String) = if (word.none { it in "|+([{" }) word else withoutOptional(normalized(word)).replace("|", "")

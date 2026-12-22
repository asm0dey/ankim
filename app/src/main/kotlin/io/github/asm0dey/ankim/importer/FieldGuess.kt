package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.ExtraField
import io.github.asm0dey.ankim.data.NoteMapping
import java.text.Normalizer
import kotlin.math.abs

/** What a person can be asked to pick or type. Longer values are none. */
internal const val MAX_ASKED = 100

private const val MAX_OPTIONS = 12
private const val MAX_EXTRA_WORDS = 3
private const val MIN_CHOICE_NOTES = 20

/** A value on this many notes says something about a group of words, not about one. */
private const val REPEATED = 5
private const val MAX_EXTRAS = 20
private const val MAX_IGNORED = 200

/** An explanation has more. */
private const val MAX_TEXT_WORDS = 12

/** A longer text can be a sentence, whose translation is about as long, or a question, whose answer isn't. */
private const val MAX_WORDS = 4

private const val MAX_SAMPLE = 500
private const val MAX_SAMPLE_VALUE = 300
private const val MAX_SAMPLE_NOTE = 20_000

/** For the values of all fields together, in bytes as a rough guess. */
private const val VALUE_BUDGET = 32_000_000
private const val VALUE_OVERHEAD = 120

private val whitespace = Regex("""\s+""")

/** Holds the number of a field. The character is no text in any language. */
private val mark = Regex("\uFFFE(\\d+)\uFFFE")

/** Readings, as in Anki's `食[た]べる`. */
private val bracketed = Regex("""\[[^\[\]]*\]""")

/**
 * Guesses what the fields of [type] hold from its templates and from all of its [notes], never from the names of the
 * fields. Notes of other types are passed over. Memory doesn't grow with the size of the deck.
 */
fun guessMapping(
    type: AnkiNoteType,
    notes: Sequence<AnkiNote>,
): NoteMapping {
    val contents = Contents(type.fields.size)
    for (note in notes) if (note.noteTypeId == type.id) contents.add(note)
    return FieldGuess(type, contents).mapping()
}

/** What one field holds in all notes. */
private class FieldStats {
    /** How many notes have a text here, and how many of these are of each kind. */
    var texts = 0
    var lettered = 0
    var long = 0
    var words = 0L

    var sounds = 0
    var pictures = 0

    /** Values short enough to ask for, with the number of notes. */
    val values = LinkedHashMap<String, Int>()

    /** Hashes of the longer ones. */
    val longValues = HashSet<Long>()

    /** Notes whose value there was no more room for. */
    var untracked = 0

    val distinct get() = values.size + longValues.size + untracked
    val isMedia get() = sounds + pictures > 0 && texts * 2 <= maxOf(sounds, pictures)
    val isSound get() = isMedia && sounds > 0
    val isPicture get() = isMedia && pictures > 0
    val isLettered get() = lettered * 2 > texts && !isMedia

    val isChoice
        get() =
            texts >= MIN_CHOICE_NOTES && distinct in 2..MAX_OPTIONS && texts >= distinct * REPEATED && longValues.isEmpty() &&
                values.keys.all { wordCount(it) <= MAX_EXTRA_WORDS }

    /** Whether it could be a typed field, going by nothing but its own values. */
    fun isTyped(notes: Int): Boolean {
        // Values that repeat are never asked, so a filler such as "-" on most notes doesn't count against the others.
        val rare = values.filterValues { it < REPEATED }
        val rareTexts = rare.values.sum() + untracked
        val tooLong = longValues.size + rare.entries.sumOf { (value, count) -> if (wordCount(value) > MAX_EXTRA_WORDS) count else 0 }
        return !isMedia && !isChoice && rareTexts * 5 >= notes && (rare.size + untracked) * 2 > rareTexts &&
            tooLong * 10 <= rareTexts + longValues.size && rare.keys.mostly(::hasLetter)
    }

    val repeats get() = distinct * 2 <= texts

    fun isExplanation(notes: Int) = isLettered && !isChoice && !isTyped(notes) && (repeats || long * 2 > texts)
}

private class Contents(
    fieldCount: Int,
) {
    var notes = 0
    val fields = List(fieldCount) { FieldStats() }

    /** Up to [MAX_SAMPLE] notes, evenly spread, for what only shows when fields are compared. */
    val sample = mutableListOf<List<String>>()
    private var sampleEvery = 1
    private var budget = VALUE_BUDGET

    fun add(note: AnkiNote) {
        val texts =
            fields.mapIndexed { at, stats ->
                val content = cleanField(note.fields.getOrElse(at) { "" })
                if (content.audio != null) stats.sounds++
                if (content.image != null) stats.pictures++
                if (content.text.isNotEmpty()) stats.add(content.text)
                content.text
            }
        if (notes++ % sampleEvery != 0) return
        val length = minOf(MAX_SAMPLE_VALUE, MAX_SAMPLE_NOTE / texts.size.coerceAtLeast(1))
        sample += texts.map { it.take(length) }
        if (sample.size == MAX_SAMPLE) {
            val kept = sample.filterIndexed { at, _ -> at % 2 == 0 }
            sample.clear()
            sample += kept
            sampleEvery *= 2
        }
    }

    private fun FieldStats.add(text: String) {
        texts++
        if (hasLetter(text)) lettered++
        val count = wordCount(text)
        words += count
        if (count > MAX_TEXT_WORDS) long++
        if (text.length <= MAX_ASKED) {
            val known = values[text]
            if (known != null || hasRoom(2 * text.length)) values[text] = (known ?: 0) + 1 else untracked++
        } else {
            val hash = (text.hashCode().toLong() shl 32) or text.length.toLong()
            if (hash in longValues || hasRoom(0)) longValues += hash else untracked++
        }
    }

    private fun hasRoom(bytes: Int): Boolean {
        if (budget <= 0) return false
        budget -= VALUE_OVERHEAD + bytes
        return true
    }
}

/** Fields are numbers here, by their place in the note type. */
private class FieldGuess(
    private val type: AnkiNoteType,
    private val contents: Contents,
) {
    private val stats = contents.fields
    private val notes = contents.notes

    private val marks = type.fields.withIndex().associate { (at, name) -> name to "\uFFFE$at\uFFFE" }

    /** A template can have a section for a field that nobody fills in. */
    private val visible =
        type.fields.filterIndexedTo(HashSet()) { at, _ -> notes == 0 || stats[at].run { texts + sounds + pictures } > 0 }

    /** Of each card, what its question shows, and what only its answer adds. */
    private val cards: List<Pair<List<Int>, List<Int>>> =
        type.templates.map { template ->
            val question = shown(questionText(template))
            question to shown(cleanField(render(template.answer, visible) { _, name -> marks[name] }).text) - question.toSet()
        }
    private val question = cards.firstOrNull()?.first.orEmpty()
    private val answer = cards.firstOrNull()?.second.orEmpty()

    /** All fields as they appear on the cards. Those on no card come last. */
    private val order = (cards.flatMap { (question, answer) -> question + answer } + stats.indices).distinct()

    private fun questionText(template: AnkiTemplate) =
        cleanField(render(template.question, visible) { filters, name -> if ("type" in filters) null else marks[name] }).text

    private fun shown(text: String): List<Int> =
        mark
            .findAll(text)
            .map { it.groupValues[1].toInt() }
            .distinct()
            .toList()

    fun mapping(): NoteMapping {
        val word = if (type.isCloze) clozeField() else word()
        val example = if (type.isCloze || word == null) null else order.find { it != word && isExample(it, word) }
        val others = order.filter { it != word && it != example && !stats[it].isMedia }
        val onlyOther =
            others
                .filter { stats[it].texts > 0 }
                .ifEmpty { others }
                .singleOrNull()
                .takeIf { type.isCloze }
        val meaning = if (word == null || onlyOther != null) null else meaning(word, others)
        val rest = others.filter { it != meaning }
        val note =
            onlyOther
                ?: rest.filter { stats[it].isExplanation(notes) }.maxByOrNull { stats[it].run { words.toDouble() / texts } }
                // Nothing else in a gap card shows it, and it must not get lost.
                ?: rest.firstOrNull { stats[it].isLettered }.takeIf { type.isCloze }
        val sounds = order.filter { stats[it].isSound }
        return NoteMapping(
            noteTypeKey = type.id.toString(),
            isWords = !type.isCloze && word != null && meaning != null && contents.sample.mostly { isPair(it[word], it[meaning]) },
            wordField = word?.let(type.fields::get).orEmpty(),
            meaningField = meaning?.let(type.fields::get),
            extraFields = if (type.isCloze || word == null) emptyList() else extras(word, rest - setOfNotNull(note)),
            exampleField = example?.let(type.fields::get),
            noteField = note?.let(type.fields::get),
            audioField = sounds.minByOrNull { abs(order.indexOf(it) - order.indexOf(word)) }?.let(type.fields::get),
            imageField = order.find { stats[it].isPicture }?.let(type.fields::get),
        )
    }

    private fun clozeField(): Int? {
        var name: String? = null
        type.templates.firstOrNull()?.let { template ->
            render(template.question, visible) { filters, field -> null.also { if ("cloze" in filters && name == null) name = field } }
        }
        return type.fields.indexOf(name).takeIf { it >= 0 } ?: question.firstOrNull() ?: order.firstOrNull()
    }

    private fun isText(field: Int) =
        stats[field].run { isLettered && !isChoice && !isExplanation(this@FieldGuess.notes) && texts * 2 > this@FieldGuess.notes }

    private fun word(): Int? {
        val asked = question.firstOrNull(::isText)
        val isListening = question.isNotEmpty() && question.all { stats[it].isSound }
        val sound = answer.indexOfFirst { stats[it].isSound }
        val spoken =
            when {
                isListening -> {
                    answer.firstOrNull(::isText)
                }

                sound >= 0 && question.none { stats[it].isSound } -> {
                    // The recording can also be that of an example.
                    answer.take(sound).lastOrNull(::isText).takeUnless { it != null && asked != null && isExample(it, asked) }
                }

                else -> {
                    null
                }
            }
        return spoken ?: asked ?: order.firstOrNull(::isText) ?: question.firstOrNull() ?: order.firstOrNull()
    }

    private fun meaning(
        word: Int,
        others: List<Int>,
    ): Int? {
        // `order` starts with the first card's question and goes on with what its answer adds.
        val candidates = others.filter { isText(it) && stats[it].texts * 10 >= notes * 9 }
        // The same first letter can also come from a related language, if there is no other field.
        return candidates.find { !isForm(it, word) } ?: candidates.firstOrNull()
    }

    private fun extras(
        word: Int,
        fields: List<Int>,
    ): List<ExtraField> {
        val asked =
            type.templates
                .firstOrNull()
                ?.let(::questionText)
                .orEmpty()
        return fields
            .mapNotNull { field ->
                val values = stats[field].values
                val name = type.fields[field]
                when {
                    stats[field].isChoice -> {
                        val isBefore = Regex("\uFFFE$field\uFFFE\\s*\uFFFE$word\uFFFE").containsMatchIn(asked)
                        ExtraField(name, values.entries.sortedByDescending { it.value }.map { it.key }, isBefore, emptyList())
                    }

                    stats[field].isTyped(notes) && !isRespelled(field, word) -> {
                        val repeated = values.entries.filter { it.value >= REPEATED }.sortedByDescending { it.value }
                        ExtraField(name, emptyList(), false, repeated.take(MAX_IGNORED).map { it.key })
                    }

                    else -> {
                        null
                    }
                }
            }.take(MAX_EXTRAS)
    }

    /** Whether [test] is true of most notes that have both fields, given [field] first. */
    private fun mostly(
        field: Int,
        word: Int,
        test: (String, String) -> Boolean,
    ) = contents.sample.filter { it[field].isNotEmpty() && it[word].isNotEmpty() }.mostly { test(it[field], it[word]) }

    private fun isForm(
        field: Int,
        word: Int,
    ) = mostly(field, word) { value, text -> letters(value).run { isNotEmpty() && first() == letters(text).firstOrNull() } }

    private fun isRespelled(
        field: Int,
        word: Int,
    ) = mostly(field, word) { value, text -> letters(value) == letters(text) }

    private fun isExample(
        field: Int,
        word: Int,
    ) = stats[field].isLettered && !stats[field].repeats &&
        mostly(field, word) { value, text ->
            val sentence = letters(value)
            val stem = letters(text.split(whitespace).maxBy(String::length)).let { it.take((it.length * 3 + 4) / 5) }
            stem.isNotEmpty() && sentence.length > letters(text).length * 3 / 2 + 3 && stem in sentence
        }

    private fun isPair(
        word: String,
        meaning: String,
    ): Boolean {
        val length = wordCount(word)
        return hasLetter(word) && hasLetter(meaning) && blank !in word &&
            (length <= MAX_WORDS || wordCount(meaning) in (length + 1) / 2..length * 2)
    }
}

/** For comparing spellings: only letters, without case, accents and stress marks. */
private fun letters(text: String): String {
    val decomposed = Normalizer.normalize(text.replace(bracketed, ""), Normalizer.Form.NFD).lowercase()
    return buildString {
        decomposed.codePoints().forEach { char ->
            // Vowel signs of Indian scripts are marks too, but they belong to one script and make another word.
            val isMark = Character.getType(char).toByte() in listOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK)
            if (Character.isLetter(char) || (isMark && Character.UnicodeScript.of(char) != Character.UnicodeScript.INHERITED)) {
                appendCodePoint(char)
            }
        }
    }
}

private fun hasLetter(text: String) = text.any(Char::isLetter)

private fun wordCount(text: String) = text.split(whitespace).size

private fun <T> Collection<T>.mostly(test: (T) -> Boolean) = count(test) * 2 > size

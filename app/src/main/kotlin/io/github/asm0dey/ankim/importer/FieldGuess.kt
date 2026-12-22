package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.ExtraField
import io.github.asm0dey.ankim.data.NoteMapping
import java.text.Normalizer
import kotlin.math.abs

private const val MAX_EXTRAS = 20
private const val MAX_IGNORED = 200

/** A longer text can be a sentence, whose translation is about as long, or a question, whose answer isn't. */
private const val MAX_WORDS = 4

private val whitespace = Regex("""\s+""")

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
    val contents = DeckContents(type.fields.size)
    for (note in notes) if (note.noteTypeId == type.id) contents.add(note)
    return FieldGuess(type, contents).mapping()
}

/** Fields are numbers here, by their place in the note type. */
private class FieldGuess(
    private val type: AnkiNoteType,
    private val contents: DeckContents,
) {
    private val stats = contents.fields
    private val notes = contents.notes

    private val marks = fieldMarks(type.fields)

    /** A template can have a section for a field that nobody fills in. */
    private val visible =
        type.fields.filterIndexedTo(HashSet()) { at, _ -> notes == 0 || !stats[at].isEmpty }

    /** Of each card, what its question shows, and what only its answer adds. */
    private val cards: List<Pair<List<Int>, List<Int>>> =
        type.templates.map { template ->
            val question = markedFields(questionText(template))
            question to markedFields(cleanField(render(template.answer, visible) { _, name -> marks[name] }).text) - question.toSet()
        }
    private val question = cards.firstOrNull()?.first.orEmpty()
    private val answer = cards.firstOrNull()?.second.orEmpty()

    /** All fields as they appear on the cards. Those on no card come last. */
    private val order = (cards.flatMap { (question, answer) -> question + answer } + stats.indices).distinct()

    private fun questionText(template: AnkiTemplate) =
        cleanField(render(template.question, visible) { filters, name -> if ("type" in filters) null else marks[name] }).text

    /** The fields with gaps, on any side of any card. */
    private val clozes: List<Int> =
        buildSet {
            for (template in type.templates) {
                for (side in listOf(template.question, template.answer)) {
                    render(side, visible) { filters, name -> null.also { if ("cloze" in filters) add(type.fields.indexOf(name)) } }
                }
            }
        }.filter { it >= 0 }

    /** For comparing fields. Gaps are filled in. */
    private val sample =
        contents.sample.map { texts -> texts.mapIndexed { at, text -> if (at in clozes) cloze(text, null).html else text } }

    fun mapping(): NoteMapping {
        val word = if (type.isCloze) clozes.firstOrNull() ?: question.firstOrNull() ?: order.firstOrNull() else word()
        val example = if (type.isCloze || word == null) null else order.find { it != word && isExample(it, word) }
        val others = order.filter { it != word && it != example && it !in clozes && !stats[it].isMedia }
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
                ?: rest.filter { stats[it].isExplanation(notes) }.maxByOrNull { stats[it].averageWords }
                // The note of a gap card also has whatever else its answer shows.
                ?: rest.firstOrNull { stats[it].isLettered }.takeIf { type.isCloze }
        val sounds = order.filter { stats[it].isSound }
        return NoteMapping(
            noteTypeKey = type.id.toString(),
            isWords = !type.isCloze && word != null && meaning != null && sample.mostly { isPair(it, word, meaning) },
            wordField = word?.let(type.fields::get).orEmpty(),
            meaningField = meaning?.let(type.fields::get),
            extraFields = if (type.isCloze || word == null) emptyList() else extras(word, rest - setOfNotNull(note)),
            exampleField = example?.let(type.fields::get),
            noteField = note?.let(type.fields::get),
            audioField = sounds.minByOrNull { abs(order.indexOf(it) - order.indexOf(word)) }?.let(type.fields::get),
            imageField = order.find { stats[it].isPicture }?.let(type.fields::get),
        )
    }

    private fun isText(field: Int) =
        stats[field].run { isLettered && !isChoice && !isExplanation(this@FieldGuess.notes) && texts * 2 > this@FieldGuess.notes }

    private fun word(): Int? {
        val asked = question.firstOrNull(::isText)
        val isListening = question.isNotEmpty() && question.all { stats[it].isSound }
        val sound = answer.indexOfFirst { stats[it].isSound }
        val spoken =
            when {
                isListening -> answer.firstOrNull(::isText)
                sound >= 0 && question.none { stats[it].isSound } -> spokenAnswer(asked)?.takeIf { it in answer.take(sound) }
                else -> null
            }
        return spoken ?: asked ?: order.firstOrNull(::isText) ?: question.firstOrNull() ?: order.firstOrNull()
    }

    /** The answer's text, if the recording there can only belong to it and not to the question's text [asked]. */
    private fun spokenAnswer(asked: Int?): Int? {
        // An example or a form of the question's text shows that this is the word.
        if (asked != null && answer.any { stats[it].isLettered && !stats[it].isChoice && (isExample(it, asked) || isLike(it, asked)) }) {
            return null
        }
        val texts = answer.filter(::isText)
        return texts.filter { text -> texts.none { it != text && isExample(text, it) } }.singleOrNull()
    }

    private fun meaning(
        word: Int,
        others: List<Int>,
    ): Int? {
        // `order` starts with the first card's question and goes on with what its answer adds.
        val candidates = others.filter { isText(it) && stats[it].texts * 10 >= notes * 9 }
        // The same first letter can also come from a related language, if there is no other field.
        return candidates.find { !isForm(it, word) } ?: candidates.find { !isRespelled(it, word) }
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
                val name = type.fields[field]
                when {
                    stats[field].isChoice -> {
                        val isBefore = Regex("\uFFFE$field\uFFFE\\s*\uFFFE$word\uFFFE").containsMatchIn(asked)
                        ExtraField(name, stats[field].options, isBefore, emptyList())
                    }

                    stats[field].isTyped(notes) && !isRespelled(field, word) && isShort(field, word) -> {
                        ExtraField(name, emptyList(), false, stats[field].shared(sample.map { it[field] }).take(MAX_IGNORED))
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
    ) = sample.filter { hasLetter(it[field]) && it[word].isNotEmpty() }.mostly { test(it[field], it[word]) }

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
            letters(value).length > letters(text).length * 3 / 2 + 3 && hasStem(value, text)
        }

    /** Whether it mostly holds forms of the word. Stricter than [isForm], which translations can pass by chance. */
    private fun isLike(
        field: Int,
        word: Int,
    ) = mostly(field, word, ::hasStem)

    private fun hasStem(
        value: String,
        word: String,
    ): Boolean {
        val stem = letters(word.split(whitespace).maxBy(String::length)).let { it.take((it.length * 3 + 4) / 5) }
        return stem.isNotEmpty() && stem in letters(value)
    }

    /** Whether it is about as long as the word: a sentence can be short, too, where there are no spaces to count. */
    private fun isShort(
        field: Int,
        word: Int,
    ) = mostly(field, word) { value, text -> letters(value).length <= letters(text).length * 3 + 3 }

    private fun isPair(
        texts: List<String>,
        word: Int,
        meaning: Int,
    ): Boolean {
        val length = stats[word].words(texts[word])
        return hasLetter(texts[word]) && hasLetter(texts[meaning]) && blank !in texts[word] &&
            (length <= MAX_WORDS || stats[meaning].words(texts[meaning]) in (length + 1) / 2..length * 2)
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

private fun hasLetter(text: String) = text.codePoints().anyMatch(Character::isLetter)

private fun <T> Collection<T>.mostly(test: (T) -> Boolean) = count(test) * 2 > size

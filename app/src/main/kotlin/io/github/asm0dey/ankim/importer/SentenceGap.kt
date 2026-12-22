@file:Suppress("ktlint:standard:filename")

package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Gap
import java.text.Normalizer

private const val MIN_SHARED_LETTERS = 3
private const val MAX_LENGTH_DIFFERENCE = 3

/** A word that stands before others this often belongs to them, and isn't there by chance. */
private const val MIN_LEAD_NOTES = 5
private const val MIN_LEAD_PERCENT = 4

/** Different words that are counted. In a deck with more, which ones depends on the order of the notes. */
private const val MAX_COUNTED = 20_000

/** Letters and digits, also around an apostrophe, a hyphen, a mark between syllables or an invisible joiner. */
private val token = Regex("""[\p{L}\p{M}\p{N}]+(?:['’|·\-\u2010\u2011\u200C\u200D][\p{L}\p{M}\p{N}]+){0,9}""")

/** What can stand between two words that belong together. */
private val joint = Regex("""[\s"'\p{Ps}\p{Pe}\p{Pi}\p{Pf}]+""")

/** Makes gaps from example sentences, by comparing letters. [learn] needs every word of the deck before the first [gap]. */
class SentenceGaps {
    /**
     * On how many notes a word stands right before one whose value it could be a form of, minus those where it stands
     * before that value: "in" is followed by "the house" as well as by "house", but "the" isn't.
     */
    private val leads = HashMap<String, Int>()

    /** On how many notes there was any such word. */
    private var notes = 0

    fun learn(word: DraftItem) {
        val example = Example.of(word) ?: return
        val lead = example.lead ?: return
        notes++
        count(example.letters(lead), 1)
        if (example.letters(lead) == letters(example.value.orEmpty())) example.joinedBefore(lead)?.let { count(example.letters(it), -1) }
    }

    private fun count(
        text: String,
        change: Int,
    ) {
        if (text in leads || leads.size < MAX_COUNTED) leads.merge(text, change, Int::plus)
    }

    /** Null when the sentence has no translation, or doesn't show clearly what to hide. */
    fun gap(word: DraftItem): Gap? {
        val example = Example.of(word) ?: return null
        val meaning = example.meaning ?: return null
        val lead = example.lead?.takeIf { isKnown(example.letters(it)) }
        val (hidden, hint) =
            when {
                lead != null -> lead to example.value
                example.letters(example.form) != letters(example.word) -> example.form to example.word
                else -> return null
            }
        // Then it is another example, not a translation.
        val given = setOf(example.letters(hidden), example.letters(example.form))
        if (token.findAll(meaning).any { letters(it.value) in given }) return null
        val answer = example.tokens[hidden]
        return Gap(example.sentence.replaceRange(answer.range, GAP), answer.value, hint, meaning, example.audio)
    }

    private fun isKnown(lead: String): Boolean {
        val count = leads[lead] ?: 0
        return count >= MIN_LEAD_NOTES && count * 100L >= notes.toLong() * MIN_LEAD_PERCENT
    }
}

/** A sentence with exactly one form of the word. */
private class Example(
    /** The value to choose that stands before the word, as in "der Kampf". */
    val value: String?,
    /** Without [value]. */
    val word: String,
    val sentence: String,
    val meaning: String?,
    val audio: String?,
    val tokens: List<MatchResult>,
    /** Where in [tokens] the form of the word is. */
    val form: Int,
) {
    /** Where the word is that stands right before the form and could be a form of [value]. */
    val lead = joinedBefore(form)?.takeIf { isLike(letters(it), letters(value.orEmpty())) }

    fun letters(at: Int) = letters(tokens[at].value)

    /** Where the word right before the one [at] is, if nothing but spaces, quotes or brackets separates them. */
    fun joinedBefore(at: Int): Int? {
        val before = tokens.getOrNull(at - 1) ?: return null
        return (at - 1).takeIf { joint.matches(sentence.substring(before.range.last + 1, tokens[at].range.first)) }
    }

    companion object {
        fun of(item: DraftItem): Example? {
            if (item.front.length > MAX_ASKED) return null
            val value = beforeWord(item.front, item.extras)?.value
            val word = item.front.drop(value?.length ?: 0).trim()
            if (token.findAll(word).count() != 1) return null
            val content = cleanField(item.example ?: return null)
            val lines = content.text.lines()
            val sentence = lines.first()
            // Without spaces, there is no telling where a word ends.
            if (GAP in sentence || ' ' !in sentence) return null
            val tokens = token.findAll(sentence).toList()
            val letters = letters(word)
            val form = tokens.indices.singleOrNull { isForm(letters(tokens[it].value), letters) } ?: return null
            return Example(value, word, sentence, lines.getOrNull(1), content.audio, tokens, form)
        }
    }
}

/** The choice that a word is shown with, as in "der Kampf". */
internal fun beforeWord(
    front: String,
    extras: List<Extra>,
) = extras.find { it.options.isNotEmpty() && front.startsWith("${it.value} ", ignoreCase = true) }

/** Whether two spellings, neither known to be the base form, can be forms of one word. */
internal fun areForms(
    one: String,
    other: String,
): Boolean {
    val (short, long) = listOf(letters(one), letters(other)).sortedBy { it.length() }
    return isForm(short, long)
}

private fun isForm(
    text: String,
    word: String,
): Boolean {
    val shared = text.commonPrefixWith(word).length()
    return shared >= MIN_SHARED_LETTERS && shared * 5 >= word.length() * 3 &&
        text.length() - word.length() in -MAX_LENGTH_DIFFERENCE..MAX_LENGTH_DIFFERENCE
}

/** Whether [text] can be a form of the short word [value]. */
private fun isLike(
    text: String,
    value: String,
) = text.isNotEmpty() && value.isNotEmpty() && text.codePointAt(0) == value.codePointAt(0) && text.length() <= value.length() + 1

private fun String.length() = codePointCount(0, length)

/** Without case, and without anything that is no letter or part of one. */
private fun letters(text: String) =
    buildString {
        Normalizer.normalize(text, Normalizer.Form.NFC).lowercase().codePoints().forEach { char ->
            val isMark = Character.getType(char).toByte() in listOf(Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK)
            if (Character.isLetter(char) || isMark) appendCodePoint(char)
        }
    }

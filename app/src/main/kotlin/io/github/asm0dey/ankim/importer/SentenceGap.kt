@file:Suppress("ktlint:standard:filename")

package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Gap
import java.text.Normalizer

private const val MIN_SHARED_LETTERS = 3
private const val MAX_LENGTH_DIFFERENCE = 3

/** A word that stands before others this often belongs to them, and isn't there by chance. */
private const val MIN_LEAD_NOTES = 5
private const val MIN_LEAD_PERCENT = 1

/** Different words that are kept, each of up to [MAX_ASKED] characters. */
private const val MAX_KEPT = 20_000

private val whitespace = Regex("""\s+""")

/** Letters and digits, also around an apostrophe, a hyphen or a mark between syllables. */
private val token = Regex("""[\p{L}\p{M}\p{N}]+(?:['’|·\-\u2010\u2011][\p{L}\p{M}\p{N}]+){0,9}""")

/** What can stand between two words that belong together. */
private val joint = Regex("""[\s"'\p{Ps}\p{Pe}\p{Pi}\p{Pf}]+""")

/** Makes gaps from example sentences, by comparing letters. [learn] needs every word of the deck before the first [gap]. */
class SentenceGaps {
    /**
     * On how many notes a word stands right before one that has a value to choose, minus those where it stands before
     * that value: "in" is followed by "the house" as well as by "house", but "the" isn't.
     */
    private val before = HashMap<String, Int>()

    /** The words that have a value to choose, spelled as in the deck. */
    private val valued = HashSet<String>()
    private var notes = 0

    fun learn(word: DraftItem) {
        val example = Example.of(word) ?: return
        val value = example.value ?: return
        notes++
        if (example.word.length <= MAX_ASKED && valued.size < MAX_KEPT) valued += example.word
        val lead = example.before(example.form) ?: return
        example.count(lead, 1)
        if (example.letters(lead) == letters(value)) example.before(lead)?.let { example.count(it, -1) }
    }

    private fun Example.count(
        at: Int,
        change: Int,
    ) {
        val text = letters(at)
        if (text.length <= MAX_ASKED && (text in before || before.size < MAX_KEPT)) before.merge(text, change, Int::plus)
    }

    /** Null when the sentence has no translation, or doesn't show clearly what to hide. */
    fun gap(word: DraftItem): Gap? {
        val example = Example.of(word) ?: return null
        val meaning = example.meaning ?: return null
        val lead = example.value?.let { example.lead(it) }
        val (hidden, hint) =
            when {
                lead != null -> lead to example.value
                example.letters(example.form) != letters(example.word) -> example.form to example.word
                else -> return null
            }
        val answer = example.tokens[hidden]
        return Gap(example.sentence.replaceRange(answer.range, GAP), answer.value, hint, meaning, example.audio)
    }

    /** The word that stands for [value] before the form, with at most one other between them. */
    private fun Example.lead(value: String): Int? {
        val next = before(form) ?: return null
        if (isLead(next, value)) return next
        return before(next)?.takeIf { isLead(it, value) && !isApart(next) }
    }

    private fun Example.isLead(
        at: Int,
        value: String,
    ) = isLike(letters(at), letters(value)) && isFrequent(at)

    /** Whether the word before the form has a lead of its own, or takes the place of one. */
    private fun Example.isApart(at: Int): Boolean {
        val text = tokens[at].value
        return isFrequent(at) || text in valued || (text.first().isUpperCase() && word.first().isUpperCase())
    }

    private fun Example.isFrequent(at: Int): Boolean {
        val count = before[letters(at)] ?: 0
        return count >= MIN_LEAD_NOTES && count * 100L >= notes * MIN_LEAD_PERCENT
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
    fun letters(at: Int) = letters(tokens[at].value)

    /** The token before the one at [at], null if there is none or something separates them. */
    fun before(at: Int): Int? =
        (at - 1).takeIf { it >= 0 && joint.matches(sentence.substring(tokens[it].range.last + 1, tokens[at].range.first)) }

    companion object {
        fun of(item: DraftItem): Example? {
            val value =
                item.extras.find { it.options.isNotEmpty() && item.front.startsWith("${it.value} ", ignoreCase = true) }?.value
            val word = item.front.drop(value?.length ?: 0).trim()
            if (whitespace in word) return null
            val content = cleanField(item.example ?: return null)
            val lines = content.text.lines()
            val sentence = lines.first()
            // Without spaces, there is no telling where a word ends.
            if (GAP in sentence || !sentence.contains(whitespace)) return null
            val tokens = token.findAll(sentence).toList()
            val letters = letters(word)
            val texts = tokens.map { letters(it.value) }
            val form = texts.indices.singleOrNull { isForm(texts[it], letters) } ?: return null
            // A word like it beside a compound of the word itself, as "run" beside "race-runner", is hardly its form.
            if (texts[form] != letters && texts.any { letters in it && it != texts[form] }) return null
            return Example(value, word, sentence, lines.getOrNull(1), content.audio, tokens, form)
        }
    }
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

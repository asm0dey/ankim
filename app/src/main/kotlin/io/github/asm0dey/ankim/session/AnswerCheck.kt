package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.importer.areForms
import java.text.Normalizer
import kotlin.math.abs

data class Verdict(
    val rating: Rating,
    val note: String? = null,
)

private const val MIN_TYPO_LETTERS = 6

/** More forms of one word than this are no forms. */
private const val MAX_FORMS = 10

/** An accent that text can only have as a mark of its own, such as one for stress. */
private const val STRESS = "\u0301"

private val whitespace = Regex("""\s+""")
private val wordWithPlus = Regex("""(?<!\S)\+\S*""")
private val marks = Regex("""\p{Mn}+""")

/** Not between digits, as in "3,50". A "|" between spaces isn't inside a word. */
private const val SEPARATORS = ",;/\u3001\u060C\u061B\n"
private val separator = Regex("""(?<!\p{N})[$SEPARATORS]|[$SEPARATORS](?!\p{N})|(?<=\s)\|(?=\s)""")

/** Between the clauses of a sentence, a comma doesn't separate answers. After the end of another sentence it does. */
private const val SENTENCE_ENDS = ".!?\u3002\u061F\u0964"
private val commaInSentence = Regex("""(?<![$SENTENCE_ENDS])[,\u3001\u060C]""")

/** Accents that stand alone are apostrophes to whoever types them. NFKC would put them on a letter. */
private val loneAccents = Regex("""[\p{Sk}\u02BB-\u02BD]""")
private val noText = Regex("""[^\p{L}\p{M}\p{N}]+""")

/**
 * Compares what was [typed] with every answer in [accepted], as the deck writes them. [hint] is the base form, which gets
 * a note of its own when it is typed. Follows Unicode, not the rules of a language.
 */
fun checkTyped(
    typed: String,
    accepted: List<String>,
    allowTypo: Boolean,
    hint: String? = null,
): Verdict {
    if (typed.isBlank()) return Verdict(Rating.AGAIN)
    val whole = normalized(typed)
    val given = listOf(whole, withoutOptional(whole)).filter { it == whole || hasText(it) }.distinct()
    val keys = given.map(::key)
    if (keys.any { key -> accepted.any { key in answerKeys(it) } }) return Verdict(Rating.GOOD)
    if (hint != null && answerKeys(hint).let { hints -> keys.any(hints::contains) }) return Verdict(Rating.AGAIN, "Right word, wrong form")

    val forms = accepted.flatMap(::forms)
    val bare = keys.map(::withoutAccents)
    forms.find { withoutAccents(key(it)) in bare }?.let { return Verdict(Rating.AGAIN, "Check the accents: $it") }
    return Verdict(if (allowTypo && forms.any { form -> given.any { hasOneTypo(it, form) } }) Rating.HARD else Rating.AGAIN)
}

/** Everything that is right when [answer] is, each as [key] makes it. */
internal fun answerKeys(answer: String): Set<String> {
    val keys = forms(answer).mapTo(HashSet(), ::key)
    // With the marks between syllables or forms, as the deck writes it.
    keys += key(normalized(answer))
    return (keys + keys.map { it.replace(STRESS, "") }).filterTo(HashSet(), String::isNotEmpty)
}

/** A [normalized] text without brackets and words with a plus. */
internal fun withoutOptional(text: String): String = mapInBrackets(text) { null }.replace(wordWithPlus, " ").trim()

/** The whole [answer] and its parts, each with and without what is optional. */
private fun forms(answer: String): List<String> {
    // Separators in brackets don't separate answers.
    val whole = mapInBrackets(normalized(answer)) { if (it in SEPARATORS || it == '|') ' ' else it }
    val isSentence = withoutOptional(whole).lastOrNull()?.let { it in SENTENCE_ENDS } == true
    val text = if (isSentence) whole.replace(commaInSentence, " ") else whole
    val parts = text.split(separator).filter { hasText(withoutOptional(it)) }
    return (parts + text)
        .flatMap { part -> listOf(withoutOptional(part), part).filter { it == text || hasText(it) } }
        .distinct()
        .flatMap(::formsOfWords)
        .distinct()
}

/** "amigo|amiga" is two forms of a word, "ab|biegen" is one word with a mark inside. */
private fun formsOfWords(text: String): List<String> {
    if ('|' !in text) return listOf(text.trim())
    val words =
        text.trim().split(whitespace).map { word ->
            val sides = word.split('|')
            if (sides.size in 2..MAX_FORMS && sides.all { areForms(sides[0], it) }) sides else listOf(sides.joinToString(""))
        }
    return List(words.maxOf { it.size }) { at -> words.joinToString(" ") { it.getOrElse(at) { _ -> it.last() } } }
}

/** Replaces the characters in brackets, and the brackets. A null leaves one out. Brackets without a partner are text. */
private fun mapInBrackets(
    text: String,
    change: (Char) -> Char?,
): String {
    val open = ArrayDeque<Int>()
    val depths = IntArray(text.length + 1)
    text.forEachIndexed { at, char ->
        when (char) {
            '(', '[', '{', '【', '〔' -> {
                open += at
            }

            ')', ']', '}', '】', '〕' -> {
                open.removeLastOrNull()?.let {
                    depths[it]++
                    depths[at + 1]--
                }
            }
        }
    }
    var depth = 0
    return buildString {
        text.forEachIndexed { at, char ->
            depth += depths[at]
            (if (depth > 0) change(char) else char)?.let(::append)
        }
    }
}

internal fun normalized(text: String) = Normalizer.normalize(text.replace(loneAccents, ""), Normalizer.Form.NFKC)

internal fun hasText(text: String) = text.codePoints().anyMatch(Character::isLetterOrDigit)

/** What is compared of a [normalized] text: letters, marks and digits, or everything if there are none. */
private fun key(text: String): String {
    val compared = if (hasText(text)) text.replace(noText, "") else text.trim()
    val folded = buildString { compared.codePoints().forEach { append(folded(String(Character.toChars(it)))) } }
    return Normalizer.normalize(folded, Normalizer.Form.NFC)
}

/** Unicode's case folding, which Java lacks. */
private fun folded(char: String): String {
    val folded = char.lowercase().uppercase().lowercase()
    // Case folding keeps a letter that only shares its capital with an ASCII one.
    return if (folded.length == 1 && folded[0] < '\u0080' && char[0] >= '\u0080') char else folded
}

/** Of a [key]. A letter that can't be taken apart, such as one with a stroke, says in its name what it is based on. */
private fun withoutAccents(key: String): List<String> =
    Normalizer
        .normalize(key, Normalizer.Form.NFD)
        .replace(marks, "")
        .uppercase()
        .codePoints()
        .toArray()
        .map { char -> if (char < 128) String(Character.toChars(char)) else baseName(char) }

private fun baseName(char: Int) =
    Character.getName(char)?.substringBefore(" WITH ")?.removePrefix("LATIN CAPITAL LETTER ") ?: String(Character.toChars(char))

/** Whether one long word differs by one letter, and nothing else does. */
private fun hasOneTypo(
    typed: String,
    answer: String,
): Boolean {
    val typedWords = words(typed)
    val words = words(answer)
    if (typedWords.size != words.size) return false
    val (typedWord, word) = typedWords.zip(words).filter { (typed, word) -> typed != word }.singleOrNull() ?: return false
    return word.codePoints().filter(Character::isLetter).count() >= MIN_TYPO_LETTERS &&
        word.none(Char::isDigit) && isOneEdit(typedWord.codePoints().toArray(), word.codePoints().toArray())
}

private fun words(text: String) = text.split(whitespace).filter(::hasText).map { key(it).replace(STRESS, "") }

/** One letter inserted, missing or changed, or two neighbours swapped. */
private fun isOneEdit(
    one: IntArray,
    other: IntArray,
): Boolean {
    if (abs(one.size - other.size) > 1) return false
    val shortest = minOf(one.size, other.size)
    val start = (0 until shortest).firstOrNull { one[it] != other[it] } ?: shortest
    val end = (0 until shortest - start).firstOrNull { one[one.lastIndex - it] != other[other.lastIndex - it] } ?: (shortest - start)
    val left = one.size - start - end
    val right = other.size - start - end
    val isSwap = left == 2 && right == 2 && one[start] == other[start + 1] && one[start + 1] == other[start]
    return isSwap || (left <= 1 && right <= 1)
}

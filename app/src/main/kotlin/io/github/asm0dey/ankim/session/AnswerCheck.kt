package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.importer.areForms
import java.text.Normalizer
import kotlin.math.abs

data class Verdict(
    /** Null when the answer isn't wrong, but another one is asked for. Then the learner tries again, and nothing is recorded. */
    val rating: Rating?,
    val note: String? = null,
)

private const val MIN_TYPO_LETTERS = 6

/** More forms of one word than this are no forms. */
private const val MAX_FORMS = 10

/** An accent that text can only have as a mark of its own, such as one for stress. */
private const val STRESS = "\u0301"

private val whitespace = Regex("""\s+""")
private val wordWithPlus = Regex("""(?<!\S)\+\S*""")
private val firstLetter = Regex("""[\p{L}\p{N}]\p{M}*""")
private val marks = Regex("""\p{Mn}+""")

/** Slashes, line breaks, and what Unicode names a comma or semicolon in scripts of today. */
private const val SEPARATORS =
    ",;/\n\u055D\u060C\u061B\u07F8\u1363\u1364\u1802\u1808\u204F\u2E41\u2E4C\u3001\uA4FE\uA60D\uA6F5\uA6F6"

/** Not between digits, as in "3,50". A "|" between spaces isn't inside a word. */
private val separator = Regex("""(?<!\p{N})[$SEPARATORS]|[$SEPARATORS](?!\p{N})|(?<=\s)\|(?=\s)""")

/** Unicode's property Sentence_Terminal (PropList.txt, version 17), which Java's regular expressions lack, without the full stop. */
private const val SENTENCE_TERMINALS =
    """\u0021\u003F\u0589\u061D-\u061F\u06D4\u0700-\u0702\u07F9\u0837\u0839\u083D-\u083E\u0964-\u0965\u104A-\u104B""" +
        """\u1362\u1367-\u1368\u166E\u1735-\u1736\u17D4-\u17D5\u1803\u1809\u1944-\u1945\u1AA8-\u1AAB\u1B4E-\u1B4F""" +
        """\u1B5A-\u1B5B\u1B5E-\u1B5F\u1B7D-\u1B7F\u1C3B-\u1C3C\u1C7E-\u1C7F\u2024\u203C-\u203D\u2047-\u2049\u2CF9-\u2CFB""" +
        """\u2E2E\u2E3C\u2E53-\u2E54\u3002\uA4FF\uA60E-\uA60F\uA6F3\uA6F7\uA876-\uA877\uA8CE-\uA8CF\uA92F\uA9C8-\uA9C9""" +
        """\uAA5D-\uAA5F\uAAF0-\uAAF1\uABEB\uFE12\uFE15-\uFE16\uFE52\uFE56-\uFE57\uFF01\uFF0E\uFF1F\uFF61""" +
        """\x{10A56}-\x{10A57}\x{10F55}-\x{10F59}\x{10F86}-\x{10F89}\x{11047}-\x{11048}\x{110BE}-\x{110C1}""" +
        """\x{11141}-\x{11143}\x{111C5}-\x{111C6}\x{111CD}\x{111DE}-\x{111DF}\x{11238}-\x{11239}\x{1123B}-\x{1123C}""" +
        """\x{112A9}\x{113D4}-\x{113D5}\x{1144B}-\x{1144C}\x{115C2}-\x{115C3}\x{115C9}-\x{115D7}\x{11641}-\x{11642}""" +
        """\x{1173C}-\x{1173E}\x{11944}\x{11946}\x{11A42}-\x{11A43}\x{11A9B}-\x{11A9C}\x{11C41}-\x{11C42}""" +
        """\x{11EF7}-\x{11EF8}\x{11F43}-\x{11F44}\x{16A6E}-\x{16A6F}\x{16AF5}\x{16B37}-\x{16B38}\x{16B44}""" +
        """\x{16D6E}-\x{16D6F}\x{16E98}\x{1BC9F}\x{1DA88}"""

/** An ellipsis ends no sentence. */
private const val SENTENCE_END = """(?:[$SENTENCE_TERMINALS]|(?<!\.)\.)"""

private val sentenceEnd = Regex(SENTENCE_END)

/** They can follow the end of a sentence. */
private const val CLOSING = """[\p{Pe}\p{Pf}\p{Pi}"'\s]"""

private val closing = Regex(CLOSING)

/** Between the clauses of a sentence, a comma doesn't separate answers. After the end of another sentence it does. */
private val separatorInSentence = Regex("""(?=[$SEPARATORS])(?<!$SENTENCE_END$CLOSING{0,3})[^/\n]""")

/** Accents that stand alone are apostrophes to whoever types them. NFKC would put them on a letter. */
private val loneAccents = Regex("""[\p{Sk}\u02BB-\u02BD]""")
private val noText = Regex("""[^\p{L}\p{M}\p{N}]+""")

/**
 * Compares what was [typed] with the answers of the [exercise], as the deck writes them. Follows Unicode, not the rules of
 * a language.
 */
fun checkTyped(
    typed: String,
    exercise: Exercise.Type,
): Verdict {
    if (typed.isBlank()) return Verdict(Rating.AGAIN)
    val given = variants(typed)
    val keys = given.map(::key)

    fun isAny(answers: List<String>) = answers.any { answer -> answerKeys(answer).let { keys.any(it::contains) } }

    if (isAny(exercise.accepted)) return Verdict(Rating.GOOD)
    if (isAny(listOfNotNull(exercise.hint))) return Verdict(Rating.AGAIN, "Right word, wrong form")
    if (isAny(exercise.alsoFits)) return Verdict(null, "That fits too. This one starts with “${firstLetter(exercise.accepted.last())}”.")

    val forms = exercise.accepted.flatMap(::forms)
    val bare = keys.map(::withoutAccents)
    forms.find { withoutAccents(key(it)) in bare }?.let { return Verdict(Rating.AGAIN, "Check the accents: $it") }
    val isTypo = exercise.allowTypo && forms.any { form -> given.any { hasOneTypo(it, form) } } && !isAny(exercise.notTypos)
    return Verdict(if (isTypo) Rating.HARD else Rating.AGAIN)
}

/** Whether [typed] is right when [answer] is. */
internal fun isRight(
    typed: String,
    answer: String,
) = answerKeys(answer).let { right -> variants(typed).any { key(it) in right } }

/** With and without what is optional. */
private fun variants(typed: String): List<String> {
    val whole = normalized(typed)
    return listOf(whole, withoutOptional(whole)).filter { it == whole || hasText(it) }.distinct()
}

private fun firstLetter(answer: String) =
    withoutOptional(normalized(answer)).let {
        firstLetter.find(it)?.value
            ?: it.take(if (it.firstOrNull()?.isHighSurrogate() == true) 2 else 1)
    }

/** Everything that is right when [answer] is, each as [key] makes it. */
internal fun answerKeys(answer: String): Set<String> {
    val keys = forms(answer).mapTo(HashSet(), ::key)
    // With the marks between syllables or forms, as the deck writes it.
    keys += key(normalized(answer))
    return (keys + keys.map { it.replace(STRESS, "") }).filterTo(HashSet(), String::isNotEmpty)
}

/** Everything that is right for any of [answers], for comparing it with the texts of a whole deck. */
internal class AnswerSet(
    answers: List<String>,
) {
    val keys: Set<String> = answers.flatMapTo(HashSet(), ::answerKeys)
    private val hashes = keys.map { it.hashCode() }.toIntArray()

    /** Whether something is right for both. */
    fun shares(text: String) = mayShare(text) && answerKeys(text).any(keys::contains)

    /** Whether something right for [text] could be typed by mistake, one letter away from a long answer. */
    fun isClose(text: String) =
        mayBeClose(text) &&
            answerKeys(text).any { key ->
                key !in keys &&
                    keys.any {
                        it.length >= MIN_TYPO_LETTERS && isOneEdit(it.codePoints().toArray(), key.codePoints().toArray())
                    }
            }

    // Nearly all texts fail these. They make no objects, and only look at letters that need no care: [answerKeys] is slow.

    private fun mayShare(text: String): Boolean {
        // Like String.hashCode, of the part and of the whole.
        var part = 0
        var whole = 0
        for (char in text) {
            if (char == ',' || char == ';') {
                if (part in hashes) return true
                part = 0
                continue
            }
            when (val letter = simpleKey(char)) {
                SKIPPED -> {}

                NOT_SIMPLE -> {
                    return keys.any { hasLetters(text, it) }
                }

                else -> {
                    part = 31 * part + letter.code
                    whole = 31 * whole + letter.code
                }
            }
        }
        // Without a letter, the other characters count.
        return whole == 0 || part in hashes || whole in hashes
    }

    /** One typo in a long word leaves its first or its last two letters. */
    private fun mayBeClose(text: String): Boolean {
        // A character that needs care can become several.
        val longest = if (text.any { it >= '\u0080' && simpleKey(it) == NOT_SIMPLE }) Int.MAX_VALUE else text.length + 1
        return keys.any {
            it.length >= MIN_TYPO_LETTERS && it.codePointCount(0, it.length) <= longest &&
                (hasLetters(text, it.take(2)) || hasLetters(text, it.takeLast(2)))
        }
    }

    /** Whether [letters] are in [text] in this order, as they are if [text] is right for them. True if that is hard to tell. */
    private fun hasLetters(
        text: String,
        letters: String,
    ): Boolean {
        var at = 0
        for (char in text) {
            val letter = simpleKey(char)
            if (letter == NOT_SIMPLE && char >= '\u0080') return true
            if (letters[at] == (if (letter == NOT_SIMPLE) char else letter) && ++at == letters.length) return true
        }
        return false
    }
}

private const val IRRELEVANT = " .!?-'’"
private const val SKIPPED = '\uFFFE'
private const val UNKNOWN = '\u0000'
private const val NOT_SIMPLE = '\uFFFF'

/** By character, its [simpleKey]. Threads can only write the same values. */
private val simple = CharArray(1 shl Char.SIZE_BITS)

/** The [key] of a letter that is always a single letter, whatever is next to it. [SKIPPED] if it never matters, [NOT_SIMPLE] for others. */
private fun simpleKey(char: Char): Char {
    if (simple[char.code] == UNKNOWN) {
        // The parts of Korean syllables join, and so do marks.
        val isAlone = char.isLetter() && char !in '\u1100'..'\u11FF'
        val key = if (isAlone) anyKey(normalized(char.toString())).singleOrNull()?.takeIf(Char::isLetter) else null
        simple[char.code] = key ?: if (char in IRRELEVANT) SKIPPED else NOT_SIMPLE
    }
    return simple[char.code]
}

/** A [normalized] text without brackets and words with a plus. */
internal fun withoutOptional(text: String): String =
    mapInBrackets(text) { null }.let { if ('+' in it) it.replace(wordWithPlus, " ") else it }.trim()

/** The whole [answer] and its parts, each with and without what is optional. */
private fun forms(answer: String): List<String> {
    // Separators in brackets don't separate answers.
    val whole = mapInBrackets(normalized(answer)) { if (it in SEPARATORS || it == '|') ' ' else it }
    // Most texts have none, and looking for one is slow.
    val hasParts = whole.any { it in SEPARATORS || it == '|' }
    val text = if (hasParts && isSentence(withoutOptional(whole))) whole.replace(separatorInSentence, " ") else whole
    val parts = (if (hasParts) text.split(separator) else listOf(text)).filter { hasText(withoutOptional(it)) }
    return (parts + text)
        .flatMap { part -> listOf(withoutOptional(part), part).filter { it == text || hasText(it) } }
        .distinct()
        .flatMap(::formsOfWords)
        .distinct()
}

private fun isSentence(text: String): Boolean {
    val last = text.indices.reversed().find { !closing.matches(text.substring(it, it + 1)) } ?: return false
    // A semicolon is also how Unicode writes the Greek question mark.
    return text[last] == ';' || sentenceEnd.matchesAt(text, if (text[last].isLowSurrogate()) maxOf(last - 1, 0) else last)
}

/** "amigo|amiga" is two forms of a word, "ab|biegen" is one word with a mark inside. */
internal fun formsOfWords(text: String): List<String> {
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
    if (text.none { it in "([{【〔" }) return text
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
    val key = StringBuilder(text.length)
    for (char in text) {
        val letter = simpleKey(char)
        if (letter == NOT_SIMPLE) return anyKey(text)
        if (letter != SKIPPED) key.append(letter)
    }
    return if (key.isEmpty()) anyKey(text) else key.toString()
}

/** The slow way, for any text. */
private fun anyKey(text: String): String {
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

package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Gender
import io.github.asm0dey.ankim.dictionary.parseGermanWord

// Everything German in an import. Only the guesses may look at a deck whose language isn't "de".

private val separablePrefix = Regex("""(?<=\p{L})\|-?(?=\p{L})""")

/** "denken an +Akk" */
private val governedCase = Regex("""\s*\+\s?(?:Dat(?:iv)?|Akk(?:usativ)?|Gen(?:itiv)?)\b\.?""", RegexOption.IGNORE_CASE)
private val lastWord = Regex("""\s\S+$""")

private val noPlural = Regex("""^(?:keine?|ohne|no|none|(?:nur )?(?:sg|sing|singular))\b""", RegexOption.IGNORE_CASE)
private val onlyPlural = Regex("""^(?:nur|only) pl|^plural only|^pluralwort""", RegexOption.IGNORE_CASE)
private val inBrackets = Regex("""\([^()]*\)""")
private val leadingDie = Regex("^die ", RegexOption.IGNORE_CASE)
private val noun = Regex("""\p{Lu}[\p{L}\p{M}'’ -]+""")

// English has "die" too, so that alone is no sign.
private val articleSign = Regex("""\b(?:[Dd]er|[Dd]ie|[Dd]as) \p{Lu}|^(?:der|das)$""")
private val letterSign = Regex("[äöüÄÖÜß]")

/** The word side of a German note, from the cleaned texts of its fields. */
internal fun germanWordSide(
    word: String,
    articleText: String,
    pluralText: String,
): WordSide {
    val (headword, grammar) = headword(word)
    val front = withArticle(articleText, headword)
    val fieldGender = Gender.entries.find { it.article == articleText.lowercase() }
    // "das heißt" has an article field too, but no gender.
    val gender = fieldGender?.takeIf { front.drop(it.article.length + 1).first().isUpperCase() } ?: parseGermanWord(front).article
    val plurals = plurals(pluralText)
    val pluralOnly =
        onlyPlural.containsMatchIn(pluralText) || (gender == Gender.F && plurals?.singleOrNull() == front.replace(leadingDie, ""))
    return WordSide(
        front = front,
        grammar = grammar,
        article = gender.takeUnless { pluralOnly },
        pluralOnly = pluralOnly,
        plurals = if (pluralOnly) emptyList() else plurals,
    )
}

/**
 * The word as people write it, and the cases it takes, which nobody should have to type: "ab|biegen" and "",
 * "denken an" and "+Akk". A word with several prepositions stands alone: "sich streiten" and "mit +Dat über +Akk".
 */
private fun headword(text: String): Pair<String, String> {
    val joined = text.replace(separablePrefix, "")
    val cases = governedCase.findAll(joined).toList()
    if (cases.isEmpty()) return joined to ""
    val beforeFirst = joined.take(cases.first().range.first)
    val word = if (cases.size == 1) joined.replace(governedCase, "").trim() else beforeFirst.replace(lastWord, "")
    if (word.isBlank()) return joined to ""
    val grammar = if (cases.size == 1) cases.single().value else joined.drop(word.length)
    return word to grammar.trim()
}

/** Null when the text gives no whole plural: endings such as "-e" are left to the dictionary. */
private fun plurals(text: String): List<String>? {
    if (noPlural.containsMatchIn(text)) return emptyList()
    return splitPlurals(text.replace(inBrackets, " "))
        .map { it.replace(leadingDie, "") }
        .filter(noun::matches)
        .distinct()
        .ifEmpty { null }
}

internal fun looksGerman(text: String) = articleSign in text || letterSign in text

/** "de" when German articles and umlauts say so. Null means no guess, not "no language". */
fun guessLanguage(samples: List<AnkiNote>): String? {
    val notes = samples.map { note -> note.fields.map { cleanField(it).text } }
    val withArticle = notes.count { fields -> fields.any(articleSign::containsMatchIn) }
    val withLetter = notes.count { fields -> fields.any(letterSign::containsMatchIn) }
    // Umlauts alone could be Swedish or Turkish.
    return if (withArticle * 10 > notes.size && (withArticle + withLetter) * 4 > notes.size) "de" else null
}

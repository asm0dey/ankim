package io.github.asm0dey.ankim.dictionary

import io.github.asm0dey.ankim.data.Gender
import java.io.InputStream
import java.text.Normalizer

/**
 * @property plurals the main one first. Empty means that the dictionary gives none, not that the noun has no
 * plural: *Herz* is an example.
 */
data class Noun(
    val word: String,
    val gender: Gender,
    val plurals: List<String>,
)

/**
 * German nouns from the text that [open] returns, one `word<TAB>genders<TAB>plurals` per line.
 *
 * In the app that is `assets.open("nouns.tsv")`: the Android build unpacks `assets/nouns.tsv.gz`, which
 * tools/build_nouns.py writes, and drops the `.gz`.
 */
class NounDictionary(
    private val open: () -> InputStream,
) {
    private class Entry(
        val genders: List<Gender>,
        val plurals: List<String>,
    )

    /** One pass over the file. Words that are missing or ambiguous are absent from the result. */
    fun find(cards: Set<GermanWord>): Map<GermanWord, Noun> {
        val wanted = cards.mapTo(HashSet()) { it.word }
        val entries = HashMap<String, MutableList<Entry>>()
        open().bufferedReader().useLines { lines ->
            for (line in lines) {
                val word = line.substringBefore('\t')
                if (word !in wanted) continue
                val (_, genders, plurals) = line.split('\t')
                entries.getOrPut(word, ::mutableListOf) +=
                    Entry(
                        genders.split(':').map { Gender.valueOf(it.uppercase()) },
                        plurals.split(',').filter(String::isNotEmpty),
                    )
            }
        }
        return buildMap {
            for (card in cards) {
                val matching =
                    entries[card.word].orEmpty().filter { card.article == null || card.article in it.genders }
                val gender = card.article ?: matching.flatMap { it.genders }.distinct().singleOrNull()
                if (gender == null || matching.isEmpty()) continue
                put(card, Noun(card.word, gender, matching.flatMap { it.plurals }.distinct()))
            }
        }
    }
}

data class GermanWord(
    val article: Gender?,
    val word: String,
)

private val spaces = Regex("""[\s\u00A0]+""")
private val note = Regex("""\(([^()]*)\)""")
private val separators = charArrayOf(',', ';', '/')

private fun articleGender(text: String) = Gender.entries.find { it.article == text.lowercase() }

/**
 * The noun on a card and the gender the card itself gives: "der Hund, -e", "Hund (m)", "die Katze / Katzen".
 * Anything that isn't clearly one singular noun comes back whole and without an article, so it finds nothing.
 */
fun parseGermanWord(cardText: String): GermanWord {
    val text = Normalizer.normalize(cardText, Normalizer.Form.NFC).replace(spaces, " ").trim()
    val notOneNoun = GermanWord(null, text)

    val plain = text.replace(note, " ")
    val end = plain.indexOfAny(separators).let { if (it < 0) plain.length else it }
    val head = plain.take(end).split(' ').filter(String::isNotEmpty)
    val tail = plain.drop(end)

    // What follows a noun is endings, plurals and articles. Other words mean a sentence: "Hund, komm her!"
    val tailWords = tail.split(' ', *separators).filter(String::isNotEmpty)
    val isSentence =
        tail.any { it in "!?" } ||
            tailWords.any { it.first().isLowerCase() && articleGender(it) == null && it != "des" }

    val article = head.firstOrNull()?.let(::articleGender)
    val word = (if (article == null) head else head.drop(1)).singleOrNull()
    if (isSentence || word == null || word.none(Char::isUpperCase)) return notOneNoun

    val notes = note.findAll(text).flatMap { it.groupValues[1].split(*separators) }.map(::label)
    val labels = tail.split(*separators).map(::label)
    if ((notes + labels).any { it == "pl" || it == "plural" }) return notOneNoun
    val marked =
        (
            notes.mapNotNull { n ->
                articleGender(n) ?: Gender.entries.find { it.name.lowercase() == n }
            } + labels.mapNotNull(::articleGender)
        ).toSet()
    if (article != null && marked.isNotEmpty() && article !in marked) return notOneNoun
    return GermanWord(article ?: marked.singleOrNull(), word)
}

private fun label(text: String) = text.trim().removeSuffix(".").lowercase()

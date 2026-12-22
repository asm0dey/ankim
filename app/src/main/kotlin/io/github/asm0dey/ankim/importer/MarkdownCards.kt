package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.ItemKind
import java.security.MessageDigest

private val entryStart = Regex("^[QC]:")

/** Not `[ ]`, and not `[…]`, which quotes an omission. */
private val bracketGap = Regex("""\[(?!(?:\s*|…)\])([^\[\]\n]+)\]""")
private val spaces = Regex(" {2,}")

/** Every gap is a card with the whole text, so a small file could grow without end. */
private const val MAX_ENTRY_GAPS = 20

/**
 * Cards written as `Q:` and `A:`, or as `C:` with `[gaps]`. Texts can have several lines and end at the next entry
 * or at `---`. Whatever is outside of entries is ignored.
 */
fun parseMarkdownCards(text: String): List<DraftItem> = entries(text).flatMap(::entryCards).distinctBy { it.sourceKey }

/**
 * How many entries give no card: without an answer or a gap, longer than [MAX_TEXT] or with more than
 * [MAX_ENTRY_GAPS] gaps.
 */
fun skippedMarkdownEntries(text: String): Int = entries(text).count { entryCards(it).isEmpty() }

private fun entries(text: String): List<String> =
    buildList<StringBuilder> {
        var isInside = false
        for (line in text.removePrefix("\uFEFF").lineSequence().map(String::trim)) {
            if (entryStart.containsMatchIn(line)) {
                isInside = true
                add(StringBuilder(line))
            } else if (line == "---") {
                isInside = false
            } else if (isInside && line.isNotEmpty()) {
                last().append('\n').append(line)
            }
        }
    }.map(StringBuilder::toString)

private fun entryCards(entry: String): List<DraftItem> {
    if (entry.length > MAX_TEXT) return emptyList()
    val key = MessageDigest.getInstance("SHA-256").digest(entry.toByteArray()).joinToString("") { "%02x".format(it) }
    if (entry.startsWith("C:")) return gapCards(key, entry.drop(2).trim())

    val question = entry.drop(2).substringBefore("\nA:").trim()
    val answer = entry.substringAfter("\nA:", "").trim()
    if (question.isEmpty() || answer.isEmpty()) return emptyList()
    return listOf(blankCard("$key:0", question, answer) ?: DraftItem("$key:0", ItemKind.PLAIN, question, answer))
}

/** One card per gap, with the other gaps filled in. */
private fun gapCards(
    key: String,
    text: String,
): List<DraftItem> {
    val gaps = bracketGap.findAll(text).toList()
    if (gaps.size > MAX_ENTRY_GAPS) return emptyList()

    fun filled(part: String) = part.replace(bracketGap, "$1")

    fun tidy(sentence: String) = sentence.replace(spaces, " ").trim()
    return gaps.mapIndexed { number, gap ->
        val content = gap.groupValues[1]
        val answer = content.trim()
        val sentence =
            tidy(filled(text.take(gap.range.first)) + content.replace(answer, GAP) + filled(text.drop(gap.range.last + 1)))
        gapCard("$key:$number", sentence, answer) ?: DraftItem("$key:$number", ItemKind.PLAIN, sentence, tidy(filled(text)))
    }
}

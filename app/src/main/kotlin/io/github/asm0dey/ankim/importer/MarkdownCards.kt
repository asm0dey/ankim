package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.ItemKind
import java.security.MessageDigest

private val entryStart = Regex("^[QC]:")
private val bracketGap = Regex("""\[([^\[\]\n]+)\]""")

/**
 * Cards written as `Q:` and `A:`, or as `C:` with `[gaps]`. Texts can have several lines and end at the next entry
 * or at `---`. Whatever is outside of entries is ignored.
 */
fun parseMarkdownCards(text: String): List<DraftItem> =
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
    }.flatMap { entryCards(it.toString()) }
        .distinctBy { it.sourceKey }

private fun entryCards(entry: String): List<DraftItem> {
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

    fun filled(part: String) = part.replace(bracketGap, "$1")
    return gaps.mapIndexed { number, gap ->
        val sentence = filled(text.take(gap.range.first)) + GAP + filled(text.drop(gap.range.last + 1))
        gapCard("$key:$number", sentence, gap.groupValues[1].trim())
            ?: DraftItem("$key:$number", ItemKind.PLAIN, sentence, filled(text))
    }
}

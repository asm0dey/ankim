package io.github.asm0dey.ankim.importer

import java.net.URLDecoder
import java.text.Normalizer

/** [audio] and [image] are the names of the first media files. */
data class CardText(
    val text: String,
    val audio: String?,
    val image: String?,
)

/** No card a person can study is longer, and the database must be able to read back what it stored. */
internal const val MAX_TEXT = 20_000

private const val MAX_MEDIA_NAME = 500

/** A quote that is still open after this many characters was never meant as one. */
private const val MAX_TAG = 2_000

private val lineTags =
    setOf(
        "address",
        "article",
        "blockquote",
        "br",
        "dd",
        "div",
        "dl",
        "dt",
        "footer",
        "h1",
        "h2",
        "h3",
        "h4",
        "h5",
        "h6",
        "header",
        "hr",
        "li",
        "ol",
        "p",
        "pre",
        "section",
        "table",
        "tr",
        "ul",
    )
private val rowTags = setOf("table", "tr")
private val cellTags = setOf("td", "th")
private val hiddenTags = setOf("script", "style")

private val lineEnds = Regex("[\r\n\t]")
private val spaces = Regex("""[\s\p{Z}]+""")
private val invisible = Regex("[\u00AD\u200B\u2060\uFEFF]")
private val sound = Regex("""\[sound:([^\[\]]{1,500})\]""")
private val source = Regex("""\ssrc\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""", RegexOption.IGNORE_CASE)
private val entity = Regex("""&(?:#(\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|([A-Za-z]{2,8}));""")

private val entities =
    mapOf(
        "nbsp" to " ",
        "ensp" to " ",
        "emsp" to " ",
        "thinsp" to " ",
        "shy" to "",
        "zwnj" to "\u200C",
        "zwj" to "\u200D",
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "szlig" to "ß",
        "ndash" to "–",
        "mdash" to "—",
        "hellip" to "…",
        "middot" to "·",
        "bull" to "•",
        "laquo" to "«",
        "raquo" to "»",
        "lsquo" to "‘",
        "rsquo" to "’",
        "sbquo" to "‚",
        "ldquo" to "“",
        "rdquo" to "”",
        "bdquo" to "„",
        "iexcl" to "¡",
        "iquest" to "¿",
        "aelig" to "æ",
        "AElig" to "Æ",
        "oelig" to "œ",
        "OElig" to "Œ",
        "oslash" to "ø",
        "Oslash" to "Ø",
        "larr" to "←",
        "rarr" to "→",
        "times" to "×",
        "divide" to "÷",
        "minus" to "−",
        "deg" to "°",
        "euro" to "€",
        "pound" to "£",
        "sect" to "§",
        "copy" to "©",
    )

/** `&auml;` is `a` with this mark, and so on. */
private val marks =
    mapOf(
        "uml" to '\u0308',
        "acute" to '\u0301',
        "grave" to '\u0300',
        "circ" to '\u0302',
        "tilde" to '\u0303',
        "ring" to '\u030A',
        "cedil" to '\u0327',
        "caron" to '\u030C',
    )

/**
 * Plain text from a stranger's HTML, however broken: lines trimmed, blank lines dropped. With [keepTables], a table row
 * is one line, and tabs separate its cells.
 */
fun cleanField(
    html: String,
    keepTables: Boolean = false,
): CardText {
    val raw = StringBuilder()
    var image: String? = null
    var isInCell = false
    var at = 0
    while (at < html.length) {
        val start = html.indexOf('<', at)
        if (start < 0) break
        raw.append(html.substring(at, start).replace(lineEnds, " "))
        if (html.startsWith("<!--", start)) {
            at = html.indexOf("-->", start + 4).let { if (it < 0) html.length else it + 3 }
            continue
        }
        val nameAt = if (html.startsWith("</", start)) start + 2 else start + 1
        val first = html.getOrNull(nameAt)
        if (first == null || !(first in 'a'..'z' || first in 'A'..'Z' || first in "!?")) {
            // "3 < 5"
            raw.append('<')
            at = start + 1
            continue
        }
        val end = tagEnd(html, start)
        if (end < 0) {
            at = start
            break
        }
        at = end + 1
        val name = html.substring(nameAt, minOf(end, nameAt + 20)).takeWhile { it.isLetterOrDigit() }.lowercase()
        when (name) {
            in lineTags -> {
                if (name in rowTags) isInCell = false
                raw.append(if (isInCell) ' ' else '\n')
            }

            in cellTags -> {
                val isStart = nameAt == start + 1
                isInCell = keepTables && isStart
                raw.append(if (isInCell) '\t' else ' ')
            }

            "img" -> {
                image = image ?: imageName(html.substring(start, end))
            }

            in hiddenTags -> {
                if (nameAt ==
                    start + 1
                ) {
                    at = html.indexOf("</$name", at, ignoreCase = true).let { if (it < 0) html.length else it }
                }
            }
        }
    }
    raw.append(html.substring(at).replace(lineEnds, " "))

    val decoded = decodeEntities(raw.toString())
    val text =
        decoded
            .replace(sound, " ")
            .replace(invisible, "")
            .lineSequence()
            .map { line -> if (keepTables && '\t' in line) tableRow(line) else line.replace(spaces, " ").trim() }
            .filter(String::isNotBlank)
            .joinToString("\n")
    return CardText(
        Normalizer.normalize(text.take(MAX_TEXT), Normalizer.Form.NFC),
        sound
            .find(decoded)
            ?.groupValues
            ?.get(1)
            ?.trim(),
        image,
    )
}

/** Every cell starts with a tab, so what comes before the first one is no cell. */
private fun tableRow(line: String): String {
    val cells = line.split('\t').map { it.replace(spaces, " ").trim() }
    return (if (cells.first().isEmpty()) cells.drop(1) else cells).joinToString("\t")
}

/** Where the tag's `>` is, not counting those in quoted attributes. Negative when there is none. */
private fun tagEnd(
    html: String,
    start: Int,
): Int {
    var quote: Char? = null
    for (at in start + 1 until minOf(html.length, start + MAX_TAG)) {
        val char = html[at]
        when {
            quote != null -> if (char == quote) quote = null
            char == '>' -> return at
            (char == '"' || char == '\'') && html[at - 1] == '=' -> quote = char
        }
    }
    return html.indexOf('>', start)
}

/** Null for a picture that isn't in the deck file. */
private fun imageName(tag: String): String? {
    val address = decodeEntities(source.find(tag)?.run { groupValues.drop(1).firstOrNull(String::isNotEmpty) } ?: return null)
    if (address.length > MAX_MEDIA_NAME || address.startsWith("data:") || "//" in address) return null
    // Anki writes "my dog.jpg" as "my%20dog.jpg". A name with a stray "%" is not encoded.
    return runCatching { URLDecoder.decode(address.replace("+", "%2B"), "UTF-8") }.getOrDefault(address)
}

private fun decodeEntities(text: String) =
    text.replace(entity) { match ->
        val (decimal, hex, name) = match.destructured
        val code = decimal.toIntOrNull() ?: hex.toIntOrNull(16)
        when {
            code == null -> entities[name] ?: marks[name.drop(1)]?.let { Normalizer.normalize("${name[0]}$it", Normalizer.Form.NFC) }
            code != 0 && Character.isValidCodePoint(code) -> String(Character.toChars(code))
            else -> null
        } ?: match.value
    }

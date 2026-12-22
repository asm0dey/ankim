package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.PastReview

/** Stands in [Gap.sentence] where the answer belongs. */
const val GAP = "[…]"

/** Something to learn, not yet in the database. */
data class DraftItem(
    /** The note's guid for a word, `guid:ord` for the other cards. Stays the same when a deck is imported again. */
    val sourceKey: String,
    val kind: ItemKind,
    /** The word in the deck's language, the whole correct sentence of a gap, or a question. Empty if that is a picture or sound. */
    val front: String,
    val back: String,
    val gap: Gap? = null,
    /** The example field as it is in the deck, HTML included. Null if it is too long to be one. */
    val example: String? = null,
    val extras: List<Extra> = emptyList(),
    /** An explanation. The cells of a table are separated by tabs. */
    val note: String? = null,
    val audio: String? = null,
    val image: String? = null,
    val histories: Map<TrackKind, DraftHistory> = emptyMap(),
)

data class DraftHistory(
    val reviews: List<PastReview>,
    val lastReviewAt: Long,
)

private const val MAX_GAP_WORDS = 3

/** Fields can repeat in a template, so this keeps a small file from growing without end. */
private const val MAX_HTML = 20_000_000

/** Anki numbers cloze gaps up to 499. */
private const val MAX_CARDS = 500

/** For all cards of a note together, in characters. Every card repeats the note's text. */
private const val MAX_NOTE_TEXT = 4_000_000

/** Deeper nested cloze gaps are left as text. Anki itself allows fewer. */
private const val MAX_CLOZE_DEPTH = 10

private val whitespace = Regex("""\s+""")
internal val blank = Regex("_{3,}")
private val clozeToken = Regex("""\{\{c(\d{1,5}(?:,\d{1,5}){0,20})::|::|\}\}""")

private val ruledLine = Regex("""<hr\b([^<>]{0,200})>""", RegexOption.IGNORE_CASE)
private val answerId = Regex("""\bid\s*=\s*["']?answer\b""", RegexOption.IGNORE_CASE)

/** Takes the place of `<hr id=answer>`, Anki's mark between the repeated question and the answer. */
private const val ANSWER_LINE = "\uE002"

/** Holds the number of a field. The character around it is no text in any language. */
private val fieldMark = Regex("\uFFFE(\\d+)\uFFFE")

/** By name, what to put into a template to find out with [markedFields] what it shows. */
internal fun fieldMarks(fields: List<String>): Map<String, String> =
    fields.withIndex().associate { (at, name) -> name to "\uFFFE$at\uFFFE" }

/** The numbers of the fields in a cleaned [text], in order. Cleaning drops whatever isn't visible: comments, scripts and attributes. */
internal fun markedFields(text: String): List<Int> =
    fieldMark
        .findAll(text)
        .map { it.groupValues[1].toInt() }
        .distinct()
        .toList()

/** The words, gap cards and plain cards of [note]. Empty if there is nothing to ask, or far too much. */
fun mapNote(
    note: AnkiNote,
    type: AnkiNoteType,
    mapping: NoteMapping,
): List<DraftItem> {
    val fields = type.fields.zip(note.fields).toMap()
    val cards = note.cards.distinctBy { it.ord }
    if (cards.size > MAX_CARDS) return emptyList()
    val filled = fields.filterValues { cleanField(it) != CardText("", null, null) }.keys
    if (type.isCloze) return cards.asSequence().mapNotNull { clozeCard(note, it, type, mapping, fields, filled) }.upToLimit()

    val templates = type.templates.associateBy { it.ord }
    val faces = cards.mapNotNull { card -> templates[card.ord]?.let { CardFaces(card, it, note, type, mapping, fields, filled) } }
    if (!mapping.isWords || mapping.meaningField == null || faces.any { it.gapCard() != null }) {
        return faces.asSequence().mapNotNull { it.gapCard() ?: it.plainCard() }.upToLimit()
    }

    val word = word(note, fields, mapping) ?: return emptyList()
    val wordCards = mutableMapOf<TrackKind, CardFaces>()
    val others = faces.filter { face -> face.wordTrack()?.let { wordCards.putIfAbsent(it, face) == null } != true }
    val histories = wordCards.flatMap { (track, face) -> face.card.histories(track).toList() }.toMap()
    val plain = others.asSequence().filterNot { it.repeats(word) }.mapNotNull { it.plainCard() }
    return (sequenceOf(word.copy(histories = histories)) + plain).upToLimit()
}

/** All or nothing: half a note would look like a complete one. */
private fun Sequence<DraftItem>.upToLimit(): List<DraftItem> {
    var length = 0
    return buildList {
        for (item in this@upToLimit) {
            length += item.front.length + item.back.length + (item.note?.length ?: 0)
            length += item.gap?.run { sentence.length + answer.length + (meaning?.length ?: 0) } ?: 0
            if (length > MAX_NOTE_TEXT) return emptyList()
            add(item)
        }
    }
}

private fun AnkiCard.histories(track: TrackKind) =
    if (lastReviewAt == null || history.isEmpty()) emptyMap() else mapOf(track to DraftHistory(history, lastReviewAt))

private fun word(
    note: AnkiNote,
    fields: Map<String, String>,
    mapping: NoteMapping,
): DraftItem? {
    fun clean(name: String?) = cleanField(fields[name].orEmpty())
    val wordSide = clean(mapping.wordField)
    val meaningSide = clean(mapping.meaningField)
    if (wordSide.text.isEmpty() || meaningSide.text.isEmpty()) return null

    val values = mapping.extraFields.map { it to clean(it.name).text }.filter { (_, value) -> value.isNotEmpty() }
    val before = values.find { (field) -> field.beforeWord }?.second.orEmpty()
    val isThere = before.isEmpty() || wordSide.text.startsWith("$before ", ignoreCase = true)
    return DraftItem(
        sourceKey = note.guid,
        kind = ItemKind.WORD,
        front = if (isThere) wordSide.text else "$before ${wordSide.text}",
        back = meaningSide.text,
        example = fields[mapping.exampleField]?.takeIf { it.isNotBlank() && it.length <= MAX_TEXT },
        extras =
            values
                .filter { (field, value) -> if (field.options.isEmpty()) value.length <= MAX_ASKED else value in field.options }
                .filter { (field, value) -> value !in field.ignored }
                .map { (field, value) -> Extra(field.name, value, field.options) },
        note = fields.note(mapping.noteField),
        audio = clean(mapping.audioField).audio ?: wordSide.audio,
        image = clean(mapping.imageField).image ?: wordSide.image ?: meaningSide.image,
    )
}

private fun Map<String, String>.note(field: String?) = cleanField(get(field).orEmpty(), keepTables = true).text.ifEmpty { null }

/** Both sides of a card, as Anki would show them. */
private class CardFaces(
    val card: AnkiCard,
    private val template: AnkiTemplate,
    note: AnkiNote,
    private val type: AnkiNoteType,
    private val mapping: NoteMapping,
    private val fields: Map<String, String>,
    /** The fields with any content. */
    private val filled: Set<String>,
) {
    val key = "${note.guid}:${card.ord}"
    private val front = cleanField(question(fields::get))
    private val note = fields.note(mapping.noteField)

    private fun question(field: (String) -> String?) =
        render(template.question, filled) { filters, name -> if ("type" in filters) null else field(name) }

    private fun answer(
        frontSide: String,
        template: String = markAnswerLine(this.template.answer),
        field: (String) -> String? = fields::get,
    ) = render(template, filled) { _, name -> if (name == "FrontSide") frontSide else field(name) }

    private val marks by lazy { fieldMarks(type.fields) }
    private val asked by lazy { shown(question(marks::get)) }

    /** Without the fields that are there only as a part of the repeated question. */
    private val answered by lazy { shown(answer("", template.answer, marks::get)) }

    private fun shown(html: String) = markedFields(cleanField(html).text).map(type.fields::get).toSet()

    /** Which direction of the word this card asks for, null for neither. */
    fun wordTrack(): TrackKind? =
        when {
            (mapping.wordField in asked || mapping.audioField in asked) && isAnswer(mapping.meaningField) -> TrackKind.UNDERSTAND
            mapping.meaningField in asked && isAnswer(mapping.wordField) -> TrackKind.RECALL
            else -> null
        }

    private fun isAnswer(field: String?) = field !in asked && field in answered

    /** The fields with text that only the answer has. */
    private fun added() = (answered - asked).filter { cleanField(fields[it].orEmpty()).text.isNotEmpty() }

    /** Whether it shows both sides of [word], its answer adds nothing that [word] doesn't have, and there is no history to lose. */
    fun repeats(word: DraftItem): Boolean {
        if (mapping.wordField !in asked || mapping.meaningField !in asked || card.histories(TrackKind.PLAIN).isNotEmpty()) return false
        val extras = word.extras.map { it.name }
        val added = added()
        val isKnown =
            added.all { name ->
                name in extras || name == mapping.noteField ||
                    mapping.extraFields.any { it.name == name && cleanField(fields[name].orEmpty()).text in it.ignored }
            }
        // The whole answer also has media that the template puts into an attribute.
        val media = (answered - asked).map { cleanField(fields[it].orEmpty()) } + cleanField(answer(""))
        val hasNewSound = media.any { it.audio !in listOf(null, word.audio, front.audio) }
        val hasNewImage = media.any { it.image !in listOf(null, word.image, front.image) }
        // Beside an extra, a recording only reads the same aloud.
        return isKnown && !hasNewImage && (!hasNewSound || added.any { it in extras })
    }

    fun gapCard(): DraftItem? {
        if (blank !in front.text) return null
        val (answer, note) = answerAndNote("")
        return blankCard(key, front.text, answer.text, front.audio ?: answer.audio)
            ?.copy(note = note, image = front.image ?: answer.image, histories = card.histories(TrackKind.GAP))
    }

    /** The answer without the explanation, which stands alone, unless it is the answer. */
    private fun answerAndNote(frontSide: String): Pair<CardText, String?> {
        val whole = cleanField(answer(frontSide))
        if (note == null || mapping.noteField !in answered) return whole to note
        if (added().all { it == mapping.noteField }) return whole to null
        val rest = cleanField(answer(frontSide) { if (it == mapping.noteField) null else fields[it] }).text
        return if (rest.isEmpty()) whole to null else whole.copy(text = rest) to note
    }

    /** Null when a side has nothing to show or play. */
    fun plainCard(): DraftItem? {
        val (back, note) = answerAndNote(question(fields::get))
        if (front == CardText("", null, null) || back == CardText("", null, null)) return null
        return DraftItem(
            sourceKey = key,
            kind = ItemKind.PLAIN,
            front = front.text,
            back = back.text,
            note = note,
            audio = front.audio ?: back.audio,
            image = front.image ?: back.image,
            histories = card.histories(TrackKind.PLAIN),
        )
    }
}

/** Only the template's own line counts: one inside a field is part of the text. */
private fun markAnswerLine(template: String) =
    template.replace(ruledLine) { if (answerId in it.groupValues[1]) "{{$ANSWER_LINE}}" else it.value }

/** A gap card from a question with one blank such as `___`, null if it isn't one. */
internal fun blankCard(
    key: String,
    question: String,
    answer: String,
    audio: String? = null,
): DraftItem? = if (blank in question) gapCard(key, question.replace(blank, GAP), answer, audio = audio) else null

/** Null when there isn't exactly one gap, or the answer is too long to type. */
internal fun gapCard(
    key: String,
    sentence: String,
    answer: String,
    hint: String? = null,
    meaning: String? = null,
    audio: String? = null,
): DraftItem? {
    if (answer.isBlank() || answer.split(whitespace).size > MAX_GAP_WORDS || sentence.split(GAP).size != 2) return null
    return DraftItem(
        sourceKey = key,
        kind = ItemKind.GAP,
        front = sentence.replace(GAP, answer),
        back = answer,
        gap = Gap(sentence, answer, hint, meaning, audio),
        audio = audio,
    )
}

internal class ClozeText(
    val html: String,
    /** Of the hidden gaps, with their hints. */
    val answers: List<Pair<String, String>>,
)

/** Hides the gaps with this [number] and fills in the others. All are filled in when it is null. */
internal fun cloze(
    html: String,
    number: Int?,
): ClozeText {
    class Open(
        val opening: String,
        val isHidden: Boolean,
    ) {
        val content = StringBuilder()
        var hintAt: Int? = null
    }

    val answers = mutableListOf<Pair<String, String>>()
    val open = ArrayDeque(listOf(Open("", false)))
    var at = 0
    for (token in clozeToken.findAll(html)) {
        val content = open.last().content.append(html, at, token.range.first)
        at = token.range.last + 1
        val numbers = token.groupValues[1]
        when {
            numbers.isNotEmpty() && open.size <= MAX_CLOZE_DEPTH -> {
                open += Open(token.value, numbers.split(',').any { it.toInt() == number })
            }

            token.value == "::" && open.size > 1 && open.last().hintAt == null -> {
                open.last().hintAt = content.length
            }

            token.value == "}}" && open.size > 1 -> {
                val gap = open.removeLast()
                val answer = content.substring(0, gap.hintAt ?: content.length)
                if (gap.isHidden) answers += answer to content.substring(answer.length)
                open.last().content.append(if (gap.isHidden) hidden(answer) else answer)
            }

            else -> {
                content.append(token.value)
            }
        }
    }
    open.last().content.append(html, at, html.length)
    return ClozeText(open.joinToString("") { it.opening + it.content }, answers)
}

/** The marker, between the spaces and line breaks that [answer] starts and ends with. */
private fun hidden(answer: String): String {
    val shown = cleanField("x${answer}x").text.drop(1).dropLast(1)
    val around = shown.takeWhile(Char::isWhitespace) + GAP + shown.takeLastWhile(Char::isWhitespace)
    return around.replace("\n", "<br>")
}

private fun clozeCard(
    note: AnkiNote,
    card: AnkiCard,
    type: AnkiNoteType,
    mapping: NoteMapping,
    fields: Map<String, String>,
    filled: Set<String>,
): DraftItem? {
    val template = type.templates.firstOrNull() ?: return null
    val key = "${note.guid}:${card.ord}"
    val answers = mutableListOf<Pair<String, String>>()

    val asked = mutableSetOf<String>()
    val clozes = mutableSetOf<String>()

    fun question(number: Int?) =
        cleanField(
            render(template.question, filled) { filters, name ->
                if ("cloze" in filters) clozes += name
                when {
                    "type" in filters -> null

                    "cloze" in filters -> fields[name]?.let { cloze(it, number) }?.also { answers += it.answers }?.html

                    // Shown beside the sentence, not as a part of it.
                    name == mapping.meaningField -> null

                    else -> fields[name].also { asked += name }
                }
            },
        )

    val sentence = question(card.ord + 1)
    if (answers.isEmpty()) return null
    val answered = linkedSetOf<String>()
    val rest =
        cleanField(
            render(template.answer, filled) { filters, name ->
                if ("cloze" in filters) clozes += name
                if ("cloze" in filters || name == "FrontSide") null else fields[name].also { answered += name }
            },
        )
    val audio = sentence.audio ?: rest.audio
    val (answer, hint) = answers.singleOrNull() ?: ("" to "")
    val meaning = cleanField(fields[mapping.meaningField].orEmpty()).text
    val gap =
        gapCard(key, sentence.text, cleanField(answer).text, cleanField(hint).text.ifEmpty { null }, meaning.ifEmpty { null }, audio)
    val item =
        gap ?: DraftItem(
            sourceKey = key,
            kind = ItemKind.PLAIN,
            front = sentence.text,
            back = listOf(question(null).text, meaning).filter(String::isNotEmpty).joinToString("\n"),
            audio = audio,
        )
    val track = if (gap == null) TrackKind.PLAIN else TrackKind.GAP
    // Everything else on the answer. A mapping without a note wants none of it.
    val noteFields = mapping.noteField?.let { note -> (answered - asked + note - clozes).filter { it != mapping.meaningField } }.orEmpty()
    val notes = noteFields.mapNotNull { fields.note(it) }.joinToString("\n").take(MAX_TEXT)
    return item.copy(note = notes.ifEmpty { null }, image = sentence.image ?: rest.image, histories = card.histories(track))
}

/** Fills in an Anki template, from the last [ANSWER_LINE] on if it has any. [field] gets the filters and the name of `{{filter:Name}}`; [filled] fields open `{{#Name}}`. */
internal fun render(
    template: String,
    filled: Set<String>,
    field: (List<String>, String) -> String?,
): String {
    val html = StringBuilder()
    val sections = ArrayDeque<Boolean>()
    var hidden = 0
    var at = 0
    while (html.length < MAX_HTML) {
        val start = template.indexOf("{{", at)
        val end = if (start < 0) -1 else template.indexOf("}}", start)
        if (hidden == 0) html.append(template, at, if (end < 0) template.length else start)
        if (end < 0) break
        at = end + 2
        val tag = template.substring(start + 2, end).trim()
        val name = tag.drop(1).trim()
        when (tag.firstOrNull()) {
            '#', '^' -> {
                val isShown = (name in filled) == (tag[0] == '#')
                sections += isShown
                if (!isShown) hidden++
            }

            '/' -> {
                if (sections.removeLastOrNull() == false) hidden--
            }

            ANSWER_LINE.single() -> {
                if (hidden == 0) html.clear()
            }

            else -> {
                val parts = tag.split(':').map(String::trim)
                if (hidden == 0) html.append(field(parts.dropLast(1), parts.last()).orEmpty())
            }
        }
    }
    return html.toString()
}

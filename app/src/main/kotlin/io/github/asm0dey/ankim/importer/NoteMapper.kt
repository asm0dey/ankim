package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Gender
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.dictionary.parseGermanWord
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
    /** The example field as it is in the deck, HTML included. */
    val example: String? = null,
    /** The gender the deck gives. Null for words that exist only in the plural. */
    val article: Gender? = null,
    val pluralOnly: Boolean = false,
    /** Empty when the deck says there is none, null when it says nothing. */
    val plurals: List<String>? = null,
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

/** Deeper nested cloze gaps are left as text. Anki itself allows fewer. */
private const val MAX_CLOZE_DEPTH = 10

// Characters without a meaning of their own, which no deck contains.
private const val WORD_MARK = "\uE000"
private const val MEANING_MARK = "\uE001"

private val whitespace = Regex("""\s+""")
private val blank = Regex("_{3,}")
private val clozeToken = Regex("""\{\{c(\d{1,5}(?:,\d{1,5}){0,20})::|::|\}\}""")

/** Anki's own mark between the repeated question and the answer. */
private val answerLine = Regex("""<hr\b[^>]*\bid\s*=\s*["']?answer\b[^>]*>""", RegexOption.IGNORE_CASE)

private val separablePrefix = Regex("""(?<=\p{L})\|-?(?=\p{L})""")

/** "denken an +Akk" */
private val governedCase = Regex("""\s*\+\s?(?:Dat(?:iv)?|Akk(?:usativ)?|Gen(?:itiv)?)\b\.?""", RegexOption.IGNORE_CASE)
private val lastWord = Regex("""\s\S+$""")

private val noPlural = Regex("""^(?:keine?|ohne|no|none|(?:nur )?(?:sg|sing|singular))\b""", RegexOption.IGNORE_CASE)
private val onlyPlural = Regex("""^(?:nur|only) pl|^plural only|^pluralwort""", RegexOption.IGNORE_CASE)
private val inBrackets = Regex("""\([^()]*\)""")
private val pluralSeparators = Regex("[,;/\n]")
private val leadingDie = Regex("^die ", RegexOption.IGNORE_CASE)
private val germanNoun = Regex("""\p{Lu}[\p{L}\p{M}'’ -]+""")

/** The words, gap cards and plain cards of [note]. Empty if there is nothing to ask. */
fun mapNote(
    note: AnkiNote,
    type: AnkiNoteType,
    mapping: NoteMapping,
): List<DraftItem> {
    val fields = type.fields.zip(note.fields).toMap()
    val cards = note.cards.distinctBy { it.ord }
    val filled = fields.filterValues { cleanField(it) != CardText("", null, null) }.keys
    if (type.isCloze) return cards.mapNotNull { clozeCard(note, it, type, fields, filled) }

    val templates = type.templates.associateBy { it.ord }
    val faces = cards.mapNotNull { card -> templates[card.ord]?.let { CardFaces(card, it, note, fields, filled) } }
    val gaps = faces.mapNotNull { it.gapCard() }
    if (!mapping.isWords || gaps.isNotEmpty()) {
        val gapKeys = gaps.map { it.sourceKey }.toSet()
        return gaps + faces.filter { it.key !in gapKeys }.mapNotNull { it.plainCard() }
    }

    val word = word(note, fields, mapping) ?: return emptyList()
    val wordCards = mutableMapOf<TrackKind, CardFaces>()
    val others = faces.filter { face -> face.wordTrack(mapping)?.let { wordCards.putIfAbsent(it, face) == null } != true }
    val histories = wordCards.flatMap { (track, face) -> face.card.histories(track).toList() }.toMap()
    return listOf(word.copy(histories = histories)) + others.mapNotNull { it.plainCard() }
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

    val (headword, grammar) = headword(wordSide.text)
    val articleText = clean(mapping.articleField).text
    val front = if (articleText.isEmpty() || headword.startsWith("$articleText ", ignoreCase = true)) headword else "$articleText $headword"
    val fieldGender = Gender.entries.find { it.article == articleText.lowercase() }
    // "das heißt" has an article field too, but no gender.
    val gender = fieldGender?.takeIf { front.drop(it.article.length + 1).first().isUpperCase() } ?: parseGermanWord(front).article

    val pluralText = clean(mapping.pluralField).text
    val plurals = plurals(pluralText)
    val pluralOnly =
        onlyPlural.containsMatchIn(pluralText) || (gender == Gender.F && plurals?.singleOrNull() == front.replace(leadingDie, ""))
    return DraftItem(
        sourceKey = note.guid,
        kind = ItemKind.WORD,
        front = front,
        back = if (grammar.isEmpty()) meaningSide.text else "${meaningSide.text} ($grammar)",
        example = fields[mapping.exampleField]?.ifBlank { null },
        article = gender.takeUnless { pluralOnly },
        pluralOnly = pluralOnly,
        plurals = if (pluralOnly) emptyList() else plurals,
        audio = clean(mapping.audioField).audio ?: wordSide.audio,
        image = clean(mapping.imageField).image ?: wordSide.image ?: meaningSide.image,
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
    val word = if (cases.size == 1) joined.replace(governedCase, "") else beforeFirst.replace(lastWord, "")
    if (word.isBlank()) return joined to ""
    val grammar = if (cases.size == 1) cases.single().value else joined.drop(word.length)
    return word to grammar.trim()
}

/** Null when the text gives no whole plural: endings such as "-e" are left to the dictionary. */
private fun plurals(text: String): List<String>? {
    if (noPlural.containsMatchIn(text)) return emptyList()
    return text
        .replace(inBrackets, " ")
        .split(pluralSeparators)
        .map { it.trim().replace(leadingDie, "") }
        .filter(germanNoun::matches)
        .distinct()
        .ifEmpty { null }
}

/** Both sides of a card, as Anki would show them. */
private class CardFaces(
    val card: AnkiCard,
    private val template: AnkiTemplate,
    note: AnkiNote,
    private val fields: Map<String, String>,
    /** The fields with any content. */
    private val filled: Set<String>,
) {
    val key = "${note.guid}:${card.ord}"
    private val question = question { fields[it] }
    private val front = cleanField(question)

    private fun question(field: (String) -> String?) =
        render(template.question, filled) { filters, name -> if ("type" in filters) null else field(name) }

    private fun answer(
        frontSide: String,
        field: (String) -> String?,
    ) = render(template.answer, filled) { _, name -> if (name == "FrontSide") frontSide else field(name) }

    /** Which direction of the word this card asks for, null for neither. */
    fun wordTrack(mapping: NoteMapping): TrackKind? {
        // Cleaning drops whatever isn't visible: comments, scripts and attributes.
        val mark = { name: String ->
            when (name) {
                mapping.wordField -> WORD_MARK
                mapping.meaningField -> MEANING_MARK
                else -> null
            }
        }
        val asked = cleanField(question(mark)).text
        val answered = cleanField(answer("", mark)).text
        return when {
            WORD_MARK in asked && MEANING_MARK !in asked && MEANING_MARK in answered -> TrackKind.UNDERSTAND
            MEANING_MARK in asked && WORD_MARK !in asked && WORD_MARK in answered -> TrackKind.RECALL
            else -> null
        }
    }

    fun gapCard(): DraftItem? {
        if (blank !in front.text) return null
        val answer = cleanField(answer("", fields::get).afterAnswerLine())
        return blankCard(key, front.text, answer.text, front.audio ?: answer.audio)
            ?.copy(image = front.image ?: answer.image, histories = card.histories(TrackKind.GAP))
    }

    /** Null when a side has nothing to show or play. */
    fun plainCard(): DraftItem? {
        val back = cleanField(answer(question, fields::get).afterAnswerLine())
        if (front == CardText("", null, null) || back == CardText("", null, null)) return null
        return DraftItem(
            sourceKey = key,
            kind = ItemKind.PLAIN,
            front = front.text,
            back = back.text,
            audio = front.audio ?: back.audio,
            image = front.image ?: back.image,
            histories = card.histories(TrackKind.PLAIN),
        )
    }
}

private fun String.afterAnswerLine() = answerLine.findAll(this).lastOrNull()?.let { substring(it.range.last + 1) } ?: this

/** A gap card from a question with one blank such as `___`, null if it isn't one. */
internal fun blankCard(
    key: String,
    question: String,
    answer: String,
    audio: String? = null,
): DraftItem? = gapCard(key, question.replace(blank, GAP), answer, audio = audio)

/** Null when there isn't exactly one gap, or the answer is too long to type. */
internal fun gapCard(
    key: String,
    sentence: String,
    answer: String,
    hint: String? = null,
    note: String? = null,
    audio: String? = null,
): DraftItem? {
    if (answer.isBlank() || answer.split(whitespace).size > MAX_GAP_WORDS || sentence.split(GAP).size != 2) return null
    return DraftItem(
        sourceKey = key,
        kind = ItemKind.GAP,
        front = sentence.replace(GAP, answer),
        back = answer,
        gap = Gap(sentence, answer, hint, meaning = null, note, audio),
        audio = audio,
    )
}

private class ClozeText(
    val html: String,
    /** Of the hidden gaps, with their hints. */
    val answers: List<Pair<String, String>>,
)

/** Hides the gaps with this [number] and fills in the others. All are filled in when it is null. */
private fun cloze(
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
                open.last().content.append(if (gap.isHidden) GAP else answer)
            }

            else -> {
                content.append(token.value)
            }
        }
    }
    open.last().content.append(html, at, html.length)
    return ClozeText(open.joinToString("") { it.opening + it.content }, answers)
}

private fun clozeCard(
    note: AnkiNote,
    card: AnkiCard,
    type: AnkiNoteType,
    fields: Map<String, String>,
    filled: Set<String>,
): DraftItem? {
    val template = type.templates.firstOrNull() ?: return null
    val key = "${note.guid}:${card.ord}"
    val answers = mutableListOf<Pair<String, String>>()

    fun question(number: Int?) =
        cleanField(
            render(template.question, filled) { filters, name ->
                when {
                    "type" in filters -> null
                    "cloze" in filters -> fields[name]?.let { cloze(it, number) }?.also { answers += it.answers }?.html
                    else -> fields[name]
                }
            },
        )

    val sentence = question(card.ord + 1)
    if (answers.isEmpty()) return null
    val note =
        cleanField(
            render(template.answer, filled) { filters, name -> if ("cloze" in filters || name == "FrontSide") null else fields[name] },
        )
    val audio = sentence.audio ?: note.audio
    val (answer, hint) = answers.singleOrNull() ?: ("" to "")
    val gap =
        gapCard(key, sentence.text, cleanField(answer).text, cleanField(hint).text.ifEmpty { null }, note.text.ifEmpty { null }, audio)
    val item =
        gap ?: DraftItem(
            sourceKey = key,
            kind = ItemKind.PLAIN,
            front = sentence.text,
            back = listOf(question(null).text, note.text).filter(String::isNotEmpty).joinToString("\n"),
            audio = audio,
        )
    val track = if (gap == null) TrackKind.PLAIN else TrackKind.GAP
    return item.copy(image = sentence.image ?: note.image, histories = card.histories(track))
}

/** Fills in an Anki template. [field] gets the filters and the name of `{{filter:Name}}`; [filled] fields open `{{#Name}}`. */
private fun render(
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

            else -> {
                val parts = tag.split(':').map(String::trim)
                if (hidden == 0) html.append(field(parts.dropLast(1), parts.last()).orEmpty())
            }
        }
    }
    return html.toString()
}

private enum class Role(
    names: String,
) {
    // In this order: "Beispiel Audio" is a recording, "Example Translation" belongs to the example.
    AUDIO("audio|sound|aussprache|pronunciation"),
    IMAGE("image|picture|photo|foto|^bild|bild$"),
    EXAMPLE("example|beispiel|sentence|satz"),
    PLURAL("plural|mehrzahl"),
    ARTICLE("article|artikel"),
    MEANING("meaning|bedeutung|translation|übersetzung|uebersetzung|definition"),
    NONE("wordtype|wordclass|wortart"),
    WORD("word|(?<!ant)wort|vokabel|vocab|german|deutsch"),
    ;

    val names = Regex(names)
}

private fun role(fieldName: String): Role? {
    val name = fieldName.lowercase().filter(Char::isLetter)
    return Role.entries.find { it.names.containsMatchIn(name) }
}

private const val MAX_WORDS = 4
private val shownArticle = Regex("""\p{L}{2,4}|\p{L}['’]""")
private val articles = Gender.entries.map { it.article }
private val germanArticle = Regex("""\b(?:[Dd]er|[Dd]ie|[Dd]as) \p{Lu}|^(?:der|die|das)$""")
private val germanLetter = Regex("[äöüÄÖÜß]")

private fun hasLetter(text: String) = text.any(Char::isLetter)

private fun looksLikeWord(text: String) = hasLetter(text) && text.split(whitespace).size <= MAX_WORDS && blank !in text

private fun <T> Collection<T>.mostly(test: (T) -> Boolean) = count(test) * 2 > size

/** Goes by the names of the fields first, in German and English, and by what [samples] of the type contain second. */
fun guessMapping(
    type: AnkiNoteType,
    samples: List<AnkiNote>,
): NoteMapping {
    val texts = type.fields.withIndex().associate { (at, name) -> name to samples.map { cleanField(it.fields.getOrElse(at) { "" }) } }
    val roles = type.fields.associateWith(::role)

    fun named(role: Role) = type.fields.filter { roles[it] == role }

    fun written(name: String) = texts.getValue(name).map { it.text }.filter(String::isNotEmpty)

    fun hasArticles(name: String) = written(name).mostly { it.lowercase() in articles }

    val media =
        type.fields.filter { name ->
            texts.getValue(name).let { all ->
                all.any { it.audio ?: it.image != null } &&
                    written(name).isEmpty()
            }
        }
    val unnamed = type.fields.filter { roles[it] == null && it !in media }
    // Two fields are a question and an answer, even if the question is about articles.
    val article =
        named(Role.ARTICLE).find { name -> written(name).all(shownArticle::matches) }
            ?: unnamed.takeIf { it.size > 2 }?.find(::hasArticles)

    val rest = (unnamed - setOfNotNull(article)).ifEmpty { type.fields }
    val word =
        named(Role.WORD).firstOrNull()
            ?: (rest - named(Role.MEANING).toSet()).ifEmpty { rest }.maxByOrNull { name ->
                written(name).count { looksLikeWord(it) && (germanArticle in it || germanLetter in it) }
            }
            ?: ""
    val meaning = named(Role.MEANING).firstOrNull() ?: rest.find { it != word } ?: type.fields.find { it != word } ?: word

    val taken = setOf(word, meaning)
    val pairs = texts[word].orEmpty().zip(texts[meaning].orEmpty())
    return NoteMapping(
        noteTypeKey = type.id.toString(),
        isWords = !type.isCloze && word != meaning && pairs.mostly { (a, b) -> looksLikeWord(a.text) && hasLetter(b.text) },
        wordField = word,
        meaningField = meaning,
        articleField = article,
        pluralField = named(Role.PLURAL).firstOrNull(),
        exampleField = named(Role.EXAMPLE).firstOrNull(),
        audioField =
            named(Role.AUDIO).run { find { Role.EXAMPLE.names !in it.lowercase() } }
                ?: (media - taken).find { name -> roles[name] == null && texts.getValue(name).any { it.audio != null } },
        imageField =
            named(Role.IMAGE).firstOrNull()
                ?: (media - taken).find { name -> roles[name] == null && texts.getValue(name).any { it.image != null } },
    )
}

/** "de" when German articles and umlauts say so. Null means no guess, not "no language". */
fun guessLanguage(samples: List<AnkiNote>): String? {
    val notes = samples.map { note -> note.fields.map { cleanField(it).text } }
    val withArticle = notes.count { fields -> fields.any(germanArticle::containsMatchIn) }
    val withLetter = notes.count { fields -> fields.any(germanLetter::containsMatchIn) }
    // Umlauts alone could be Swedish or Turkish.
    return if (withArticle * 10 > notes.size && (withArticle + withLetter) * 4 > notes.size) "de" else null
}

package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.AnkimDao
import io.github.asm0dey.ankim.data.NoteMapping
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale

private const val SAMPLES = 3

/** So many texts tell a language, even when each is a single word. */
private const val LANGUAGE_TEXTS = 40
private const val MAX_TYPES = 100

/** What the user has to say about the notes of one type. */
class TypeQuestion(
    val type: AnkiNoteType,
    val guess: NoteMapping,
    /** What the user said about this type before, if that still can be. */
    val saved: NoteMapping?,
    val samples: List<AnkiNote>,
    /**
     * Whether its cards are practised as words, if that can't be changed any more: they are in the app already, and would all
     * be added a second time.
     */
    val fixed: Boolean?,
    val wordLanguage: String?,
    val meaningLanguage: String?,
    /** Which of the chosen decks have such notes. */
    val decks: Set<Int>,
)

/** [known] needs no question. [languages] are guesses, one for each chosen deck. */
class Survey(
    val known: List<NoteMapping>,
    val questions: List<TypeQuestion>,
    val languages: List<String?>,
)

/**
 * Looks at all notes of the chosen [decks], by name with the ids of their decks in the file. [detect] tells the language of a
 * text, if the phone can.
 */
suspend fun survey(
    pkg: AnkiPackage,
    decks: List<Pair<String, Set<Long>>>,
    dao: AnkimDao,
    detect: (String) -> String?,
    onProgress: (Float) -> Unit,
): Survey =
    withContext(Dispatchers.IO) {
        val caller = currentCoroutineContext()
        val ids = decks.flatMapTo(HashSet()) { it.second }
        val total =
            pkg.decks
                .filter { it.id in ids }
                .sumOf { it.noteCount.toLong() }
                .coerceAtLeast(1)
        var passes = 1
        var seen = 0L

        fun notes() =
            pkg.notes(ids) { caller.ensureActive() }.onEach {
                caller.ensureActive()
                if (++seen % 100 == 0L) onProgress((seen.toFloat() / (total * passes)).coerceAtMost(1f))
            }

        val deckOf = HashMap<Long, Int>()
        decks.forEachIndexed { number, (_, own) -> for (id in own) deckOf.putIfAbsent(id, number) }
        val keys = dao.itemKeys().mapTo(HashSet()) { it.sourceKey }
        dao.mergedNotes().mapTo(keys) { it.sourceKey }

        val found = LinkedHashMap<Long, Found>()
        for (note in notes()) {
            val type = found.getOrPut(note.noteTypeId, ::Found)
            if (found.size > MAX_TYPES) throw BadDeckFile(TOO_LARGE)
            type.add(note, deckOf.getValue(note.cards.first().deckId))
            if (note.guid in keys) {
                type.hasWords = true
            } else if (note.cards.any { "${note.guid}:${it.ord}" in keys }) {
                type.hasCards = true
            }
        }

        val saved = dao.mappings().associateBy { it.noteTypeKey }
        val types = pkg.noteTypes.associateBy { it.id }
        val known = mutableListOf<NoteMapping>()
        val questions = mutableListOf<TypeQuestion>()
        val languages = HashMap<Long, String?>()
        val used = dao.typesInUse().toSet()

        // Words that also have cards of other kinds are words.
        fun Found.isWords(id: Long) =
            when {
                hasWords -> true
                hasCards -> false
                "$id" in used -> saved["$id"]?.isWords
                else -> null
            }

        // Cards that are here must stay what they are. Without any, an earlier choice may have been a mistake.
        val open =
            found
                .filter { (id, facts) ->
                    val isWords = facts.isWords(id)
                    isWords == null || saved["$id"]?.let { it.isWords == isWords && it.fits(types.getValue(id)) } != true
                }.keys
        passes += open.size
        for ((id, facts) in found) {
            val type = types.getValue(id)
            val old = saved["$id"]
            if (id !in open && old != null) {
                known += old
                languages[id] = detect(facts.samples.texts(type, old.wordField))
                continue
            }
            val some = mutableListOf<AnkiNote>()
            val guess =
                guessMapping(
                    type,
                    notes().onEach {
                        if (it.noteTypeId == id && some.size < LANGUAGE_TEXTS &&
                            it.isShort()
                        ) {
                            some += it
                        }
                    },
                )
            val earlier = old?.takeIf { it.fits(type) }
            val wordLanguage = detect(some.texts(type, (earlier ?: guess).wordField))
            languages[id] = wordLanguage
            if (type.isCloze) {
                known += guess
                continue
            }
            val meaningLanguage = guess.meaningField?.let { detect(some.texts(type, it)) }
            questions +=
                TypeQuestion(type, guess, earlier, facts.samples, facts.isWords(id), wordLanguage, meaningLanguage, facts.decks.keys)
        }
        val old = dao.decks().associateBy { it.name }
        Survey(
            known,
            questions,
            decks.mapIndexed { number, (name, _) ->
                val deck = old[name]
                if (deck != null) deck.language else languages[found.maxByOrNull { it.value.decks[number] ?: 0 }?.key]
            },
        )
    }

/** What is known of a note type after all notes were seen once. */
private class Found {
    val samples = mutableListOf<AnkiNote>()

    /** How many notes each chosen deck has. */
    val decks = HashMap<Int, Int>()
    var hasWords = false
    var hasCards = false

    fun add(
        note: AnkiNote,
        deck: Int,
    ) {
        decks.merge(deck, 1, Int::plus)
        if (samples.size < SAMPLES && note.isShort()) samples += note
    }
}

/** Short enough to be shown, and to be held in memory. */
private fun AnkiNote.isShort() = fields.sumOf { it.length } <= MAX_TEXT

/** A type can have got other fields since. */
private fun NoteMapping.fits(type: AnkiNoteType) = !isWords || (wordField in type.fields && meaningField in type.fields)

private fun List<AnkiNote>.texts(
    type: AnkiNoteType,
    field: String,
): String {
    val at = type.fields.indexOf(field)
    return if (at < 0) "" else joinToString("\n") { cleanField(it.fields[at]).text }
}

/** This guess with other sides. What was guessed only because of the old ones goes. */
fun NoteMapping.withSides(
    word: String,
    meaning: String?,
): NoteMapping =
    copy(
        wordField = word,
        meaningField = meaning,
        extraFields =
            extraFields.filter { it.name != word && it.name != meaning }.map { if (word == wordField) it else it.copy(beforeWord = false) },
        exampleField = exampleField.takeIf { it != word && it != meaning },
    )

/** Whether the guess has the sides the wrong way round, now that it is known which [language] the deck teaches. */
fun TypeQuestion.isTurned(language: String?): Boolean =
    guess.isWords && language != null && isSameLanguage(meaningLanguage, language) && !isSameLanguage(wordLanguage, language)

internal fun isSameLanguage(
    one: String?,
    other: String,
) = one != null && Locale.forLanguageTag(one).language == Locale.forLanguageTag(other).language

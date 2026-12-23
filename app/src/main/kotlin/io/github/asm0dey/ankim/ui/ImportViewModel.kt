package io.github.asm0dey.ankim.ui

import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.asm0dey.ankim.data.AnkimDao
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.importer.BadDeckFile
import io.github.asm0dey.ankim.importer.DeckChoice
import io.github.asm0dey.ankim.importer.DeckFile
import io.github.asm0dey.ankim.importer.DeckFiles
import io.github.asm0dey.ankim.importer.DeckNode
import io.github.asm0dey.ankim.importer.ImportJob
import io.github.asm0dey.ankim.importer.ImportPlan
import io.github.asm0dey.ankim.importer.ImportState
import io.github.asm0dey.ankim.importer.NotEnoughSpace
import io.github.asm0dey.ankim.importer.TypeQuestion
import io.github.asm0dey.ankim.importer.deckTree
import io.github.asm0dey.ankim.importer.isSameLanguage
import io.github.asm0dey.ankim.importer.isTurned
import io.github.asm0dey.ankim.importer.leads
import io.github.asm0dey.ankim.importer.parseMarkdownCards
import io.github.asm0dey.ankim.importer.suggested
import io.github.asm0dey.ankim.importer.survey
import io.github.asm0dey.ankim.importer.withSides
import io.github.asm0dey.ankim.importer.withTicked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale

/** Before the import itself, which [ImportJob.state] tells about. */
sealed interface ImportStep {
    data class Choose(
        val wasCancelled: Boolean = false,
    ) : ImportStep

    data object Reading : ImportStep

    data object Decks : ImportStep

    data object Looking : ImportStep

    data object Languages : ImportStep

    /** The [number] counts the [ImportViewModel.asked]. */
    data class Cards(
        val number: Int,
    ) : ImportStep

    /** The [reason] is null when the phone is full. */
    data class Failed(
        val reason: String?,
    ) : ImportStep
}

/** What the user says about a note type. */
data class CardsAnswer(
    val question: TypeQuestion,
    val isWords: Boolean,
    val word: String,
    val meaning: String?,
    /** The names of extra fields that aren't practised. */
    val off: Set<String> = emptySet(),
) {
    /** With all extra fields that can be chosen. */
    val sides get() = question.guess.withSides(word, meaning).copy(isWords = isWords)

    val mapping: NoteMapping get() = sides.run { copy(extraFields = extraFields.filter { it.name !in off }) }

    val canBeWords get() =
        question.type.fields
            .distinct()
            .size > 1

    fun swapped() = if (meaning == null) this else copy(word = meaning, meaning = word)

    /** Whether the word is on the side of the [language] that the deck teaches, as far as the phone can tell. */
    fun isSure(language: String?): Boolean {
        if (!isWords || question.saved != null) return true
        val sides = listOf(question.wordLanguage, question.meaningLanguage)
        val (own, other) = if (word == question.guess.wordField) sides else sides.asReversed()
        return language != null && isSameLanguage(own, language) && !isSameLanguage(other, language)
    }

    /** The other side gets what this one had, if the same field is picked. */
    fun withWord(field: String) = if (field == meaning) swapped() else copy(word = field)

    fun withMeaning(field: String) = if (field == word) swapped() else copy(meaning = field)

    fun asWords(isWords: Boolean): CardsAnswer {
        val fields = question.type.fields.distinct()
        val some = word.ifEmpty { fields.first { it != meaning } }
        return copy(isWords = isWords, word = some, meaning = meaning ?: fields.firstOrNull { it != some })
    }
}

/** The way from a file to an import, page by page. */
class ImportViewModel(
    private val dao: AnkimDao,
    private val files: DeckFiles,
    private val job: ImportJob,
    private val detect: (String) -> String?,
) : ViewModel() {
    val state get() = job.state
    var step by mutableStateOf<ImportStep>(ImportStep.Choose())
        private set

    /** Of [ImportStep.Reading] and [ImportStep.Looking]. 0 while nobody knows. */
    var progress by mutableFloatStateOf(0f)
        private set

    var tree by mutableStateOf<List<DeckNode>>(emptyList())
        private set
    var ticked by mutableStateOf<Set<DeckNode>>(emptySet())
        private set
    var open by mutableStateOf<Set<DeckNode>>(emptySet())
        private set

    /** The decks that this import makes or adds to. */
    var names by mutableStateOf<List<String>>(emptyList())
        private set

    /** One for each of the [names]. */
    var languages by mutableStateOf<List<String?>>(emptyList())
        private set
    var answers by mutableStateOf<List<CardsAnswer>>(emptyList())
        private set

    /** Which of the [answers] the user is asked about. */
    var asked by mutableStateOf<List<Int>>(emptyList())
        private set

    /** Whether the user wants to see all that was guessed, not only what is uncertain. */
    private var isChecking by mutableStateOf(false)

    /** The [answers] before the user changed any. */
    private var proposed: List<CardsAnswer> = emptyList()
    private var opened: DeckFile? = null
    private var known: List<NoteMapping> = emptyList()
    private var work: Job? = null

    /** A file that was opened while another one is being imported. */
    private var waiting: Uri? = null

    fun open(uri: Uri) {
        if (job.state.value is ImportState.Running) {
            waiting = uri
            return
        }
        job.seen()
        release()
        step = ImportStep.Reading
        work {
            val file = files.open(uri) { progress = it }
            if (!isActive) {
                withContext(NonCancellable + Dispatchers.IO) { files.close(file) }
                return@work
            }
            opened = file
            when (file) {
                is DeckFile.Anki -> {
                    tree = withContext(Dispatchers.Default) { deckTree(file.pkg.decks) }
                    if (tree.isEmpty()) throw BadDeckFile("There are no cards in this deck file.")
                    ticked = tree.suggested(dao.decks().mapTo(HashSet()) { it.name })
                    // So that everything that becomes a deck can be seen.
                    open = tree.flatMapTo(HashSet()) { it.branch() } - ticked
                    step = ImportStep.Decks
                }

                is DeckFile.Text -> {
                    names = listOf(file.name)
                    known = emptyList()
                    answers = emptyList()
                    proposed = emptyList()
                    languages = listOf(textLanguage(file))
                    step = ImportStep.Languages
                }
            }
        }
    }

    private suspend fun textLanguage(file: DeckFile.Text): String? {
        val deck = dao.deck(file.name)
        if (deck != null) return deck.language
        // Questions are often in the user's own language, sentences with gaps are in the other one.
        return withContext(
            Dispatchers.IO,
        ) { detect(parseMarkdownCards(file.text).filter { it.gap != null }.joinToString("\n") { it.front }) }
    }

    fun toggle(node: DeckNode) {
        val branch = node.branch().toSet()
        ticked = if (ticked.containsAll(branch)) ticked - branch else ticked + branch
    }

    fun toggleOpen(node: DeckNode) {
        open = if (node in open) open - node else open + node
    }

    /** Goes on to the import, and only asks what the app can't tell. If the user wants to [check], it asks everything. */
    fun decksChosen(check: Boolean) {
        val pkg = (opened as? DeckFile.Anki)?.pkg ?: return
        val decks = tree.leads(ticked).map { it.name to it.withTicked(ticked) }
        if (decks.isEmpty() || step != ImportStep.Decks) return
        step = ImportStep.Looking
        isChecking = check
        work {
            val survey = survey(pkg, decks, dao, detect) { progress = it }
            ensureActive()
            names = decks.map { it.first }
            known = survey.known
            languages = survey.languages
            answers = survey.questions.map { it.firstAnswer() }
            proposed = answers
            val here = dao.decks().mapTo(HashSet()) { it.name }
            // Who finds their own language in a deck may be learning the one on its other side.
            val isSure =
                names.indices.all {
                    val language = languages[it]
                    names[it] in here || (language != null && !isSameLanguage(language, Locale.getDefault().toLanguageTag()))
                }
            step = ImportStep.Languages
            if (isSure && !check) languagesChosen()
        }
    }

    fun setLanguage(
        number: Int,
        language: String?,
    ) {
        languages = languages.mapIndexed { at, old -> if (at == number) language else old }
    }

    fun setAllLanguages(language: String?) {
        languages = languages.map { language }
    }

    private fun TypeQuestion.language() = decks.mapTo(HashSet()) { languages[it] }.singleOrNull()

    /** The guesses for the [languages] as they are now. */
    private fun propose() =
        answers.map { (question) ->
            question.firstAnswer().let { if (question.saved == null && question.isTurned(question.language())) it.swapped() else it }
        }

    private fun List<CardsAnswer>.toAsk() = indices.filter { isChecking || !this[it].isSure(this[it].question.language()) }

    /** Whether nothing is asked after the languages. */
    val isLastPage get() = propose().toAsk().isEmpty()

    fun languagesChosen() {
        if (step != ImportStep.Languages) return
        val old = proposed
        proposed = propose()
        asked = proposed.toAsk()
        // The user may come here a second time. What they have changed stays.
        answers = answers.mapIndexed { at, answer -> if (answer == old[at]) proposed[at] else answer }
        if (asked.isEmpty()) add() else step = ImportStep.Cards(0)
    }

    fun change(answer: CardsAnswer) {
        answers = answers.map { if (it.question === answer.question) answer else it }
    }

    fun cardsChosen(number: Int) {
        if (step != ImportStep.Cards(number)) return
        if (number + 1 < asked.size) step = ImportStep.Cards(number + 1) else add()
    }

    private fun add() {
        val file = opened ?: return
        opened = null
        val ids = tree.leads(ticked).map { it.withTicked(ticked) }
        val decks = names.mapIndexed { at, name -> DeckChoice(name, if (file is DeckFile.Anki) ids[at] else emptySet(), languages[at]) }
        val plan = ImportPlan(decks, known + answers.map { it.mapping })
        viewModelScope.launch {
            // Leaving the screen at this moment doesn't stop it, either.
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { (file as? DeckFile.Anki)?.pkg?.close() }
                job.start(file.file, plan)
                withContext(Dispatchers.IO) { files.close(file) }
            }
        }
    }

    /** Stops whatever is going on. */
    fun cancel() {
        if (job.state.value is ImportState.Running) return job.cancel()
        work?.cancel()
        when (step) {
            ImportStep.Looking -> step = ImportStep.Decks
            ImportStep.Reading -> step = ImportStep.Choose(wasCancelled = true)
            else -> Unit
        }
    }

    /** False when there is nothing to go back to, so that the screen is left. */
    fun back(): Boolean {
        if (job.state.value is ImportState.Running) return false
        if (job.state.value != ImportState.Idle) {
            seen()
            return step == ImportStep.Reading
        }
        when (val now = step) {
            is ImportStep.Choose -> return false
            ImportStep.Reading, ImportStep.Looking -> cancel()
            is ImportStep.Cards -> step = if (now.number > 0) ImportStep.Cards(now.number - 1) else ImportStep.Languages
            ImportStep.Languages if opened is DeckFile.Anki -> step = ImportStep.Decks
            else -> startOver()
        }
        return true
    }

    /** The user has seen how the import ended. */
    fun seen() {
        job.seen()
        startOver()
        waiting?.let {
            waiting = null
            open(it)
        }
    }

    fun startOver() {
        release()
        step = ImportStep.Choose()
    }

    private fun work(action: suspend CoroutineScope.() -> Unit) {
        progress = 0f
        work =
            viewModelScope.launch {
                val failed =
                    try {
                        action()
                        return@launch
                    } catch (e: BadDeckFile) {
                        ImportStep.Failed(e.reason)
                    } catch (_: NotEnoughSpace) {
                        ImportStep.Failed(null)
                    } catch (e: IOException) {
                        Log.w("Import", "The file can't be copied", e)
                        ImportStep.Failed(null)
                    }
                ensureActive()
                release()
                step = failed
            }
    }

    /** Closes the file, once nobody reads it any more. */
    private fun release() {
        val file = opened
        val reading = work
        opened = null
        if (file == null) {
            reading?.cancel()
            return
        }
        // Not in the view model's scope, which can be over.
        CoroutineScope(Dispatchers.IO).launch {
            reading?.cancelAndJoin()
            files.close(file)
        }
    }

    override fun onCleared() = release()
}

private fun TypeQuestion.firstAnswer(): CardsAnswer {
    var answer = CardsAnswer(this, guess.isWords, guess.wordField, guess.meaningField)
    if (saved != null && saved.wordField in type.fields && saved.meaningField in type.fields) {
        answer = answer.copy(word = saved.wordField, meaning = saved.meaningField)
        val on = saved.extraFields.map { it.name }.toSet()
        answer = answer.copy(off = answer.sides.extraFields.mapTo(HashSet()) { it.name } - on)
    }
    val isWords = (fixed ?: (saved ?: guess).isWords) && answer.canBeWords
    return if (isWords) answer.asWords(true) else answer.copy(isWords = false)
}

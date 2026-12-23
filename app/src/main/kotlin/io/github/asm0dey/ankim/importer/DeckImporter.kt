package io.github.asm0dey.ankim.importer

import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import androidx.room.withTransaction
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.DeckType
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.MergedNote
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Fsrs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Random

/** [added] and [updated] count items, [skipped] counts notes that gave none. */
data class ImportSummary(
    val added: Int,
    val updated: Int,
    val skipped: Int,
)

/** A ticked deck of the file with its subdecks. They become the deck called [name], or are added to it. */
data class DeckChoice(
    val name: String,
    val ankiDeckIds: Set<Long>,
    val language: String?,
)

/** The phone is full. Nothing is wrong with the deck file. */
class NotEnoughSpace(
    cause: Throwable? = null,
) : Exception("There isn't enough free space on this device to import the deck.", cause)

private const val MAX_MARKDOWN = 1 shl 20

/** For everything kept in memory about each item: its key, its place and a hash of its text. */
private const val MAX_ITEMS = 200_000

/** For notes that wait for others with the same text, in characters. */
private const val MAX_WAITING = 32_000_000

private const val BATCH_ITEMS = 500
private const val BATCH_CHARS = 1_000_000

/** Fewer words can be in alphabetical order by chance. */
private const val MIN_ALPHABETICAL = 10
private const val SORTED_LETTERS = 50

private const val MILLIS_PER_DAY = 86_400_000.0

// How much of the progress is over when all notes were looked at, and when the media are copied.
private const val INDEXED = 0.15f
private const val COPIED = 0.8f

/** One import at a time: each clears what an earlier one left behind. Whatever else needs all media waits for it, too. */
internal val importing = Mutex()

/**
 * Adds decks to the database, or updates them. An import that fails or is cancelled changes nothing. Media are stored in
 * [mediaDir] under a hash of their content.
 */
class DeckImporter(
    private val db: AnkimDatabase,
    private val fsrs: Fsrs,
    private val mediaDir: File,
) {
    /**
     * Notes of a type without a mapping are skipped. Throws [BadDeckFile] when something is wrong with the file, and
     * [NotEnoughSpace] when the phone is full.
     *
     * [onProgress] gets rising values up to 1. It is called on a background thread, near the end on the one that holds the
     * database, so it must return quickly and must not wait for the database. Only the last call, with 1, comes after
     * everything is saved, in the caller's context.
     */
    suspend fun import(
        pkg: AnkiPackage,
        decks: List<DeckChoice>,
        mappings: List<NoteMapping>,
        onProgress: (Float) -> Unit,
    ): ImportSummary {
        val types = pkg.noteTypes.associateBy { it.id }
        val mappingOf = mappings.associateBy { it.noteTypeKey }
        val targets = decks.distinctBy { it.name }
        val numbers = targets.withIndex().associate { (number, choice) -> choice.name to number }
        val chosen = HashMap<Long, Int>()
        for (choice in decks) for (id in choice.ankiDeckIds) chosen.putIfAbsent(id, numbers.getValue(choice.name))
        val places = HashMap<Long, Place>()
        pkg.decks.sortedWith(compareBy(naturalOrder) { it.name }).forEachIndexed { rank, deck ->
            places[deck.id] = Place(chosen[deck.id] ?: return@forEachIndexed, rank)
        }
        val total = pkg.decks.filter { it.id in places }.sumOf { it.noteCount }
        return run(pkg, targets, mappings, total, onProgress) { check ->
            pkg.notes(places.keys, check).map { note ->
                val mapping = mappingOf[note.noteTypeId.toString()]
                val place = places.getValue(note.cards.first().deckId)
                if (mapping ==
                    null
                ) {
                    emptyList()
                } else {
                    mapNote(note, types.getValue(note.noteTypeId), mapping).map { Draft(it, place, mapping.noteTypeKey) }
                }
            }
        }
    }

    /** [text] is a file as [parseMarkdownCards] reads it. */
    suspend fun importMarkdown(
        name: String,
        text: String,
        language: String?,
    ): ImportSummary {
        if (text.length > MAX_MARKDOWN || text.toByteArray().size > MAX_MARKDOWN) {
            throw BadDeckFile("This file is too large. Text files with cards can have up to 1 MB.")
        }
        val place = Place(0, 0)
        val notes =
            withContext(Dispatchers.Default) {
                parseMarkdownCards(text).map { listOf(Draft(it, place, null)) } + List(skippedMarkdownEntries(text)) { emptyList() }
            }
        return run(null, listOf(DeckChoice(name, emptySet(), language)), emptyList(), notes.size, {}) { notes.asSequence() }
    }

    private suspend fun run(
        pkg: AnkiPackage?,
        decks: List<DeckChoice>,
        mappings: List<NoteMapping>,
        total: Int,
        onProgress: (Float) -> Unit,
        notes: (check: () -> Unit) -> Sequence<List<Draft>>,
    ): ImportSummary =
        importing.withLock {
            val caller = currentCoroutineContext()
            val check = { caller.ensureActive() }
            // Cancelling works through `check` only. Otherwise it could hit after the commit, when the media must stay.
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) {
                    val media = MediaFiles(mediaDir, pkg, check)
                    try {
                        check()
                        media.clear(db.dao().usedMedia())
                        val progress = Progress(total, onProgress)
                        ImportRun(db, fsrs, media, decks, mappings, progress, { notes(check) }, check)
                            .run()
                            .also { media.isCommitted = true }
                    } finally {
                        media.close()
                    }
                }.also { onProgress(1f) }
            }
        }
}

/**
 * Takes a deck away for good, with its progress and the media that no other deck uses. Waits for a running import.
 */
suspend fun removeDeck(
    db: AnkimDatabase,
    mediaDir: File,
    id: Long,
) = importing.withLock {
    db.dao().deleteDeck(id)
    withContext(Dispatchers.IO) { deleteUnusedMedia(mediaDir, db.dao().usedMedia()) }
}

/** Where a note belongs: the number of the chosen deck, and the place of its Anki deck among all decks of the file. */
private data class Place(
    val deck: Int,
    val rank: Int,
)

private class Draft(
    val item: DraftItem,
    val place: Place,
    /** The key of its note type, if it has one. */
    val type: String?,
)

/** What is remembered of a [Draft] while the file is read again. */
private class Entry(
    val key: String,
    val place: Place,
    /** The [textHash] of a word, null for anything else. */
    val text: String?,
    val type: String?,
)

/** The drafts that make up one item, as numbers of entries, the one that leads first. */
private class Group(
    val itemId: Long? = null,
) {
    val entries = mutableListOf<Int>()

    /** Whether the note that the item was made from is here. A new item always has it. */
    var hasSource = true

    /** Whether notes that were merged into the item earlier are missing here. */
    var lacksNotes = false

    /** For a new item. */
    var position = 0
}

private class Ready(
    val group: Group,
    /** With the names of the media in the deck file. */
    val item: Item,
    val histories: Map<TrackKind, DraftHistory>,
    /** Which media the notes name, but the deck file lacks. Decks can be exported without media. */
    val lacksAudio: Boolean,
    val lacksImage: Boolean,
    val lacksGapAudio: Boolean,
)

/** Reads the notes three times, so that only what is written at the moment has to be in memory. */
private class ImportRun(
    private val db: AnkimDatabase,
    private val fsrs: Fsrs,
    private val media: MediaFiles,
    private val decks: List<DeckChoice>,
    private val mappings: List<NoteMapping>,
    private val progress: Progress,
    private val notes: () -> Sequence<List<Draft>>,
    private val check: () -> Unit,
) {
    private val dao = db.dao()
    private val now = System.currentTimeMillis()
    private val entries = ArrayList<Entry>()
    private val gaps = decks.map { SentenceGaps() }
    private val alphabets = HashMap<Place, Alphabet>()
    private var merged: Map<String, MergedNote> = emptyMap()
    private var added = 0
    private var updated = 0
    private var skipped = 0

    suspend fun run(): ImportSummary {
        index()
        // Before the transaction, because the user may be studying, and answers can't be saved during it.
        for (ready in ready(findGroups(), INDEXED, COPIED)) media.stage(ready.item)
        writeOrNothing()
        return ImportSummary(added, updated, skipped)
    }

    private suspend fun writeOrNothing() {
        var full: SQLiteFullException? = null
        try {
            db.withTransaction {
                try {
                    write()
                } catch (e: SQLiteFullException) {
                    full = e
                    throw e
                }
            }
        } catch (e: SQLiteException) {
            // SQLite has already rolled back then, so rolling back fails and hides the reason.
            throw NotEnoughSpace(full ?: e as? SQLiteFullException ?: throw e)
        }
    }

    private fun index() {
        for (drafts in progress.over(notes(), 0f, INDEXED)) {
            check()
            if (drafts.isEmpty()) skipped++
            for (draft in drafts) {
                val item = draft.item
                val isWord = item.kind == ItemKind.WORD
                entries += Entry(item.sourceKey, draft.place, if (isWord) textHash(item.front, item.back) else null, draft.type)
                if (isWord) {
                    gaps[draft.place.deck].learn(item)
                    alphabets.getOrPut(draft.place, ::Alphabet).add(item)
                }
            }
            if (entries.size > MAX_ITEMS) throw BadDeckFile(TOO_LARGE)
        }
    }

    /** The group of each entry. */
    private suspend fun findGroups(): List<Group> {
        val sources = dao.itemKeys().associateTo(HashMap()) { it.sourceKey to it.id }
        merged = dao.mergedNotes().associateByTo(HashMap()) { it.sourceKey }
        val texts = HashMap<Long, Texts>()
        val mergedIds = entries.mapNotNullTo(HashSet()) { merged[it.key]?.itemId }
        for (ids in mergedIds.chunked(BATCH_ITEMS)) {
            for (item in dao.texts(ids)) texts[item.id] = textHash(item.front, item.back).let { Texts(it, it) }
        }
        for (entry in entries) {
            val id = sources[entry.key] ?: continue
            if (entry.text != null) texts.computeIfPresent(id) { _, known -> known.copy(new = entry.text) }
        }
        val ids =
            entries.map { entry ->
                sources[entry.key] ?: merged[entry.key]?.takeIf { texts[it.itemId]?.include(entry.text, it.text) == true }?.itemId
            }

        val byText = HashMap<Pair<Int, String>, Long>()
        entries.forEachIndexed { at, entry ->
            val id = ids[at]
            if (id != null && entry.text != null) byText.putIfAbsent(entry.place.deck to entry.text, id)
        }
        // A word whose own note is here may be about to change its text.
        val present = entries.mapNotNullTo(HashSet()) { sources[it.key] }
        val unknown = entries.indices.filter { ids[it] == null && entries[it].text != null }.mapTo(HashSet()) { entries[it].place.deck }
        for (deck in unknown) {
            val deckId = dao.deck(decks[deck].name)?.id ?: continue
            var after = 0L
            while (true) {
                check()
                val words = dao.wordPage(deckId, after)
                for (word in words) if (word.id !in present) byText.putIfAbsent(deck to textHash(word.front, word.back), word.id)
                after = words.lastOrNull()?.id ?: break
            }
        }

        val byId = HashMap<Long, Group>()
        val byKey = HashMap<String, Group>()
        val newByText = HashMap<Pair<Int, String>, Group>()
        val groups =
            entries.mapIndexed { at, entry ->
                val text = entry.text?.let { entry.place.deck to it }
                val id = ids[at] ?: if (entry.key in byKey) null else text?.let(byText::get)
                val group =
                    when {
                        id != null -> byId.getOrPut(id) { Group(id) }
                        entry.key in byKey -> byKey.getValue(entry.key)
                        text != null -> newByText.getOrPut(text, ::Group)
                        else -> Group()
                    }
                byKey[entry.key] = group
                group.also { it.entries += at }
            }
        val order = compareBy<Int>({ sources[entries[it].key] == null }, { entries[it].place.deck }, { entries[it].place.rank }, { it })
        for (group in groups.toSet()) {
            group.entries.sortWith(order)
            group.hasSource = group.itemId == null || entries[group.entries.first()].key in sources
        }
        for (note in merged.values) if (note.sourceKey !in byKey) byId[note.itemId]?.lacksNotes = true
        return groups
    }

    /** All items, each as soon as the last of its notes was read. */
    private fun ready(
        groups: List<Group>,
        from: Float,
        to: Float,
    ): Sequence<Ready> =
        sequence {
            val waiting = HashMap<Group, HashMap<Int, DraftItem>>()
            var length = 0L
            var at = 0
            for (drafts in progress.over(notes(), from, to)) {
                check()
                for (draft in drafts) {
                    val entry = at++
                    val group = groups[entry]
                    if (group.entries.size == 1) {
                        yield(merge(group, listOf(draft.item)))
                        continue
                    }
                    val parts = waiting.getOrPut(group, ::HashMap)
                    parts[entry] = draft.item
                    length += draft.item.length()
                    if (length > MAX_WAITING) throw BadDeckFile(TOO_LARGE)
                    if (parts.size == group.entries.size) {
                        waiting.remove(group)
                        length -= parts.values.sumOf { it.length() }
                        yield(merge(group, group.entries.map(parts::getValue)))
                    }
                }
            }
        }

    private fun merge(
        group: Group,
        drafts: List<DraftItem>,
    ): Ready {
        val deck = entries[group.entries.first()].place.deck
        val items = drafts.map { it.toItem(deck) }

        fun lacks(name: (Item) -> String?) = items.firstNotNullOfOrNull(name)?.let(media::exists) == false
        return Ready(
            group,
            items.map { it.withoutMissingMedia() }.reduce(Item::filledFrom),
            TrackKind.entries
                .mapNotNull { kind -> drafts.mapNotNull { it.histories[kind] }.maxByOrNull { it.reviews.size }?.let { kind to it } }
                .toMap(),
            lacksAudio = lacks { it.audio },
            lacksImage = lacks { it.image },
            lacksGapAudio = items.firstNotNullOfOrNull { it.gap }?.audio?.let(media::exists) == false,
        )
    }

    private fun Item.withoutMissingMedia() =
        copy(
            audio = audio?.takeIf(media::exists),
            image = image?.takeIf(media::exists),
            gap = gap?.let { it.copy(audio = it.audio?.takeIf(media::exists)) },
        )

    private fun DraftItem.toItem(deck: Int) =
        Item(
            sourceKey = sourceKey,
            deckId = 0,
            kind = kind,
            position = 0,
            front = front,
            back = back,
            audio = audio,
            image = image,
            extras = extras,
            note = note,
            gap = if (kind == ItemKind.WORD) gaps[deck].gap(this) else gap,
        )

    private suspend fun write() {
        // Again, because the database may have changed in the meantime.
        val groups = findGroups()
        val deckIds = writeDecks(groups)
        dao.saveMappings(mappings)
        val batch = mutableListOf<Ready>()
        var length = 0
        for (ready in ready(groups, COPIED, 1f)) {
            batch += ready
            length += ready.item.run { front.length + back.length + (note?.length ?: 0) }
            if (batch.size >= BATCH_ITEMS || length > BATCH_CHARS) {
                writeBatch(batch, deckIds)
                batch.clear()
                length = 0
            }
        }
        writeBatch(batch, deckIds)
        dao.deleteSeparatedNotes()
        check()
        media.putInPlace()
        check()
    }

    /** The ids of the decks that get new items, whose positions are set here. */
    private suspend fun writeDecks(groups: List<Group>): Map<Int, Long> {
        val new = groups.toSet().filter { it.itemId == null }.groupBy { it.lead().place.deck }
        val ids = HashMap<Int, Long>()
        decks.forEachIndexed { number, choice ->
            val known = dao.deck(choice.name)
            if (known != null && known.language != choice.language) dao.setLanguage(known.id, choice.language)
            val items = new[number] ?: return@forEachIndexed
            val id = known?.id ?: dao.insertDeck(Deck(name = choice.name, enabled = true, language = choice.language))
            ids[number] = id
            var position = dao.lastPosition(id)
            val sorted = items.sortedWith(compareBy({ it.lead().place.rank }, { it.entries.first() }))
            // Subdecks can be the letters of the alphabet, too.
            val isAlphabetical = isSorted(alphabets.filterKeys { it.deck == number }.toSortedMap(compareBy { it.rank }).values)
            val chapters =
                if (isAlphabetical) {
                    listOf(shuffled(sorted))
                } else {
                    sorted.groupBy { it.lead().place }.map { (place, chapter) ->
                        if (isSorted(listOfNotNull(alphabets[place]))) shuffled(chapter) else chapter
                    }
                }
            for (group in chapters.flatten()) group.position = ++position
        }
        return ids
    }

    private fun Group.lead() = entries[0].let(this@ImportRun.entries::get)

    /** Words next to each other in the alphabet are easily confused. Only words change places, the same way every time. */
    private fun shuffled(items: List<Group>): List<Group> {
        val words = items.filter { it.lead().text != null }.shuffled(Random(0)).iterator()
        return items.map { if (it.lead().text != null) words.next() else it }
    }

    private suspend fun writeBatch(
        batch: List<Ready>,
        deckIds: Map<Int, Long>,
    ) {
        val knownIds = batch.mapNotNull { it.group.itemId }
        val known = dao.items(knownIds).associateBy { it.id }
        val knownTracks = dao.tracksOf(knownIds).groupBy { it.itemId }

        val items =
            batch.map { ready ->
                val group = ready.group
                val fresh = media.stage(ready.item)
                val old = group.itemId?.let(known::getValue)
                when {
                    old == null -> {
                        fresh.copy(deckId = deckIds.getValue(group.lead().place.deck), position = group.position)
                    }

                    !group.hasSource -> {
                        old.filledFrom(fresh)
                    }

                    else -> {
                        fresh
                            .keeping(old, ready)
                            .copy(id = old.id, sourceKey = old.sourceKey, deckId = old.deckId, position = old.position)
                    }
                }
            }
        media.use(items)
        val newIds = dao.insertItems(items.filter { it.id == 0L }).iterator()
        dao.updateItems(items.filter { it.id != 0L && it != known[it.id] })

        val newTracks = mutableListOf<Track>()
        val changedTracks = mutableListOf<Track>()
        val mergedNotes = mutableListOf<MergedNote>()
        val types = HashSet<DeckType>()
        for ((ready, item) in batch.zip(items)) {
            val isNew = item.id == 0L
            val id = if (isNew) newIds.next() else item.id
            val oldTracks = knownTracks[id].orEmpty()
            val tracks = oldTracks.map { it.following(known[id], item, oldTracks) }
            val missing = item.tracks().filter { track -> tracks.none { it.kind == track.kind && it.field == track.field } }
            newTracks += missing.map { it.copy(itemId = id).seeded(ready.histories[it.kind]) }
            // The deck may have been imported without its history before. Whatever was studied here stays.
            val seeded = tracks.map { if (it.memory == null && it.startedAt == null) it.seeded(ready.histories[it.kind]) else it }
            val changed = seeded - oldTracks.toSet()
            changedTracks += changed
            for (entry in ready.group.entries.map(entries::get)) {
                if (entry.type != null) types += DeckType(item.deckId, entry.type)
                if (entry.key == item.sourceKey || entry.text == null) continue
                mergedNotes += MergedNote(entry.key, id, entry.text).takeIf { it != merged[entry.key] } ?: continue
            }
            when {
                isNew -> added++
                item != known[id] || missing.isNotEmpty() || changed.isNotEmpty() -> updated++
            }
        }
        dao.insertTracks(newTracks)
        dao.updateTracks(changedTracks)
        dao.saveMergedNotes(mergedNotes.distinctBy { it.sourceKey })
        dao.saveDeckTypes(types.toList())
    }

    /** With what [old] has and the deck file or the chosen part of it only lacks. */
    private fun Item.keeping(
        old: Item,
        ready: Ready,
    ): Item {
        val oldGapAudio = old.gap?.audio ?: old.audio.takeIf { kind == ItemKind.GAP }
        val item =
            copy(
                audio = if (ready.lacksAudio) old.audio ?: audio else audio,
                image = if (ready.lacksImage) old.image ?: image else image,
                gap = if (ready.lacksGapAudio) gap?.copy(audio = oldGapAudio ?: gap.audio) else gap,
            )
        if (front != old.front || kind != ItemKind.WORD) return item
        // A part of a deck teaches less about its sentences.
        return if (ready.group.lacksNotes) item.filledFrom(old) else item.copy(gap = item.gap ?: old.gap)
    }

    /** The only track of a card goes with it when a changed answer makes a gap card a plain one, or the other way round. */
    private fun Track.following(
        old: Item?,
        new: Item,
        all: List<Track>,
    ): Track {
        if (old == null || old.kind == new.kind || old.kind == ItemKind.WORD || new.kind == ItemKind.WORD) return this
        val target = if (new.kind == ItemKind.GAP) TrackKind.GAP else TrackKind.PLAIN
        return if (all.any { it.kind == target }) this else copy(kind = target)
    }

    /** The tracks that [Item] should have, as new ones. */
    private fun Item.tracks(): List<Track> =
        when (kind) {
            ItemKind.WORD -> {
                listOf(Track(kind = TrackKind.UNDERSTAND, queuedAt = now), Track(kind = TrackKind.RECALL)) +
                    extras.map { it.name }.distinct().map { Track(kind = TrackKind.FIELD, field = it) } +
                    listOfNotNull(gap?.let { Track(kind = TrackKind.GAP) })
            }

            ItemKind.GAP -> {
                listOf(Track(kind = TrackKind.GAP, queuedAt = now))
            }

            ItemKind.PLAIN -> {
                listOf(Track(kind = TrackKind.PLAIN, queuedAt = now))
            }
        }

    private fun Track.seeded(history: DraftHistory?): Track {
        if (history == null) return this
        // Clocks can be wrong: reviews never go back in time, and those from the future count as from now.
        var future = (history.lastReviewAt.toDouble() - now) / MILLIS_PER_DAY
        val reviews =
            history.reviews
                .asReversed()
                .map { review ->
                    val days = review.daysSincePrevious.coerceAtLeast(0f)
                    val cut = future.coerceIn(0.0, days.toDouble())
                    future -= cut
                    review.copy(daysSincePrevious = (days - cut).toFloat())
                }.asReversed()
        val last = history.lastReviewAt.coerceAtMost(now)
        val result = fsrs.replay(reviews)
        if (!(result.s90.isFinite() && result.intervalDays.isFinite() && result.memory.stability.isFinite())) throw BadDeckFile(DAMAGED)
        return copy(
            memory = result.memory,
            s90 = result.s90,
            lastReviewAt = last,
            dueAt = last + (result.intervalDays * MILLIS_PER_DAY).toLong(),
            imported = true,
            startedAt = last - (reviews.sumOf { it.daysSincePrevious.toDouble() } * MILLIS_PER_DAY).toLong(),
        )
    }
}

/** What this item lacks comes from [other]. */
private fun Item.filledFrom(other: Item) =
    copy(
        audio = audio ?: other.audio,
        image = image ?: other.image,
        extras = extras + other.extras.filter { extra -> extras.none { it.name == extra.name } },
        note = note ?: other.note,
        gap = gap ?: other.gap,
    )

private fun DraftItem.length() =
    front.length + back.length + (example?.length ?: 0) + (note?.length ?: 0) + extras.sumOf { it.value.length }

/** The [textHash] of an item before and after the import. */
private data class Texts(
    val old: String,
    val new: String,
) {
    /**
     * Whether a merged note with this [text] still says the same as the item: the same front, and the old or the new back,
     * or the one it had [before], which was accepted then.
     */
    fun include(
        text: String?,
        before: String,
    ): Boolean {
        if (text == null || text.take(HASH_LETTERS) != new.take(HASH_LETTERS)) return false
        return text == before || text.drop(HASH_LETTERS) in listOf(old, new).map { it.drop(HASH_LETTERS) }
    }
}

private const val HASH_LETTERS = 32

/** A hash of [HASH_LETTERS] for the front, then one for the back. */
private fun textHash(
    front: String,
    back: String,
) = listOf(front, back).joinToString("") {
    MessageDigest
        .getInstance("SHA-256")
        .digest(it.toByteArray())
        .toHexString()
        .take(HASH_LETTERS)
}

/** Counts how often the words of an Anki deck go forward in the alphabet, from one to the next. */
private class Alphabet {
    var first = ""
        private set
    var last = ""
        private set
    var steps = 0
        private set
    var forward = 0
        private set

    fun add(word: DraftItem) {
        val before = word.extras.find { it.options.isNotEmpty() && word.front.startsWith("${it.value} ", ignoreCase = true) }
        val text = word.front.drop(before?.value?.length ?: 0).take(SORTED_LETTERS)
        val letters =
            buildString {
                Normalizer.normalize(text, Normalizer.Form.NFD).lowercase().codePoints().forEach {
                    if (Character.isLetterOrDigit(it)) appendCodePoint(it)
                }
            }
        if (letters.isEmpty() || letters == last) return
        if (last.isEmpty()) {
            first = letters
        } else {
            steps++
            if (last < letters) forward++
        }
        last = letters
    }
}

/** Whether all words of these Anki decks, one deck after the other, are in alphabetical order, give or take a few. */
private fun isSorted(decks: Collection<Alphabet>): Boolean {
    val steps = decks.sumOf { it.steps }
    val follows = decks.filter { it.first.isNotEmpty() }.zipWithNext { one, next -> one.last <= next.first }
    return steps >= MIN_ALPHABETICAL - 1 && decks.sumOf { it.forward } * 10L >= steps * 9L && follows.count { it } * 10 >= follows.size * 9
}

private class Progress(
    private val total: Int,
    private val onProgress: (Float) -> Unit,
) {
    private var last = 0f

    /** Reports the way from [from] to [to] while the notes go by. */
    fun <T> over(
        notes: Sequence<T>,
        from: Float,
        to: Float,
    ): Sequence<T> =
        notes.onEachIndexed { at, _ ->
            val now = from + (to - from) * (at.toFloat() / total.coerceAtLeast(1)).coerceAtMost(1f)
            if (now >= last + 0.01f) {
                last = now
                onProgress(now)
            }
        }
}

package io.github.asm0dey.ankim.importer

import java.util.TreeMap

/** What a person can be asked to pick or type. Longer values are none. */
internal const val MAX_ASKED = 100

private const val MAX_OPTIONS = 12
private const val MAX_EXTRA_WORDS = 3
private const val MIN_CHOICE_NOTES = 20

/** A value on this many notes says something about a group of words, not about one. */
private const val REPEATED = 5
private const val MAX_REPEATED = 1000

/** A field with more different values has no use for the rare ones. */
private const val MAX_FEW = 64

/** An explanation has more. */
private const val MAX_TEXT_WORDS = 12

/** No language that puts spaces between words has such long ones on average, not even in lists of compounds. */
private const val MAX_WORD_LETTERS = 12

/** Where there are no spaces, this many letters count as a word. */
private const val LETTERS_PER_WORD = 3

private const val MAX_SAMPLE = 500
private const val MAX_SAMPLE_VALUE = 300
private const val MAX_SAMPLE_NOTE = 20_000

/** Different values that are counted, for all fields together. Each takes up to 48 bytes. */
private const val MAX_TALLY = 1_000_000

/** What is known of a value besides its count, as bits. */
private const val HAS_LETTER = 1
private const val MANY_WORDS = 2
private const val MANY_LETTERS = 4
private const val FLAG_BITS = 3

/**
 * Counts values by their hash. When there are more than [capacity], only those whose hash starts with [level] zero bits
 * stay, so what is left doesn't depend on the order in which they came.
 */
private class Tally(
    private val capacity: Int,
) {
    private var hashes = LongArray(16)
    private var entries = IntArray(16)
    var size = 0
        private set
    var level = 0
        private set

    private fun isKept(hash: Long) = level == 0 || hash ushr (Long.SIZE_BITS - level) == 0L

    private fun slot(hash: Long): Int {
        var at = hash.toInt() and (hashes.size - 1)
        while (entries[at] != 0 && hashes[at] != hash) at = (at + 1) and (hashes.size - 1)
        return at
    }

    /** The new count, 0 for a value that isn't kept. */
    fun add(
        hash: Long,
        flags: Int,
    ): Int {
        if (!isKept(hash)) return 0
        val at = slot(hash)
        if (entries[at] == 0) {
            hashes[at] = hash
            entries[at] = flags
            size++
        }
        entries[at] += 1 shl FLAG_BITS
        val count = entries[at] ushr FLAG_BITS
        if (size > capacity) {
            level++
            rebuild(hashes.size)
        } else if (size * 2 > hashes.size) {
            rebuild(hashes.size * 2)
        }
        return count
    }

    private fun rebuild(newSize: Int) {
        val oldHashes = hashes
        val oldEntries = entries
        hashes = LongArray(newSize)
        entries = IntArray(newSize)
        size = 0
        for (at in oldHashes.indices) {
            if (oldEntries[at] == 0 || !isKept(oldHashes[at])) continue
            val slot = slot(oldHashes[at])
            hashes[slot] = oldHashes[at]
            entries[slot] = oldEntries[at]
            size++
        }
    }

    fun count(hash: Long) = if (isKept(hash)) entries[slot(hash)] ushr FLAG_BITS else 0

    fun forEach(action: (count: Int, flags: Int) -> Unit) {
        for (entry in entries) if (entry != 0) action(entry ushr FLAG_BITS, entry and ((1 shl FLAG_BITS) - 1))
    }
}

/** What one field holds in all notes. Read it only after the last [add]. */
internal class FieldStats(
    tallySize: Int,
    private val maxRepeated: Int,
) {
    /** How many notes have a text here, and how many of these are of each kind. */
    var texts = 0
        private set
    private var lettered = 0
    private var longBySpaces = 0
    private var longByLetters = 0

    private var words = 0L
    private var letters = 0L

    var sounds = 0
    var pictures = 0

    private val tally = Tally(tallySize)

    /** The values on [REPEATED] notes or more, and all of them as long as there are few. */
    private val repeated = HashSet<String>()
    private val few = HashSet<String>()
    private var hasMany = false

    /** Returns the hash of [text]. */
    fun add(text: String): Long {
        val wordCount = wordCount(text)
        val letterCount = letterCount(text)
        texts++
        words += wordCount
        letters += letterCount
        if (letterCount > 0) lettered++
        if (wordCount > MAX_TEXT_WORDS) longBySpaces++
        if (letterCount > MAX_TEXT_WORDS * LETTERS_PER_WORD) longByLetters++

        val isLong = text.length > MAX_ASKED
        var flags = if (letterCount > 0) HAS_LETTER else 0
        if (isLong || wordCount > MAX_EXTRA_WORDS) flags = flags or MANY_WORDS
        if (isLong || letterCount > MAX_EXTRA_WORDS * LETTERS_PER_WORD) flags = flags or MANY_LETTERS
        val hash = hash(text)
        val count = tally.add(hash, flags)
        if (!isLong) {
            if (count == REPEATED && repeated.size <= maxRepeated) repeated += text
            if (count == 1 && !hasMany) {
                few += text
                hasMany = few.size > MAX_FEW
                if (hasMany) few.clear()
            }
        }
        return hash
    }

    val isEmpty get() = texts + sounds + pictures == 0
    val isMedia get() = sounds + pictures > 0 && texts * 2 <= maxOf(sounds, pictures)
    val isSound get() = isMedia && sounds > 0
    val isPicture get() = isMedia && pictures > 0
    val isLettered get() = lettered * 2 > texts && !isMedia

    /** Whether it is on average on two notes or more. */
    val repeats by lazy { (tally.size.toLong() shl tally.level) * 2 <= texts }

    private val hasSpaces get() = letters <= words * MAX_WORD_LETTERS

    /** In [text], as this field writes it. */
    fun words(text: String) = if (hasSpaces) wordCount(text) else (letterCount(text) + LETTERS_PER_WORD - 1) / LETTERS_PER_WORD

    val averageWords get() = (if (hasSpaces) words else letters / LETTERS_PER_WORD).toDouble() / texts

    private fun mostFrequentFirst(values: Set<String>): List<Pair<String, Int>> =
        values.map { it to tally.count(hash(it)) }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })

    /** What to choose from, empty if this is no choice field. Values on a few notes only are typing errors and remarks. */
    val options: List<String> by lazy {
        val common =
            mostFrequentFirst(if (hasMany) repeated else few)
                .filter { (text, count) -> (count >= REPEATED || (count > 1 && count * 20 >= texts)) && words(text) <= MAX_EXTRA_WORDS }
        val covered = common.sumOf { it.second }
        val isChoice =
            texts >= MIN_CHOICE_NOTES && repeated.size <= maxRepeated && common.size in 2..MAX_OPTIONS &&
                covered >= common.size * REPEATED && covered * 10 >= texts * 9
        if (isChoice) common.map { it.first } else emptyList()
    }
    val isChoice get() = options.isNotEmpty()

    /** Values that say something about many words. [sample] has some of this field's. */
    fun shared(sample: List<String>): List<String> {
        val counted = mostFrequentFirst(repeated).filter { it.second >= REPEATED }.map { it.first }
        if (tally.level == 0) return counted
        // Not all values were counted, but frequent ones are in the sample too.
        val sampled = sample.filter { it.length in 1..MAX_ASKED }.groupingBy { it }.eachCount()
        return (
            sampled.filterValues { it >= REPEATED }.keys.sortedWith(compareByDescending<String>(sampled::getValue).thenBy { it }) +
                counted
        ).distinct()
    }

    /** Whether it could be a typed field among [notes], going by nothing but its own values. */
    fun isTyped(notes: Int): Boolean {
        // Values that repeat are never asked, so a filler such as "-" on most notes doesn't count against the others.
        var values = 0
        var rare = 0L
        var tooLong = 0
        var withLetters = 0
        val many = if (hasSpaces) MANY_WORDS else MANY_LETTERS
        tally.forEach { count, flags ->
            if (count < REPEATED) {
                values++
                rare += count
                if (flags and many != 0) tooLong += count
                if (flags and HAS_LETTER != 0) withLetters++
            }
        }
        return !isMedia && !isChoice && repeated.size <= maxRepeated && (rare shl tally.level) * 5 >= notes &&
            values * 2 > rare && tooLong * 10 <= rare && withLetters * 2 > values
    }

    fun isExplanation(notes: Int): Boolean {
        val long = if (hasSpaces) longBySpaces else longByLetters
        return isLettered && !isChoice && (repeats || long * 2 > texts) && !isTyped(notes)
    }
}

/** What the notes of a type hold. Neither its size nor what it says depends on the order of the notes. */
internal class DeckContents(
    fieldCount: Int,
) {
    var notes = 0
        private set
    val fields =
        (MAX_TALLY / fieldCount.coerceAtLeast(1)).let { share ->
            List(fieldCount) { FieldStats(share, maxRepeated = minOf(MAX_REPEATED, share / 5)) }
        }

    /** The notes with the lowest hashes, for what only shows when fields are compared. */
    private val chosen = TreeMap<Long, List<String>>()
    val sample: Collection<List<String>> get() = chosen.values

    fun add(note: AnkiNote) {
        notes++
        var noteHash = hash(note.guid)
        val texts =
            fields.mapIndexed { at, stats ->
                val content = cleanField(note.fields.getOrElse(at) { "" })
                if (content.audio != null) stats.sounds++
                if (content.image != null) stats.pictures++
                noteHash = mixed(noteHash + if (content.text.isEmpty()) 0 else stats.add(content.text))
                content.text
            }
        if (chosen.size == MAX_SAMPLE && noteHash >= chosen.lastKey()) return
        val length = minOf(MAX_SAMPLE_VALUE, MAX_SAMPLE_NOTE / texts.size.coerceAtLeast(1))
        chosen[noteHash] = texts.map { it.take(length) }
        if (chosen.size > MAX_SAMPLE) chosen.pollLastEntry()
    }
}

private fun hash(text: String): Long {
    var hash = 0L
    for (char in text) hash = hash * 0x100000001b3L + char.code + 1
    return mixed(hash)
}

/** Spreads similar numbers over all 64 bits, as in SplitMix64. */
private fun mixed(number: Long): Long {
    val first = (number xor (number ushr 30)) * -0x40a7b892e31b1a47L
    val second = (first xor (first ushr 27)) * -0x6b2fb644ecceee15L
    return second xor (second ushr 31)
}

private val whitespace = Regex("""\s+""")

private fun wordCount(text: String) = text.split(whitespace).size

private fun letterCount(text: String): Int {
    var count = 0
    var at = 0
    while (at < text.length) {
        val char = text.codePointAt(at)
        if (Character.isLetter(char)) count++
        at += Character.charCount(char)
    }
    return count
}

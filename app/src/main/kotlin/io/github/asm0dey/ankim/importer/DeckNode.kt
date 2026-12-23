package io.github.asm0dey.ankim.importer

/** Deeper levels stay in the name of the last one, because a crafted name can have a million. */
private const val MAX_LEVELS = 10

/** A name is a row in the database, and has to be readable again. */
private const val MAX_NAME = 200

/** A deck of the file, or a level that only groups others. */
class DeckNode(
    val label: String,
    val parent: DeckNode?,
) {
    /** Empty for a level without a deck of its own. */
    val ankiDeckIds = mutableListOf<Long>()
    val children = mutableListOf<DeckNode>()
    val depth: Int = if (parent == null) 0 else parent.depth + 1

    /** With those of the decks below. */
    var noteCount = 0
        private set

    /** As Anki writes it, with `::` between levels. */
    val name: String get() =
        generateSequence(this) { it.parent }
            .toList()
            .asReversed()
            .joinToString("::") { it.label }
            .take(MAX_NAME)

    var ownNoteCount = 0
        private set

    internal fun count(notes: Int) {
        ownNoteCount += notes
        for (node in generateSequence(this) { it.parent }) node.noteCount += notes
    }

    /** This one and all below. */
    fun branch(): List<DeckNode> = listOf(this) + children.flatMap { it.branch() }
}

/** The top level, without decks that have no notes at all. Chapters come in the order of their numbers. */
fun deckTree(decks: List<AnkiDeck>): List<DeckNode> {
    val nodes = LinkedHashMap<Pair<DeckNode?, String>, DeckNode>()
    for (deck in decks.sortedWith(compareBy(naturalOrder) { it.name })) {
        var node: DeckNode? = null
        for (label in deck.name.split("::", limit = MAX_LEVELS)) {
            val parent = node
            node = nodes.getOrPut(parent to label) { DeckNode(label, parent).also { parent?.children?.add(it) } }
        }
        node!!.ankiDeckIds += deck.id
        node.count(deck.noteCount)
    }
    for (node in nodes.values) node.children.removeAll { it.noteCount == 0 }
    return nodes.values.filter { it.parent == null && it.noteCount > 0 }
}

/** The ticked decks that become decks of their own: those whose parent isn't ticked. */
fun List<DeckNode>.leads(ticked: Set<DeckNode>): List<DeckNode> =
    flatMap { node -> listOfNotNull(node.takeIf { it in ticked && it.parent !in ticked }) + node.children.leads(ticked) }

/** The decks of the file that come in as a part of this ticked one. */
fun DeckNode.withTicked(ticked: Set<DeckNode>): Set<Long> =
    ankiDeckIds.toSet() + children.filter { it in ticked }.flatMap { it.withTicked(ticked) }

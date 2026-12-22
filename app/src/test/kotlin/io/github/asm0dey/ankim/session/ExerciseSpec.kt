package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.Memory
import io.github.asm0dey.ankim.fsrs.Rating
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.spec.style.scopes.FunSpecContainerScope
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContainAnyOf
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

// All decks are made up.

private const val ARTICLE = "Vorne"
private const val PLURAL = "Viele"

private var lastId = 0L

private fun word(
    front: String,
    back: String,
    plural: String? = null,
    articles: List<String> = emptyList(),
) = Item(
    id = ++lastId,
    sourceKey = "$lastId",
    deckId = 1,
    kind = ItemKind.WORD,
    position = 0,
    front = front,
    back = back,
    extras =
        listOfNotNull(
            articles.find { front.startsWith("$it ") }?.let { Extra(ARTICLE, it, articles) },
            plural?.let { Extra(PLURAL, it, emptyList()) },
        ),
)

private fun track(
    item: Item,
    kind: TrackKind,
    s90: Float?,
    field: String = "",
) = Track(id = 1000 + item.id, itemId = item.id, kind = kind, field = field, memory = s90?.let { Memory(it, 5f, it) }, s90 = s90 ?: 0f)

private class Language(
    val name: String,
    val articles: List<String>,
    /** With an article and a plural. */
    val noun: Item,
    /** Two words with the same meaning, the second with one more. */
    val synonyms: Pair<Item, Item>,
    val sentence: Item,
    val gap: Item,
    /** A word and its plural. */
    val homonym: Pair<String, String>,
    /** A word, its plural and another word, each one letter apart. */
    val nearlySame: Triple<String, String, String>,
    /** Words with plurals. */
    val made: List<Pair<String, String>>,
    others: List<Item>,
) {
    val pool = others + noun + synonyms.toList() + sentence + gap

    /** Without the article. */
    val bare = noun.front.substringAfter(' ')

    fun ask(
        item: Item,
        kind: TrackKind,
        s90: Float? = null,
        field: String = "",
        mode: Mode = Mode.PRACTICE,
        canSpeak: Boolean = true,
        pool: List<Item> = this.pool,
        seed: Int = 0,
    ) = exerciseFor(track(item, kind, s90, field), item, pool, mode, canSpeak, Random(seed))
}

private fun gap(
    sentence: String,
    answer: String,
    hint: String,
) = word(sentence.replace("[…]", answer), answer).copy(kind = ItemKind.GAP, gap = Gap(sentence, answer, hint, "meaning", null))

private val german =
    listOf("die", "der", "das").let { articles ->
        fun noun(
            front: String,
            back: String,
            plural: String,
        ) = word(front, back, plural, articles)
        Language(
            "German",
            articles,
            noun = noun("der Garten", "garden, yard", "Gärten"),
            synonyms = noun("das Teil", "piece", "Teile") to noun("das Stück", "piece, play", "Stücke"),
            sentence = word("Wir gehen heute nach Hause.", "We are going home today."),
            gap = gap("Ich helfe […] Mann.", "dem", "der"),
            homonym = "die Bank" to "Banken",
            nearlySame = Triple("die Kirche", "Kirchen", "der Kirsche"),
            made =
                listOf(
                    "die Schere" to "Scheren",
                    "die Lampe" to "Lampen",
                    "die Wolke" to "Wolken",
                    "das Café" to "Cafés",
                    "das Auto" to "Autos",
                    "das Messer" to "Messer",
                    "das Kind" to "Kinder",
                    "der Tisch" to "Tische",
                    "die Frau" to "Frauen",
                ),
            others =
                listOf(
                    noun("die Lampe", "lamp", "Lampen"),
                    noun("das Messer", "knife", "Messer"),
                    noun("der Tisch", "table", "Tische"),
                    noun("die Wolke", "cloud", "Wolken"),
                    noun("der Hafen", "harbour, port", "Häfen"),
                    noun("das Obst", "fruit", "Obst"),
                    word("ab|biegen", "to turn"),
                    word("denken an +Akk", "to think of"),
                    word("echt?", "really?"),
                    word("herunter-, runter-", "down"),
                    word("schnell", "fast, quick"),
                    word("müde", "tired"),
                ),
        )
    }

private val spanish =
    listOf("la", "el").let { articles ->
        fun noun(
            front: String,
            back: String,
            plural: String,
        ) = word(front, back, plural, articles)
        Language(
            "Spanish",
            articles,
            noun = noun("la casa", "house, home", "casas"),
            synonyms = noun("el coche", "car", "coches") to noun("el carro", "cart; car", "carros"),
            sentence = word("Hoy nos vamos a casa.", "We are going home today."),
            gap = gap("Vivo en […] casas.", "las", "la"),
            homonym = "el banco" to "bancos",
            nearlySame = Triple("la puerta", "puertas", "el puerto"),
            made =
                listOf(
                    "la ventana" to "ventanas",
                    "la mesa" to "mesas",
                    "el árbol" to "árboles",
                    "la crisis" to "crisis",
                    "la cinta" to "cintillas",
                    "el pez" to "peces",
                    "el rubí" to "rubíes",
                    "el papel" to "papeles",
                ),
            others =
                listOf(
                    noun("la mesa", "table", "mesas"),
                    noun("el libro", "book", "libros"),
                    noun("el vaso", "glass", "vasos"),
                    noun("la silla", "chair", "sillas"),
                    noun("el árbol", "tree", "árboles"),
                    noun("la calle", "street, road", "calles"),
                    word("amigo|amiga", "friend"),
                    word("pensar en", "to think of"),
                    word("¿verdad?", "really?"),
                    word("rápido", "fast, quick"),
                    word("cansado", "tired"),
                    word("abajo", "down"),
                ),
        )
    }

class ExerciseSpec :
    FunSpec({
        for (language in listOf(german, spanish)) {
            context(language.name) { rules(language) }
        }

        test("a value of several others is one of its own") {
            val articles = listOf("el", "la", "el/la")
            val item = word("el/la estudiante", "student", null, articles)
            val typed = exerciseFor(track(item, TrackKind.RECALL, 3f), item, emptyList(), Mode.PRACTICE, false, Random(0))
            typed.shouldBeInstanceOf<Exercise.Type>()
            for (right in listOf("el/la estudiante", "estudiante")) typed.check(right) shouldBe Rating.GOOD
            for (wrong in listOf("el", "la", "la estudiante", "el estudiante")) typed.check(wrong) shouldBe Rating.AGAIN
        }

        test("a long value before the word is never confused with another one by a typo") {
            val options = listOf("diesen", "diesem", "jenen")
            val item = word("diesen Garten", "this garden", null, options)
            val typed = exerciseFor(track(item, TrackKind.RECALL, 3f), item, emptyList(), Mode.PRACTICE, false, Random(0))
            typed.shouldBeInstanceOf<Exercise.Type>()
            typed.check("diesem Garten") shouldBe Rating.AGAIN
            typed.check("diesen Garten") shouldBe Rating.GOOD
        }

        test("a field to choose from needs two options") {
            val item = word("der Garten", "garden", null, listOf("der"))
            exerciseFor(track(item, TrackKind.FIELD, null, ARTICLE), item, emptyList(), Mode.PRACTICE, false, Random(0)) shouldBe
                Exercise.Flip(1000 + item.id, item.id, "Garten", "der", ARTICLE)
        }

        test("words that look the same are never each other's options") {
            val pool =
                german.pool +
                    word("das Band", "ribbon", "Bänder", german.articles) +
                    word("der Band", "volume", "Bände", german.articles)
            val item = word("die Band", "music group", "Bands", german.articles)
            repeat(50) { seed ->
                val meanings = german.ask(item, TrackKind.UNDERSTAND, pool = pool, seed = seed).shouldBeInstanceOf<Exercise.Pick>()
                meanings.options shouldNotContainAnyOf listOf("ribbon", "volume")
                val plurals =
                    german
                        .ask(
                            item,
                            TrackKind.FIELD,
                            field = PLURAL,
                            pool = pool,
                            seed = seed,
                        ).shouldBeInstanceOf<Exercise.Pick>()
                plurals.options shouldNotContainAnyOf listOf("Bänder", "Bände")
            }
        }

        test("options look like the answer when the deck has such words") {
            val nouns = List(20) { word("der ${"abcdefghijklmnopqrst"[it]}isch", "noun $it", "x$it", german.articles) }
            val others = List(500) { word("wort $it", "a much longer meaning of the word number $it") }
            val pick = german.ask(nouns[0], TrackKind.UNDERSTAND, pool = others + nouns).shouldBeInstanceOf<Exercise.Pick>()
            pick.options.forAll { it.startsWith("noun") shouldBe true }
        }

        test("a choice that is written in two ways appears once") {
            val item = word("die Lampe", "lamp").copy(extras = listOf(Extra(ARTICLE, "die", listOf("Die", "die", "der", "Der", "das"))))
            german.ask(item, TrackKind.FIELD, field = ARTICLE).shouldBeInstanceOf<Exercise.Pick>().options shouldBe
                listOf("die", "der", "das")
        }

        test("a value with a word of its own before it") {
            val nouns = listOf("mesa", "silla", "cama", "puerta").map { word("la $it", "$it meaning", "las ${it}s", spanish.articles) }
            val pick =
                spanish.ask(
                    nouns[0],
                    TrackKind.FIELD,
                    field = PLURAL,
                    pool =
                        nouns + word("la luz", "light", "las luces", spanish.articles),
                )
            pick.shouldBeInstanceOf<Exercise.Pick>().answer shouldBe "las mesas"
        }

        context("a word of the deck is no typo, however its letters are compared") {
            val words =
                listOf(
                    Triple("schließen", "schießen", null),
                    Triple("schießen", "schließen", null),
                    Triple("die Größen", "die Größe", null),
                    Triple("die Straßen", "die Gasse", "Straße"),
                    Triple("conﬁanzas", "casa", "conﬁanza"),
                    Triple("perﬁlar", "perﬁla", null),
                )
            for ((asked, other, form) in words) {
                test("$asked, $other, $form") {
                    val item = word(asked, "asked", form, german.articles)
                    val pool = german.pool + item + word(other, "other", null, german.articles)
                    val type = german.ask(item, TrackKind.RECALL, 3f, pool = pool).shouldBeInstanceOf<Exercise.Type>()
                    type.check(form ?: other.substringAfter(' ')) shouldBe Rating.AGAIN
                }
            }
        }

        context("a hostile deck takes no time and gives no endless options") {
            val asked = word("Lampe", "lamp", "Lampen")
            val decks =
                mapOf(
                    "long endings" to List(3_000) { word("Wort$it", "sense $it", "Wort$it" + "e".repeat(2_000 + it % 10)) },
                    "long values" to List(3_000) { word("a".repeat(290) + it, "sense $it", ("b" + "a".repeat(150)).repeat(20)) },
                    "just short enough" to List(3_000) { word("a".repeat(290) + it, "sense $it", ("b" + "a".repeat(148)).repeat(2)) },
                )
            for ((name, deck) in decks) {
                test(name) {
                    for (item in listOf(asked, deck[0])) {
                        val (exercise, time) =
                            measureTimedValue { german.ask(item, TrackKind.FIELD, field = PLURAL, pool = deck + asked) }
                        time shouldBeLessThan 2.seconds
                        (exercise as? Exercise.Pick)?.options.orEmpty().forAll { it.length shouldBeLessThanOrEqual 300 }
                    }
                }
            }
        }

        test("strange items get some exercise") {
            val texts = listOf("", "…", "+Akk", "()", "|", "der ", "a".repeat(20_000), "a,".repeat(10_000))
            for (front in texts) {
                for (back in texts) {
                    for (kind in TrackKind.entries) {
                        for (s90 in listOf(null, 5f, 50f)) {
                            val choices = listOf(Extra("B", front, listOf(front)), Extra("C", "", listOf("", "x")))
                            val item = word(front, back).copy(extras = choices + Extra("A", back, emptyList()))
                            for (field in listOf("A", "B", "C", "gone")) {
                                val exercise = german.ask(item, kind, s90, field)
                                if (exercise is Exercise.Type) exercise.accepted.forAll { exercise.check(it) shouldBe Rating.GOOD }
                            }
                        }
                    }
                }
            }
        }

        test("a big deck of long texts takes little time") {
            val pool = List(3_300) { word("wort $it " + "lang, ".repeat(1_000), "same, ".repeat(1_000) + it, "x$it") }
            val same = List(3_300) { word("wort $it", "same", "x") }
            measureTime {
                for (words in listOf(pool, same)) {
                    for (kind in TrackKind.entries) german.ask(words[0], kind, field = PLURAL, pool = words)
                }
            } shouldBeLessThan 2.seconds
        }
    })

private fun Exercise.Type.check(typed: String) = checkTyped(typed, this).rating

private suspend fun FunSpecContainerScope.rules(language: Language) {
    val noun = language.noun
    val stages = listOf(null, 0f, 2.9f, 3f, 20.9f, 21f, 300f)
    val new = stages.take(3)
    val learning = stages.subList(3, 5)
    val strong = stages.drop(5)

    test("understand") {
        for (s90 in new + learning) {
            val pick = language.ask(noun, TrackKind.UNDERSTAND, s90).shouldBeInstanceOf<Exercise.Pick>()
            pick.trackId shouldBe 1000 + noun.id
            pick.itemId shouldBe noun.id
            pick.prompt shouldBe noun.front
            pick.answer shouldBe noun.back
            pick.options shouldHaveSize 4
            pick.options.shouldBeUnique()
            pick.options shouldContain noun.back
            pick.sayFirst shouldBe (s90 in learning)
            pick.label shouldBe null
            language.ask(noun, TrackKind.UNDERSTAND, s90, canSpeak = false).shouldBeInstanceOf<Exercise.Pick>().sayFirst shouldBe false
        }
        for (s90 in strong) {
            language.ask(noun, TrackKind.UNDERSTAND, s90) shouldBe Exercise.Flip(1000 + noun.id, noun.id, noun.front, noun.back)
        }
    }

    test("recall") {
        for (s90 in new) {
            val pick = language.ask(noun, TrackKind.RECALL, s90).shouldBeInstanceOf<Exercise.Pick>()
            pick.prompt shouldBe noun.back
            pick.answer shouldBe noun.front
            pick.options shouldHaveSize 4
            pick.options shouldContain noun.front
            pick.sayFirst shouldBe false
        }
        for (s90 in learning + strong) {
            val type = language.ask(noun, TrackKind.RECALL, s90).shouldBeInstanceOf<Exercise.Type>()
            type.prompt shouldBe noun.back
            type.allowTypo shouldBe true
            type.check(noun.front) shouldBe Rating.GOOD
            type.check(language.bare) shouldBe Rating.GOOD
            for (article in language.articles - noun.extras[0].value + "le") type.check("$article ${language.bare}") shouldBe Rating.AGAIN
        }
    }

    test("options with and without a value before the word are never mixed") {
        for (item in language.pool.filter { it.kind == ItemKind.WORD }) {
            repeat(20) { seed ->
                val pick = language.ask(item, TrackKind.RECALL, seed = seed).shouldBeInstanceOf<Exercise.Pick>()
                pick.options.map { option -> language.articles.any { option.startsWith("$it ") } }.toSet() shouldHaveSize 1
            }
        }
    }

    test("a field to choose from") {
        for (s90 in stages) {
            language.ask(noun, TrackKind.FIELD, s90, ARTICLE) shouldBe
                Exercise.Pick(
                    1000 + noun.id,
                    noun.id,
                    language.bare,
                    language.articles,
                    noun.extras[0].value,
                    sayFirst = false,
                    label = ARTICLE,
                )
        }
    }

    test("a typed field") {
        val plural = noun.extras[1].value
        for (s90 in new) {
            val pick = language.ask(noun, TrackKind.FIELD, s90, PLURAL).shouldBeInstanceOf<Exercise.Pick>()
            pick.prompt shouldBe noun.front
            pick.answer shouldBe plural
            pick.options shouldHaveSize 4
            pick.label shouldBe PLURAL
        }
        for (s90 in learning + strong) {
            language.ask(noun, TrackKind.FIELD, s90, PLURAL) shouldBe
                Exercise.Type(1000 + noun.id, noun.id, noun.front, null, listOf(plural), allowTypo = false, label = PLURAL)
        }
    }

    test("gap") {
        val gap = language.gap.gap!!
        for (s90 in stages) {
            language.ask(language.gap, TrackKind.GAP, s90) shouldBe
                Exercise.Type(1000 + language.gap.id, language.gap.id, gap.sentence, gap.hint, listOf(gap.answer), allowTypo = false)
        }
        // A word's own gap comes from its example sentence.
        val word = noun.copy(gap = gap)
        language.ask(word, TrackKind.GAP, mode = Mode.FLIP) shouldBe
            Exercise.Flip(1000 + noun.id, noun.id, gap.sentence, language.gap.front)
        for (long in listOf("one two three four", "a".repeat(21))) {
            language.ask(noun.copy(gap = gap.copy(answer = long)), TrackKind.GAP).shouldBeInstanceOf<Exercise.Flip>()
        }
    }

    test("plain") {
        for (s90 in stages) {
            language.ask(noun, TrackKind.PLAIN, s90) shouldBe Exercise.Flip(1000 + noun.id, noun.id, noun.front, noun.back)
        }
    }

    test("flip mode only flips") {
        for (s90 in stages) {
            fun flip(
                kind: TrackKind,
                field: String = "",
            ) = language.ask(noun, kind, s90, field, Mode.FLIP)

            fun card(
                front: String,
                back: String,
                label: String? = null,
            ) = Exercise.Flip(1000 + noun.id, noun.id, front, back, label)
            flip(TrackKind.UNDERSTAND) shouldBe card(noun.front, noun.back)
            flip(TrackKind.RECALL) shouldBe card(noun.back, noun.front)
            flip(TrackKind.FIELD, ARTICLE) shouldBe card(language.bare, noun.extras[0].value, ARTICLE)
            flip(TrackKind.FIELD, PLURAL) shouldBe card(noun.front, noun.extras[1].value, PLURAL)
            flip(TrackKind.PLAIN) shouldBe card(noun.front, noun.back)
        }
    }

    test("no option shares a meaning with the answer") {
        val (one, other) = language.synonyms
        for ((asked, same) in listOf(one to other, other to one)) {
            repeat(50) { seed ->
                val meanings = language.ask(asked, TrackKind.UNDERSTAND, seed = seed).shouldBeInstanceOf<Exercise.Pick>()
                meanings.options shouldNotContainAnyOf listOf(same.back)
                val words = language.ask(asked, TrackKind.RECALL, seed = seed).shouldBeInstanceOf<Exercise.Pick>()
                words.options shouldNotContainAnyOf listOf(same.front)
            }
        }
    }

    test("no wrong option would be accepted as the answer") {
        val kinds = listOf(TrackKind.UNDERSTAND to "", TrackKind.RECALL to "", TrackKind.FIELD to ARTICLE, TrackKind.FIELD to PLURAL)
        for (item in language.pool.filter { it.kind == ItemKind.WORD }) {
            for ((kind, field) in kinds) {
                val pick = language.ask(item, kind, field = field) as? Exercise.Pick ?: continue
                (pick.options - pick.answer).forAll { isRight(it, pick.answer) shouldBe false }
            }
        }
        val amount = word("x", "y", "-e, -en")
        val values = listOf("-e", "-en", "-s", "-er").map { word("word $it", "b $it", it) }
        language.ask(amount, TrackKind.FIELD, field = PLURAL, pool = values).shouldBeInstanceOf<Exercise.Flip>()
    }

    test("the order of the pool changes nothing") {
        for (item in listOf(noun, language.synonyms.first)) {
            for ((kind, field) in listOf(TrackKind.UNDERSTAND to "", TrackKind.RECALL to "", TrackKind.FIELD to PLURAL)) {
                for (s90 in listOf(null, 3f)) {
                    repeat(10) { seed ->
                        language.ask(item, kind, s90, field, seed = seed, pool = language.pool.reversed()) shouldBe
                            language.ask(item, kind, s90, field, seed = seed)
                    }
                }
            }
        }
    }

    test("a word with two notes is right for both of its meanings") {
        val (front, plural) = language.homonym
        val first = word(front, "bank", plural, language.articles)
        val second = word(front, "bench", "${plural}x", language.articles)
        val synonym = word("${language.articles[1]} Sitz", "bench", "Sitze", language.articles)
        val pool = language.pool + first + second + synonym
        repeat(100) { seed ->
            val words = language.ask(synonym, TrackKind.RECALL, pool = pool, seed = seed).shouldBeInstanceOf<Exercise.Pick>()
            words.options shouldNotContainAnyOf listOf(front)
            val meanings = language.ask(first, TrackKind.UNDERSTAND, pool = pool, seed = seed).shouldBeInstanceOf<Exercise.Pick>()
            meanings.options shouldNotContainAnyOf listOf("bench")
            val plurals = language.ask(first, TrackKind.FIELD, field = PLURAL, pool = pool, seed = seed)
            plurals.shouldBeInstanceOf<Exercise.Pick>().options shouldNotContainAnyOf listOf("${plural}x")
        }
    }

    test("another word of the deck with the same meaning fits, too") {
        val (one, other) = language.synonyms
        val type = language.ask(one, TrackKind.RECALL, 3f).shouldBeInstanceOf<Exercise.Type>()
        val wanted = one.front.substringAfter(' ')
        for (typed in listOf(other.front, other.front.substringAfter(' '))) {
            checkTyped(typed, type) shouldBe Verdict(null, "That fits too. This one starts with “${wanted[0]}”.")
        }
        type.check(wanted) shouldBe Rating.GOOD
        type.check(noun.front) shouldBe Rating.AGAIN
        language.ask(noun, TrackKind.RECALL, 3f).shouldBeInstanceOf<Exercise.Type>().alsoFits shouldBe emptyList()
    }

    test("a form of the word or another word is no typo") {
        val (front, plural, similar) = language.nearlySame
        val item = word(front, "asked", plural, language.articles)
        val type = language.ask(item, TrackKind.RECALL, 3f, pool = language.pool + item + word(similar, "other", null, language.articles))
        type.shouldBeInstanceOf<Exercise.Type>()
        val article = front.substringBefore(' ')
        val word = front.substringAfter(' ')
        val otherWord = similar.substringAfter(' ')
        for (typed in listOf(plural, "$article $plural", similar, otherWord, "$article $otherWord")) type.check(typed) shouldBe Rating.AGAIN
        type.check(word.dropLast(2) + word.last()) shouldBe Rating.HARD
        type.check("$article ${word}x") shouldBe Rating.HARD
    }

    test("wrong values are made the way the deck makes right ones") {
        val nouns = language.made.map { (front, plural) -> word(front, "meaning of $front", plural, language.articles) }
        val asked = nouns[0]
        val seen = HashSet<String>()
        repeat(50) { seed ->
            val pick = language.ask(asked, TrackKind.FIELD, field = PLURAL, pool = nouns, seed = seed).shouldBeInstanceOf<Exercise.Pick>()
            pick.options shouldHaveSize 4
            pick.options shouldContain asked.extras[1].value
            pick.options.forAll { it.take(4) shouldBe asked.front.substringAfter(' ').take(4) }
            seen += pick.options
        }
        // None is another value that the word has.
        val taken = (seen - asked.extras[1].value).first()
        val withOther = asked.copy(extras = asked.extras + Extra("Other", taken, emptyList()))
        repeat(50) { seed ->
            val pick =
                language
                    .ask(
                        withOther,
                        TrackKind.FIELD,
                        field = PLURAL,
                        pool = nouns,
                        seed = seed,
                    ).shouldBeInstanceOf<Exercise.Pick>()
            pick.options shouldNotContainAnyOf listOf(taken)
        }
    }

    test("fewer than four options give a card to flip") {
        val few = language.pool.filter { it.extras.isNotEmpty() && it != noun }.take(2) + noun
        language.ask(noun, TrackKind.UNDERSTAND, pool = few) shouldBe Exercise.Flip(1000 + noun.id, noun.id, noun.front, noun.back)
        language.ask(noun, TrackKind.RECALL, pool = few) shouldBe Exercise.Flip(1000 + noun.id, noun.id, noun.back, noun.front)
        language.ask(noun, TrackKind.FIELD, field = PLURAL, pool = listOf(noun)) shouldBe
            Exercise.Flip(1000 + noun.id, noun.id, noun.front, noun.extras[1].value, PLURAL)
        language.ask(noun, TrackKind.FIELD, field = ARTICLE, pool = few).shouldBeInstanceOf<Exercise.Pick>()
    }

    test("a long answer is never typed") {
        val long = word("a".repeat(21), "long", "b".repeat(21), language.articles)
        for (item in listOf(language.sentence, long)) {
            language.ask(item, TrackKind.RECALL).shouldBeInstanceOf<Exercise.Pick>()
            for (s90 in learning + strong) {
                language.ask(item, TrackKind.RECALL, s90) shouldBe Exercise.Flip(1000 + item.id, item.id, item.back, item.front)
            }
        }
        language.ask(long, TrackKind.FIELD, 3f, PLURAL).shouldBeInstanceOf<Exercise.Flip>()
        val withBrackets = word("uno dos (tres cuatro) +cinco", "words")
        language.ask(withBrackets, TrackKind.RECALL, 3f).shouldBeInstanceOf<Exercise.Type>()
    }

    test("a field that is gone from the word gives a card to flip") {
        language.ask(noun, TrackKind.FIELD, field = "Gone") shouldBe Exercise.Flip(1000 + noun.id, noun.id, noun.front, noun.back)
        language.ask(noun, TrackKind.GAP) shouldBe Exercise.Flip(1000 + noun.id, noun.id, noun.front, noun.back)
    }

    test("options and their places depend on chance only") {
        val picks = List(30) { language.ask(noun, TrackKind.UNDERSTAND, seed = it).shouldBeInstanceOf<Exercise.Pick>() }
        picks.map { it.options.indexOf(it.answer) }.toSet() shouldContainExactlyInAnyOrder setOf(0, 1, 2, 3)
        picks.map { it.options.toSet() }.toSet().size shouldNotBe 1
        language.ask(noun, TrackKind.UNDERSTAND, seed = 7) shouldBe language.ask(noun, TrackKind.UNDERSTAND, seed = 7)
    }
}

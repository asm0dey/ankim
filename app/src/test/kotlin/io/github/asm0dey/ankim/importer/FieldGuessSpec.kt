package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.ExtraField
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.PastReview
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.spec.style.scopes.FunSpecContainerScope
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

// All decks are made up.

private class TestDeck(
    val type: AnkiNoteType,
    val notes: List<AnkiNote>,
) {
    fun guess() = guessMapping(type, notes.asSequence())

    fun items() = guess().let { mapping -> notes.flatMap { mapNote(it, type, mapping) } }
}

private fun deck(
    type: AnkiNoteType,
    rows: List<List<String>>,
) = TestDeck(type, rows.map { note(*it.toTypedArray()) })

private fun table(text: String) = text.trimIndent().lines().map { line -> line.split(',').map(String::trim) }

private fun mapping(
    word: String,
    meaning: String?,
    vararg extras: ExtraField,
    isWords: Boolean = true,
    example: String? = null,
    note: String? = null,
    audio: String? = null,
    image: String? = null,
) = NoteMapping("5", isWords, word, meaning, extras.toList(), example, note, audio, image)

private fun choice(
    name: String,
    vararg options: String,
    beforeWord: Boolean = false,
) = ExtraField(name, options.toList(), beforeWord, emptyList())

private fun typed(
    name: String,
    vararg ignored: String,
) = ExtraField(name, emptyList(), false, ignored.toList())

/** In the shape of the user's word list. */
private val german =
    deck(
        noteType(
            listOf("Word", "ArticleDisplay", "ArticleClass", "Plural", "Translation", "Example", "Image", "Audio"),
            """{{Image}}
                <div><span class="article-{{ArticleDisplay}}">{{ArticleDisplay}}</span>{{#ArticleDisplay}} {{/ArticleDisplay}}{{Word}}</div>
                {{#Plural}}<div style="font-size:15px">pl: {{Plural}}</div>{{/Plural}}<div>{{Audio}}</div>""" to
                """{{FrontSide}}<hr><div>{{Translation}}</div>{{#Example}}<div>{{Example}}</div>{{/Example}}
                <a href="https://example.org/?slug={{ArticleClass}}&amp;x=1">more</a>""",
        ),
        table(
            """
            Abend, der, Abende, вечер
            ab|biegen, , , поворачивать
            Lampe, die, Lampen, лампа
            leise, , , тихий
            Bargeld, das, kein Pl., наличные
            Kosten, die, nur Pl., расходы
            Tasse, die, Tassen, чашка
            denken an +Akk, , , думать о
            Messer, das, Messer, нож
            Milch, die, kein Pl., молоко
            Eltern, die, nur Pl., родители
            Kampf, der, Kämpfe, борьба
            sich freuen über +Akk, , , радоваться
            Regen, der, kein Pl., дождь
            Tür, die, Türen, дверь
            Ferien, die, nur Pl., каникулы
            Garten, der, Gärten, сад
            manchmal, , , иногда
            Musik, die, kein Pl., музыка
            Reihe, die, Reihen, ряд
            Leute, die, nur Pl., люди
            Brücke, die, Brücken, мост
            Obst, das, kein Pl., фрукты
            Bild, das, Bilder, картина
            müde, , , усталый
            Daten, die, nur Pl., данные
            Löffel, der, Löffel, ложка
            gehen, , , идти
            Bruder, der, Brüder, брат
            Lied, das, Lieder, песня
            """,
        ).map { (word, article, plural, translation) ->
            val slug = word.lowercase().substringBefore(" +").filter { it.isLetter() || it == ' ' }
            val example = "Hier siehst du ${word.lowercase()} im Satz.<br>Это предложение.<br>[sound:satz_$slug.mp3]"
            listOf(
                word,
                article,
                slug,
                plural,
                translation,
                example,
                "<img src=\"$slug.jpg\">",
                "[sound:$slug.mp3][sound:silence.wav]",
            )
        },
    )
private val germanMapping =
    mapping(
        "Word",
        "Translation",
        choice("ArticleDisplay", "die", "der", "das", beforeWord = true),
        typed("Plural", "kein Pl.", "nur Pl."),
        example = "Example",
        audio = "Audio",
        image = "Image",
    )

private val spanish =
    deck(
        noteType(
            listOf("No", "English", "Gender", "Spanish", "Sentence Sound", "Sound"),
            "{{No}} {{#Gender}}<i>{{Gender}}</i> {{/Gender}}<b>{{Spanish}}</b>{{Sound}}" to "$ANSWER{{English}}{{Sentence Sound}}",
            "{{English}}" to "$ANSWER{{Gender}} {{Spanish}}",
        ),
        table(
            """
            el, amigo|amiga, friend
            la, casa, house
            el, perro, dog
            la, mesa, table
            el, libro, book
            la, silla, chair
            , comer, to eat
            el, agua, water
            la, mano, hand
            el, coche, car
            la, noche, night
            el, árbol, tree
            , beber, to drink
            la, puerta, door
            el, zapato, shoe
            la, leche, milk
            el, sol, sun
            la, luna, moon
            el, vino, wine
            la, flor, flower
            el, gato, cat
            , feliz, happy
            el, queso, cheese
            el, día, day
            """,
        ).mapIndexed { at, (article, word, meaning) ->
            listOf("$at", meaning, article, word, "[sound:s_$word.mp3]", "[sound:$word.mp3]")
        },
    )
private val spanishMapping = mapping("Spanish", "English", choice("Gender", "el", "la", beforeWord = true), audio = "Sound")

private val russian =
    deck(
        noteType(listOf("Bare", "Stressed", "Gender", "English"), "{{Stressed}}" to "$ANSWER({{Gender}}) {{English}}"),
        table(
            """
            соба́ка, f, dog
            ко́шка, f, cat
            молоко́, n, milk
            го́род, m, city
            окно́, n, window
            де́рево, n, tree
            рука́, f, hand
            нога́, f, leg
            голова́, f, head
            вода́, f, water
            кни́га, f, book
            у́лица, f, street
            ма́сло, n, butter
            мо́ре, n, sea
            сло́во, n, word
            ме́сто, n, place
            ве́чер, m, evening
            ка́мень, m, stone
            у́гол, m, corner
            го́лос, m, voice
            """,
        ).map { (word, gender, meaning) -> listOf(word.replace("\u0301", ""), word, gender, meaning) },
    )
private val russianMapping = mapping("Stressed", "English", choice("Gender", "f", "n", "m"))

private val japanese =
    deck(
        noteType(
            listOf("Expression", "Furigana", "Reading", "Meaning", "Sentence"),
            "{{Expression}}" to "$ANSWER{{furigana:Furigana}}<br>{{Meaning}}<br>{{Reading}}<br>{{Sentence}}",
        ),
        table(
            """
            食べる, 食[た]べる, たべる, to eat, 毎日ご飯を食べます。
            犬, 犬[いぬ], いぬ, dog, 犬が庭にいます。
            山, 山[やま], やま, mountain, あの山は高いです。
            水, 水[みず], みず, water, 水を飲みたいです。
            飲む, 飲[の]む, のむ, to drink, お茶を飲みましょう。
            ここ, ここ, ここ, here, ここに座ってください。
            学校, 学校[がっこう], がっこう, school, 学校へ行きます。
            友達, 友達[ともだち], ともだち, friend, 友達と話しました。
            私, 私[わたし], わたし, I, 私は学生です。
            見る, 見[み]る, みる, to see, 映画を見ました。
            """,
        ),
    )
private val japaneseMapping = mapping("Expression", "Meaning", typed("Reading"), example = "Sentence")

/** Sentences, the same in kana, and explanations: nothing here has spaces. */
private val japaneseSentences =
    deck(
        noteType(
            listOf("Sentence", "Kana", "English", "Grammar"),
            "{{Sentence}}" to "$ANSWER{{English}}<br>{{Kana}}<br>{{Grammar}}",
        ),
        table(
            """
            毎朝七時に起きて朝ご飯を食べます。, まいあさしちじにおきてあさごはんをたべます。, I get up at seven and eat breakfast.
            週末は友達と映画を見に行きました。, しゅうまつはともだちとえいがをみにいきました。, I went to see a film with friends.
            駅の前に新しい喫茶店ができました。, えきのまえにあたらしいきっさてんができました。, A new café opened by the station.
            兄は大学で日本の歴史を勉強している。, あにはだいがくでにほんのれきしをべんきょうしている。, My brother studies Japanese history.
            雨が降っているから傘を持って行こう。, あめがふっているからかさをもっていこう。, It is raining so take an umbrella.
            この本は難しくて最後まで読めなかった。, このほんはむずかしくてさいごまでよめなかった。, This book was too hard to finish.
            """,
        ).mapIndexed { at, row ->
            val point = listOf("動詞のて形", "目的を表す助詞", "場所を表す助詞", "進行を表す形", "理由を表す接続", "可能を表す形")[at]
            row + "ここでは${point}が使われていて、日常の会話でも文章でもとてもよく出てくるので、例文と一緒に覚えておくと役に立ちます。"
        },
    )
private val japaneseSentencesMapping = mapping("Sentence", "English", note = "Grammar")

private val twoFields =
    deck(noteType(listOf("Front", "Back"), "{{Front}}" to "$ANSWER{{Back}}"), table("talo, house\nkoira, dog\nkissa, cat"))
private val twoFieldsMapping = mapping("Front", "Back")

// The five note types of the user's grammar deck, in shape.

private val verbs =
    deck(
        noteType(
            listOf("Infinitive", "Past", "Participle", "Helper", "Meaning", "AudioInf", "AudioForms"),
            "<div>{{Infinitive}}</div><div>{{AudioInf}}</div><div>{{Meaning}}</div>" to
                """<div>{{Infinitive}}</div><hr><table><tr><td>Past:</td><td>{{Past}}</td></tr>
                <tr><td>Participle:</td><td>{{Helper}} {{Participle}}</td></tr></table>{{AudioForms}}{{Meaning}}""",
        ),
        table(
            """
            sein, war, gewesen, ist, to be
            haben, hatte, gehabt, hat, to have
            gehen, ging, gegangen, ist, to go
            sehen, sah, gesehen, hat, to see
            essen, aß, gegessen, hat, to eat
            trinken, trank, getrunken, hat, to drink
            schreiben, schrieb, geschrieben, hat, to write
            lesen, las, gelesen, hat, to read
            laufen, lief, gelaufen, ist, to run
            finden, fand, gefunden, hat, to find
            geben, gab, gegeben, hat, to give
            nehmen, nahm, genommen, hat, to take
            kommen, kam, gekommen, ist, to come
            sprechen, sprach, gesprochen, hat, to speak
            schlafen, schlief, geschlafen, hat, to sleep
            fliegen, flog, geflogen, ist, to fly
            singen, sang, gesungen, hat, to sing
            helfen, half, geholfen, hat, to help
            denken, dachte, gedacht, hat, to think
            wissen, wusste, gewusst, hat, to know
            fallen, fiel, gefallen, ist, to fall
            tragen, trug, getragen, hat, to carry
            """,
        ).map { it + listOf("[sound:${it[0]}.mp3]", "[sound:${it[0]}_forms.mp3]") },
    )

/** 60 sentences with their translations. Many start with the same letter in both languages. */
private val sentences =
    table(
        "Ich sehe, I see\nWir kaufen, We are buying\nSie sucht, She is looking for\nEr braucht heute, Today he needs\nHast du, Do you have",
    ).flatMap { (german, english) ->
        table(
            """
            den Apfel, the apple
            das Brot, the bread
            die Lampe, the lamp
            einen Tisch, a table
            eine Tasse, a cup
            das Buch, the book
            meinen Schlüssel, my key
            ein Fahrrad, a bicycle
            die Zeitung, the newspaper
            einen Mantel, a coat
            seine Tasche, his bag
            Milch, milk
            """,
        ).map { (what, translation) -> "$german $what." to "$english $translation." }
    }

/** The same on [notes] sentences in a row. */
private fun explanation(
    at: Int,
    notes: Int,
) = "<p>Rule ${at / notes}: the <strong>direct object</strong> takes the accusative, and only the masculine article changes there.</p>\n" +
    "<table><tr><th>m</th><th>f</th></tr>\n<tr><td>den</td><td>die</td></tr></table>"

private fun sentenceDeck(
    type: AnkiNoteType,
    fields: (Int, String, String, String) -> List<String>,
) = deck(type, sentences.mapIndexed { at, (german, english) -> fields(at, german, english, "[sound:$at.mp3]") })

private val clozes =
    sentenceDeck(
        noteType(
            listOf("Text", "English", "Audio", "Grammar"),
            "<div>{{cloze:Text}}</div><div>{{Audio}}</div>" to "<div>{{cloze:Text}}</div>{{Audio}}{{English}}<hr>{{Grammar}}",
            isCloze = true,
        ),
    ) { at, german, english, audio ->
        listOf(
            german.replaceFirst(Regex(" (\\w+) "), " {{c1::$1}} "),
            english,
            audio,
            explanation(at, 10),
        )
    }

private val toSentence =
    sentenceDeck(
        noteType(
            listOf("English", "German", "Audio", "Grammar"),
            "{{English}}" to "{{English}}<hr><div>{{German}}</div><div>{{Audio}}</div><div>{{Grammar}}</div>",
        ),
    ) { at, german, english, audio -> listOf(english, german, audio, explanation(at, 10)) }

private val listening =
    sentenceDeck(
        noteType(
            listOf("Audio", "German", "English", "Grammar"),
            "{{Audio}}<div>Listen and translate</div>" to "{{Audio}}<hr>{{German}}<br>{{English}}<div>{{Grammar}}</div>",
        ),
    ) { at, german, english, audio -> listOf(audio, german, english, explanation(at, 10)) }

private val toMeaning =
    sentenceDeck(
        noteType(
            listOf("German", "English", "Audio", "Context"),
            "{{German}}<div>{{Audio}}</div>" to "{{German}}{{Audio}}<hr>{{English}}<div>{{Context}}</div>",
        ),
    ) { at, german, english, audio -> listOf(german, english, audio, explanation(at, 5)) }

private val tag = Regex("""\{\{([#^/]?(?:\w+:)*)([^{}]+)\}\}""")

/** The same deck with the fields called A, B, C and so on. */
private fun TestDeck.renamed(): TestDeck {
    val names = type.newNames()

    fun rename(template: String) =
        template.replace(tag) {
            val (before, name) = it.destructured
            "{{$before${names[name] ?: name}}}"
        }
    val templates = type.templates.map { it.copy(question = rename(it.question), answer = rename(it.answer)) }
    return TestDeck(type.copy(fields = names.values.toList(), templates = templates), notes)
}

private fun AnkiNoteType.newNames() = fields.withIndex().associate { (at, name) -> name to "${'A' + at}" }

private fun NoteMapping.renamed(names: Map<String, String>) =
    copy(
        wordField = names.getValue(wordField),
        meaningField = meaningField?.let(names::getValue),
        extraFields = extraFields.map { it.copy(name = names.getValue(it.name)) },
        exampleField = exampleField?.let(names::getValue),
        noteField = noteField?.let(names::getValue),
        audioField = audioField?.let(names::getValue),
        imageField = imageField?.let(names::getValue),
    )

private suspend fun FunSpecContainerScope.guesses(
    name: String,
    deck: TestDeck,
    mapping: NoteMapping,
) {
    test(name) { deck.guess() shouldBe mapping }
    test("$name, whatever the order of its notes") {
        for (seed in 1..3) TestDeck(deck.type, deck.notes.shuffled(Random(seed))).guess() shouldBe mapping
    }
    test("$name, with fields called A, B, C") { deck.renamed().guess() shouldBe mapping.renamed(deck.type.newNames()) }
}

/** A made-up word for each number. */
private fun name(number: Int) = "$number".map { "bdfgklmnrt"[it - '0'] + "a" }.joinToString("") + "s"

/** Has nothing in common with [name]. */
private fun other(number: Int) = name(number).replace('a', 'o')

/** 100 notes with a word, a meaning and a third field, which the answer shows. */
private fun third(value: (Int) -> String): NoteMapping {
    val type = noteType(listOf("A", "B", "C"), "{{A}}" to "{{B}} {{C}}")
    return guessMapping(type, (0 until 100).asSequence().map { note(name(it), "the ${other(it)}", value(it)) })
}

class FieldGuessSpec :
    FunSpec({
        context("finds the fields of") {
            guesses("a German word list", german, germanMapping)
            guesses("a Spanish deck", spanish, spanishMapping)
            guesses("a Russian deck", russian, russianMapping)
            guesses("a Japanese deck", japanese, japaneseMapping)
            guesses("Japanese sentences", japaneseSentences, japaneseSentencesMapping)
            guesses("a deck with two fields", twoFields, twoFieldsMapping)
            val forms = arrayOf(typed("Past"), choice("Helper", "hat", "ist"), typed("Participle"))
            guesses("irregular verbs", verbs, mapping("Infinitive", "Meaning", *forms, audio = "AudioInf"))
            guesses("cloze sentences", clozes, mapping("Text", "English", isWords = false, note = "Grammar", audio = "Audio"))
            guesses("meaning to sentence", toSentence, mapping("German", "English", note = "Grammar", audio = "Audio"))
            guesses("listening", listening, mapping("German", "English", note = "Grammar", audio = "Audio"))
            guesses("sentence to meaning", toMeaning, mapping("German", "English", note = "Context", audio = "Audio"))
        }

        test("the guess fits the notes it was made from") {
            german.items().first { it.front == "der Abend" }.extras shouldBe
                listOf(Extra("ArticleDisplay", "der", listOf("die", "der", "das")), Extra("Plural", "Abende", emptyList()))
            german
                .items()
                .first { it.front == "die Milch" }
                .extras
                .map { it.name } shouldBe listOf("ArticleDisplay")
            german
                .items()
                .first { it.front == "ab|biegen" }
                .extras
                .shouldBeEmpty()
            spanish.items().first().run { front to back } shouldBe ("el amigo|amiga" to "friend")
            russian.items().first().run { front to extras } shouldBe ("соба́ка" to listOf(Extra("Gender", "f", listOf("f", "n", "m"))))
            japanese.items().first().extras shouldBe listOf(Extra("Reading", "たべる", emptyList()))
            verbs.items().map { it.kind } shouldBe verbs.notes.map { ItemKind.WORD }
            clozes.items().map { it.kind }.toSet() shouldBe setOf(ItemKind.GAP)
            for (deck in listOf(toSentence, listening, toMeaning)) {
                deck.items().map { Triple(it.kind, it.front, it.back) } shouldBe
                    sentences.map { (german, english) -> Triple(ItemKind.WORD, german, english) }
                deck.items().first().note shouldBe
                    "Rule 0: the direct object takes the accusative, and only the masculine article changes there.\nm\tf\nden\tdie"
            }
        }

        context("word and meaning") {
            test("follow the template, not the order of the fields") {
                val type = noteType(listOf("A", "B", "C"), "{{C}}" to "{{FrontSide}} {{B}} {{A}}")
                val rows = sequenceOf(note("note one", "dog", "perro"), note("note two", "cat", "gato"))
                guessMapping(type, rows).run { wordField to meaningField } shouldBe ("C" to "B")
            }
            test("a recording on the answer makes its only text the word") {
                fun guess(
                    question: String,
                    answer: String,
                    rows: String,
                ): Pair<String, String?> {
                    val type = noteType(listOf("A", "B", "C", "Sound"), question to answer)
                    val notes = table(rows).map { (a, b, c) -> note(a, b, c, "[sound:$a.mp3]") }
                    return guessMapping(type, notes.asSequence()).run { wordField to meaningField }
                }
                val nouns =
                    "Abend, evening, Abende\nLampe, lamp, Lampen\nTür, door, Türen\nKampf, fight, Kämpfe\n" +
                        "müde, tired, \nleise, quiet, \ngern, gladly, "
                guess("{{A}}", "{{B}}<br>{{C}}<br>{{Sound}}", nouns) shouldBe ("A" to "B")
                guess("{{A}}", "{{B}}<br>{{C}}<br>{{Sound}}", nouns.lines().take(4).joinToString("\n")) shouldBe ("A" to "B")
                val readings = "犬, dog, いぬ\n山, mountain, やま\n水, water, みず"
                guess("{{A}}", "{{B}}<br>{{C}}<br>{{Sound}}", readings) shouldBe ("A" to "B")
                guess("{{B}}", "{{A}}<br>{{Sound}}", nouns) shouldBe ("A" to "B")
                val examples =
                    "Hund, dog, Der Hund bellt sehr laut.\nTür, door, Bitte mach die Tür zu.\n" +
                        "Brot, bread, Wir kaufen heute Brot im Laden."
                guess("{{B}}", "{{A}}<br>{{C}}<br>{{Sound}}", examples) shouldBe ("A" to "B")
            }
            test("a number, a comment, a link or a hidden field is neither") {
                val type =
                    noteType(
                        listOf("Hidden", "Nr", "A", "B"),
                        """<!-- {{B}} --><a href="{{Hidden}}">{{Nr}}</a> {{A}} {{type:B}}""" to "{{Nr}} {{A}} {{B}}",
                    )
                val rows = sequenceOf(note("x", "1", "perro", "dog"), note("y", "2", "gato", "cat"))
                guessMapping(type, rows).run { wordField to meaningField } shouldBe ("A" to "B")
            }
            test("a label that repeats is not the word, however small the deck") {
                val type = noteType(listOf("A", "B", "C"), "{{A}} {{B}}" to "{{C}}")
                val rows = listOf("el perro dog", "la casa house", "el gato cat", "la mesa table", "el sol sun")
                val mapping = guessMapping(type, rows.asSequence().map { note(*it.split(' ').toTypedArray()) })
                mapping.run { wordField to meaningField } shouldBe ("B" to "C")
            }
            test("a field that most notes leave empty is neither") {
                val type = noteType(listOf("Hint", "A", "Tip", "B"), "{{#Hint}}{{Hint}}{{/Hint}}{{A}}" to "{{Tip}} {{B}}")
                val rows = List(10) { note(if (it == 0) "a hint" else "", name(it), if (it < 8) "tip ${other(it)}" else "", other(it)) }
                guessMapping(type, rows.asSequence()).run { wordField to meaningField } shouldBe ("A" to "B")
            }
            test("a form of the word is not the meaning") {
                val type = noteType(listOf("A", "B", "C"), "{{A}} {{B}}" to "{{C}}")
                val rows = listOf("man men мужчина", "foot feet нога", "mouse mice мышь", "goose geese гусь")
                guessMapping(type, rows.asSequence().map { note(*it.split(' ').toTypedArray()) }).meaningField shouldBe "C"
            }
            test("a language much like the other is still the meaning") {
                val rows = sequenceOf(note("noche", "noite"), note("casa", "casa"), note("puerta", "porta"))
                guessMapping(twoFields.type, rows) shouldBe twoFieldsMapping
            }
            test("an example is not the meaning, and its recording doesn't make it the word") {
                val type = noteType(listOf("A", "B", "C", "D"), "{{A}}" to "{{B}}{{C}}{{D}}")
                val rows =
                    (0 until 10).asSequence().map {
                        note(name(it), "Yesterday we saw ${name(it)} here.", "[sound:$it.mp3]", other(it))
                    }
                guessMapping(type, rows) shouldBe mapping("A", "D", example = "B", audio = "C")
            }
            test("a card without a meaning is a plain card") {
                val rows = (0 until 60).asSequence().map { note(name(it), listOf("der", "die", "das")[it % 3]) }
                guessMapping(twoFields.type, rows).run { Triple(isWords, wordField, meaningField) } shouldBe Triple(false, "Front", null)
            }
            test("pairs of sentences are words in scripts without spaces too") {
                val type = noteType(listOf("English", "Sentence"), "{{English}}" to "{{Sentence}}")
                guessMapping(type, japaneseSentences.notes.asSequence().map { note(it.fields[2], it.fields[0]) }) shouldBe
                    mapping("English", "Sentence")
            }
            test("rare letters are letters") {
                val rows = sequenceOf(note("𠮟る", "to scold"), note("𩸽", "𐐷𐐲"), note("𐌲𐌿𐌸", "god"))
                guessMapping(twoFields.type, rows) shouldBe twoFieldsMapping
            }
            test("sums, questions and cloze notes are not words, sentence pairs are") {
                fun isWords(
                    front: String,
                    back: String,
                ) = guessMapping(twoFields.type, sequenceOf(note(front, back))).isWords
                isWords("7 × 8", "56") shouldBe false
                isWords("Which of these rivers is the longest one?", "the Nile") shouldBe false
                isWords("Ich helfe ___ Mann.", "dem") shouldBe false
                isWords("perro", "dog") shouldBe true
                isWords("Kannst du mir bitte kurz helfen?", "Could you please help me?") shouldBe true
                val cloze = noteType(listOf("A", "B"), "{{cloze:A}}" to "{{B}}", isCloze = true)
                guessMapping(cloze, sequenceOf(note("a", "b"))).isWords shouldBe false
            }
            test("copes with a type without notes, templates or a second field") {
                guessMapping(german.type, emptySequence()).isWords shouldBe false
                guessMapping(noteType(listOf("A", "B")), sequenceOf(note("perro", "dog"))).run { wordField to meaningField } shouldBe
                    ("A" to "B")
                guessMapping(noteType(listOf("Only"), "{{Only}}" to ""), sequenceOf(note("a"))).isWords shouldBe false
                guessMapping(noteType(emptyList()), emptySequence()).isWords shouldBe false
            }
            test("notes of other types don't count") {
                val others = List(50) { note("$it", "$it").copy(noteTypeId = 6) }
                guessMapping(twoFields.type, (others + twoFields.notes).asSequence()) shouldBe twoFieldsMapping
            }
        }

        context("a choice field") {
            fun options(value: (Int) -> String) = third(value).extraFields.map { it.options }
            test("has at most 12 values") {
                options { "kind ${name(it % 12)}" }.single().size shouldBe 12
                options { "kind ${name(it % 13)}" }.shouldBeEmpty()
            }
            test("has values of at most 3 words") {
                options { "kind of ${name(it % 4)}" }.single().size shouldBe 4
                options { "a kind of ${name(it % 4)}" }.shouldBeEmpty()
            }
            test("has values on 5 notes or more on average, on 20 notes or more") {
                options { if (it < 20) name(it % 4) else "" }.single().size shouldBe 4
                options { if (it < 19) name(it % 3) else "" }.shouldBeEmpty()
                options { if (it < 24) name(it % 5) else "" }.shouldBeEmpty()
            }
            withData(
                nameFn = { it.first },
                "a remark" to { at: Int -> if (at == 7) "der (in Austria also das)" else null },
                "a long value" to { at: Int -> if (at == 7) "x".repeat(120) else null },
                "ten typos" to { at: Int -> if (at % 300 == 7) "typo${name(at)}" else null },
            ) { (_, odd) ->
                val type = noteType(listOf("A", "B", "C", "D"), "{{C}} {{A}}" to "{{B}} {{D}}")
                val rows =
                    (0 until 3000).map { at ->
                        val article =
                            odd(at) ?: if (at % 6 < 3) {
                                "die"
                            } else if (at % 6 < 5) {
                                "der"
                            } else {
                                "das"
                            }
                        note(name(at), "the ${other(at)}", article, "a rule about nouns, number ${at / 100}")
                    }
                val mapping = guessMapping(type, rows.asSequence())
                mapping shouldBe mapping("A", "B", choice("C", "die", "der", "das", beforeWord = true), note = "D")
                val word = mapNote(rows[7], type, mapping).single()
                word.front shouldBe "${odd(7)} ${name(7)}"
                word.extras.shouldBeEmpty()
            }
            test("keeps a rare option of a small deck") {
                options {
                    if (it < 12) {
                        "f"
                    } else if (it < 20) {
                        "m"
                    } else if (it < 23) {
                        "n"
                    } else {
                        ""
                    }
                }.single() shouldBe listOf("f", "m", "n")
            }
            test("puts options used equally often in the order of the alphabet") {
                options { listOf("m", "f", "n")[it % 3] }.single() shouldBe listOf("m", "f", "n")
                options { if (it == 0) "" else listOf("m", "f", "n")[it % 3] }.single() shouldBe listOf("f", "m", "n")
            }
            test("has something to choose from") {
                options { "y" }.shouldBeEmpty()
            }
            test("has the most frequent value first") {
                options {
                    if (it < 20) {
                        "rare"
                    } else if (it < 50) {
                        "some"
                    } else {
                        "most"
                    }
                } shouldBe listOf(listOf("most", "some", "rare"))
            }
            test("is before the word only with nothing visible in between") {
                fun beforeWord(question: String): Boolean {
                    val type = noteType(listOf("A", "B", "C", "D"), question to "{{B}}")
                    val rows = (0 until 40).asSequence().map { note(name(it), "x ${other(it)}", if (it % 2 == 0) "un" else "une", "$it") }
                    return guessMapping(type, rows).extraFields.single().beforeWord
                }
                beforeWord("{{#C}}<i>{{C}}</i>&nbsp;{{/C}}<!-- x --><b class='{{D}}'>{{A}}</b>") shouldBe true
                beforeWord("<div>{{C}}</div>{{A}}") shouldBe true
                beforeWord("{{C}}: {{A}}") shouldBe false
                beforeWord("{{C}} {{D}} {{A}}") shouldBe false
                beforeWord("{{A}} {{C}}") shouldBe false
                beforeWord("{{A}}") shouldBe false
            }
        }

        context("a typed field") {
            fun typed(value: (Int) -> String) = third(value).extraFields.singleOrNull()
            test("has at most 3 words") {
                typed { "die ${other(it)} hier" }?.options shouldBe emptyList()
                typed { "die ${other(it)} sind hier" } shouldBe null
            }
            test("is filled in on a fifth of the notes") {
                typed { if (it < 20) "${name(it)}en" else "" }?.name shouldBe "C"
                typed { if (it < 19) "${name(it)}en" else "" } shouldBe null
            }
            test("ignores what is on 5 notes or more") {
                typed {
                    if (it < 5) {
                        "none"
                    } else if (it < 9) {
                        "few"
                    } else {
                        "${name(it)}en"
                    }
                }?.ignored shouldBe listOf("none")
            }
            test("may have a filler on most notes") {
                typed { if (it < 60) "-" else "${name(it)}en" }?.ignored shouldBe listOf("-")
            }
            test("has mostly different values with letters in them") {
                typed { "group ${name(it / 3)}" } shouldBe null
                typed { "group ${name(it / 6)}" } shouldBe null
                typed { "${it + 1000}" } shouldBe null
            }
            test("is not the word in another spelling") {
                typed { name(it).uppercase() } shouldBe null
                typed { name(it).toList().joinToString("|") } shouldBe null
                typed { name(it).replace("a", "á") } shouldBe null
                typed { "${name(it)}[${name(it + 1)}]" } shouldBe null
            }
            test("can differ from the word in a vowel sign alone") {
                val type = noteType(listOf("A", "B", "C"), "{{A}}" to "{{B}} {{C}}")
                val rows =
                    listOf(
                        "लड़का boy लड़के",
                        "कमरा room कमरे",
                        "बेटा son बेटे",
                    ).asSequence().map { note(*it.split(' ').toTypedArray()) }
                guessMapping(type, rows).extraFields.map { it.name } shouldBe listOf("C")
            }
        }

        context("a note field") {
            test("repeats, or usually has over 12 words") {
                val twelve = "one two three four five six seven eight nine ten eleven"
                third { "$twelve ${other(it)} more" }.noteField shouldBe "C"
                third { "$twelve ${other(it)}" }.noteField shouldBe null
                third { "a rule about ${other(it / 4)}" }.noteField shouldBe "C"
            }
            test("is the longest of several") {
                val type = noteType(listOf("A", "B", "C", "D"), "{{A}}" to "{{B}} {{C}} {{D}}")
                val rows =
                    (0 until 40).asSequence().map {
                        note(
                            name(it),
                            other(it),
                            "topic ${it / 2}",
                            "a rule about it, number ${it / 4}",
                        )
                    }
                guessMapping(type, rows).noteField shouldBe "D"
            }
            test("is the only other field of a cloze type, whatever it holds") {
                val cloze = noteType(listOf("A", "B", "C"), "{{cloze:B}}{{C}}" to "{{cloze:B}} {{A}}", isCloze = true)
                guessMapping(cloze, sequenceOf(note("why", "a {{c1::b}}", "[sound:b.mp3]"))) shouldBe
                    mapping("B", null, isWords = false, note = "A", audio = "C")
                guessMapping(cloze, sequenceOf(note("", "a {{c1::b}}", "[sound:b.mp3]"))).noteField shouldBe "A"
            }
            test("is never a field with gaps") {
                val type =
                    noteType(
                        listOf("T1", "T2", "Extra"),
                        "{{cloze:T1}}<br>{{cloze:T2}}" to "{{cloze:T1}}<br>{{cloze:T2}}<br>{{Extra}}",
                        isCloze = true,
                    )
                val row =
                    note(
                        "Ich {{c1::sehe}} dich.",
                        "Du {{c2::siehst::sehen}} mich.",
                        "seeing",
                    ).copy(cards = listOf(card(0), card(1, PastReview(3, 0f))))
                val mapping = guessMapping(type, sequenceOf(row))
                mapping shouldBe mapping("T1", null, isWords = false, note = "Extra")
                val (first, second) = mapNote(row, type, mapping)
                first.gap?.sentence shouldBe "Ich […] dich.\nDu siehst mich."
                second.gap?.sentence shouldBe "Ich sehe dich.\nDu […] mich."
                second.histories.keys shouldBe setOf(TrackKind.GAP)
                listOf(first, second).map { it.note } shouldBe listOf("seeing", "seeing")
            }
            test("of a cloze type gets all that is left, and the meaning is not the solution") {
                val type =
                    noteType(
                        listOf("Text", "Source", "Full", "English", "Why"),
                        "{{cloze:Text}}" to "{{cloze:Text}}<hr>{{Full}}<br>{{English}}<br>{{Why}}<br>{{Source}}",
                        isCloze = true,
                    )
                val rows =
                    listOf(
                        note("{{c1::Wir}} gehen heim.", "book one", "Wir gehen heim.", "The group walks home.", "a pronoun"),
                        note("{{c1::Sie}} singt gern.", "book two", "Sie singt gern.", "Her hobby is music.", "another pronoun"),
                    )
                val mapping = guessMapping(type, rows.asSequence())
                mapping.run { wordField to meaningField } shouldBe ("Text" to "English")
                mapNote(rows[0], type, mapping).single().note shouldBe "Wir gehen heim.\na pronoun\nbook one"
            }
        }

        context("example, sound and picture") {
            test("an example mostly holds a form of the word") {
                third { "Yesterday we saw ${name(it).dropLast(1)}en here." }.exampleField shouldBe "C"
                third { if (it % 3 == 0) "Yesterday we saw ${name(it)} here." else "Then nothing else was there." }.exampleField shouldBe
                    null
            }
            test("the recording nearest the word on the cards wins") {
                val type = noteType(listOf("A", "S1", "B", "S2"), "{{A}}{{S2}}" to "{{B}}{{S1}}")
                guessMapping(type, sequenceOf(note("perro", "[sound:s.mp3]", "dog", "[sound:p.mp3]"))).audioField shouldBe "S2"
            }
            test("a text with a recording in it is still a text") {
                guessMapping(twoFields.type, sequenceOf(note("perro[sound:p.mp3]", "dog<img src=d.jpg>"))) shouldBe twoFieldsMapping
            }
        }

        test("a deck of two sorts of notes in turn is judged by both") {
            val rows = (0 until 4000).map { if (it % 4 == 0) note(name(it), other(it)) else note("$it", "${it * 2}") }
            guessMapping(twoFields.type, rows.asSequence()).isWords shouldBe false
            val more = (0 until 4000).map { if (it % 4 != 0) note(name(it), other(it)) else note("$it", "${it * 2}") }
            guessMapping(twoFields.type, more.asSequence()).isWords shouldBe true
        }

        test("a large deck gives the same guess in any order, and one busy field doesn't cost the others") {
            val type = noteType(listOf("A", "B", "C", "D") + List(36) { "F$it" }, "{{D}} {{A}}" to "{{B}} {{C}}")

            fun word(number: Int) = number.toString(26).map { 'a' + it.digitToInt(26) }.joinToString("")
            val rows =
                (0 until 30_000).map { at ->
                    val plural = if (at % 10 == 0) "none" else "${word(at)}en"
                    note(word(at), "the ${other(at)}", plural, listOf("un", "une")[at % 2], *Array(36) { "f$it ${other(at)}" })
                }
            val guess = guessMapping(type, rows.asSequence())
            guess.extraFields.take(2) shouldBe listOf(choice("D", "un", "une", beforeWord = true), typed("C", "none"))
            guessMapping(type, rows.shuffled(Random(1)).asSequence()) shouldBe guess
            guessMapping(type, rows.asReversed().asSequence()) shouldBe guess
        }

        test("20,000 notes with large and hostile fields fit into little memory") {
            val type = noteType(List(20) { "F$it" }, "{{F0}} {{F1}}" to "{{F2}} {{F3}}")
            val huge = listOf("a ", "[", "<b ", "[sound:", "\u0301", "___ ").map { it.repeat(100_000) }
            val rows =
                (0 until 20_000).asSequence().map { at ->
                    note(
                        *Array(20) { field ->
                            if (at % 1000 ==
                                field
                            ) {
                                huge[field % huge.size]
                            } else {
                                "$at ${other(at + field)}".padEnd(90, 'x')
                            }
                        },
                    )
                }
            measureTime { guessMapping(type, rows).isWords shouldBe true } shouldBeLessThan 30.seconds
        }
    })

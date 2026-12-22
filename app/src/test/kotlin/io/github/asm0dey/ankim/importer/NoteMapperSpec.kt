package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Gender
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.fsrs.PastReview
import io.kotest.assertions.assertSoftly
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

private const val HOSTILE_REPEATS = 300_000

private const val ANSWER = "{{FrontSide}}\n\n<hr id=answer>\n\n"

private val reversed =
    noteType(listOf("Front", "Back"), "{{Front}}" to "$ANSWER{{Back}}", "{{Back}}" to "$ANSWER{{Front}}")
private val basic = noteType(listOf("Front", "Back"), "{{Front}}" to "$ANSWER{{Back}}")
private val cloze =
    noteType(listOf("Text", "Back Extra"), "{{cloze:Text}}" to "{{cloze:Text}}<br>\n{{Back Extra}}", isCloze = true)

/** The shape of the user's B1 deck. All rows are made up. */
private val wordList =
    noteType(
        listOf("Word", "ArticleDisplay", "ArticleClass", "Plural", "Translation", "Example", "Image", "Audio"),
        """{{Image}}<!-- {{Translation}} --><div><span class="article-{{ArticleDisplay}}">{{ArticleDisplay}}</span>
            {{#ArticleDisplay}} {{/ArticleDisplay}}{{Word}}</div>{{#Plural}}<div>pl: {{Plural}}</div>{{/Plural}}{{Audio}}""" to
            """{{FrontSide}}<hr>{{Translation}}<a href="https://example.org/?word={{Word}}">more</a>""",
    )
private val wordRows =
    listOf(
        wordRow("Abend", "der", "Abende", "вечер"),
        wordRow("ab|biegen", "", "", "поворачивать", "Der Bus biegt an der Ampel ab.<br>Автобус поворачивает."),
        wordRow("Kosten", "die", "Kosten", "расходы"),
        wordRow("sich freuen über +Akk", "", "", "радоваться"),
        wordRow("Übung", "die", "Übungen", "упражнение"),
        wordRow("müde", "", "", "усталый"),
    )

private fun wordRow(
    word: String,
    article: String,
    plural: String,
    translation: String,
    example: String = "Das ist der Satz mit dem Wort.<br>Это предложение.<br>[sound:satz.mp3]",
) = note(
    word,
    article,
    word.lowercase(),
    plural,
    translation,
    example,
    """<img src="bild.jpg">""",
    "[sound:eins.mp3][sound:silence.wav][sound:viele.mp3]",
)

private fun noteType(
    fields: List<String>,
    vararg templates: Pair<String, String>,
    isCloze: Boolean = false,
) = AnkiNoteType(5, "Made up", isCloze, fields, templates.mapIndexed { ord, (question, answer) -> AnkiTemplate(ord, question, answer) })

private fun note(vararg fields: String) = AnkiNote("guid", 5, fields.toList(), listOf(card(0)))

private fun card(
    ord: Int,
    vararg reviews: PastReview,
) = AnkiCard(ord, 1, reviews.toList(), if (reviews.isEmpty()) null else 1000L + ord)

private fun mapped(
    type: AnkiNoteType,
    note: AnkiNote,
    language: String? = "de",
    change: NoteMapping.() -> NoteMapping = { copy(isWords = true) },
) = mapNote(note, type, guessMapping(type, listOf(note)).change(), language)

private fun plain(
    question: String,
    answer: String,
    vararg fields: String,
) = mapped(noteType(listOf("Front", "Back", "Extra"), question to answer), note(*fields)) { copy(isWords = false) }.single()

private fun word(
    word: String,
    article: String = "",
    plural: String = "",
    language: String? = "de",
) = mapNote(wordRow(word, article, plural, "x"), wordList, guessMapping(wordList, wordRows), language).single()

class NoteMapperSpec :
    FunSpec({
        context("cleanField") {
            test("takes the text, the recording and the picture apart") {
                cleanField("<b>der Hund</b>&nbsp;[sound:hund.mp3]") shouldBe CardText("der Hund", "hund.mp3", null)
                cleanField("""<img alt="a > b" src="my%20dog.jpg" />""") shouldBe CardText("", null, "my dog.jpg")
                cleanField("[sound:a&amp;b.mp3][sound:silence.wav][sound:b.mp3]").audio shouldBe "a&b.mp3"
            }
            test("leaves out pictures that are not files of the deck") {
                cleanField("""<img src="https://example.org/a.jpg">""").image shouldBe null
                cleanField("""<img src="data:image/png;base64,AAAA">""").image shouldBe null
                cleanField("""<img src="">x""") shouldBe CardText("x", null, null)
            }
            withData(
                nameFn = { "'${it.first}'" },
                "a<br>b<br/>c" to "a\nb\nc",
                "<div>a</div><div><div>b</div></div>" to "a\nb",
                "a<br><br> b " to "a\nb",
                "one\r\ntwo" to "one two",
                "a<script>if (a < b) alert('<b>')</script>b<STYLE type='x'>p {}</STYLE >c" to "abc",
                "a<script>never closed" to "a",
                "a<!-- <b>hidden</b> -->b" to "ab",
                "<b><i>nested</b></i> and <u>open" to "nested and open",
                "3 < 5 <3 and a <- b" to "3 < 5 <3 and a <- b",
                "cut <b" to "cut <b",
                "<b title=\"never closed>text" to "text",
                "<b don't>it</b>" to "it",
                "&lt;b&gt; &amp;lt; &#228;&#xe4;&auml;&Uuml;&szlig;&eacute;&hellip;" to "<b> &lt; äääÜßé…",
                "R&D &unknown; &#0; &#9999999;" to "R&D &unknown; &#0; &#9999999;",
                "Mu\u0308ll zu\u00ADsammen" to "Müll zusammen",
                "" to "",
            ) { (html, text) -> cleanField(html).text shouldBe text }
            test("survives huge and hostile fields") {
                cleanField("<a \"".repeat(1_000_000)).text.length shouldBe 20_000
                cleanField("<a href=\"'>".repeat(300_000)).text shouldBe ""
                cleanField("<div>".repeat(1_000_000)).text shouldBe ""
                cleanField("[sound:".repeat(1_000_000)).audio shouldBe null
                cleanField("<b =\">\"".repeat(200_000)).text.length shouldBe 20_000
                cleanField("<img src='${"a".repeat(100_000)}.jpg'>").image shouldBe null
            }
        }

        context("words") {
            test("a reversed-card note is one word with both histories") {
                val note =
                    note("<b>der Hund</b>&nbsp;[sound:hund.mp3]", "dog")
                        .copy(cards = listOf(card(0, PastReview(3, 0f), PastReview(1, 2f)), card(1, PastReview(2, 0f))))
                mapped(reversed, note) shouldBe
                    listOf(
                        DraftItem(
                            sourceKey = "guid",
                            kind = ItemKind.WORD,
                            front = "der Hund",
                            back = "dog",
                            gap = null,
                            example = null,
                            article = Gender.M,
                            pluralOnly = false,
                            plurals = null,
                            audio = "hund.mp3",
                            image = null,
                            histories =
                                mapOf(
                                    TrackKind.UNDERSTAND to DraftHistory(listOf(PastReview(3, 0f), PastReview(1, 2f)), 1000),
                                    TrackKind.RECALL to DraftHistory(listOf(PastReview(2, 0f)), 1001),
                                ),
                        ),
                    )
            }
            test("histories follow what a card shows, not its place") {
                val type =
                    noteType(
                        listOf("Front", "Back"),
                        "{{Back}}" to "$ANSWER{{Front}}",
                        "{{Front}} {{type:Back}}" to "$ANSWER{{Back}}",
                    )
                val note = note("der Hund", "dog").copy(cards = listOf(card(0, PastReview(2, 0f)), card(1, PastReview(3, 0f))))
                mapped(type, note).single().histories.mapValues { it.value.lastReviewAt } shouldBe
                    mapOf(TrackKind.RECALL to 1000L, TrackKind.UNDERSTAND to 1001L)
            }
            test("a comment, a link or a class with the other side gives nothing away") {
                val note = wordRows[0].copy(cards = listOf(card(0, PastReview(3, 0f))))
                mapped(wordList, note).single().histories.keys shouldBe setOf(TrackKind.UNDERSTAND)
            }
            test("a third card becomes a plain one with its own history") {
                val type = reversed.copy(templates = reversed.templates + AnkiTemplate(2, "Say it: {{Front}} = {{Back}}", "{{Front}}!"))
                val note = note("der Hund", "dog").copy(cards = listOf(card(0), card(1), card(2, PastReview(3, 0f))))
                val (word, plain) = mapped(type, note)
                word.histories shouldBe emptyMap()
                plain shouldBe
                    DraftItem(
                        sourceKey = "guid:2",
                        kind = ItemKind.PLAIN,
                        front = "Say it: der Hund = dog",
                        back = "der Hund!",
                        histories = mapOf(TrackKind.PLAIN to DraftHistory(listOf(PastReview(3, 0f)), 1002)),
                    )
            }
            test("a note with an empty side is skipped") {
                mapped(reversed, note("die Maus", " <br>&nbsp;")).shouldBeEmpty()
                mapped(reversed, note("<img src=x.jpg>", "mouse")).shouldBeEmpty()
                mapped(basic, note("die Maus", "")) { copy(isWords = false) }.shouldBeEmpty()
            }
            test("a noun gets the deck's article and plural") {
                val abend = word("Abend", "der", "Abende")
                assertSoftly(abend) {
                    front shouldBe "der Abend"
                    article shouldBe Gender.M
                    plurals shouldBe listOf("Abende")
                    pluralOnly shouldBe false
                    audio shouldBe "eins.mp3"
                    image shouldBe "bild.jpg"
                    example shouldBe "Das ist der Satz mit dem Wort.<br>Это предложение.<br>[sound:satz.mp3]"
                }
            }
            test("an article is added only once, and only a noun has a gender") {
                word("der Abend", "der").front shouldBe "der Abend"
                word("Europäische Union", "die", "kein Pl.").article shouldBe Gender.F
                word("heißt", "das").run { front to article } shouldBe ("das heißt" to null)
                word("perro", "el").run { front to article } shouldBe ("el perro" to null)
            }
            withData(
                nameFn = { "plural '${it.first}'" },
                "" to null,
                "Abende" to listOf("Abende"),
                "kein Pl." to emptyList(),
                "nur Singular" to emptyList(),
                "Singles" to listOf("Singles"),
                "Direktoren /" to listOf("Direktoren"),
                "die Worte, Wörter" to listOf("Worte", "Wörter"),
                "E-Bikes" to listOf("E-Bikes"),
                "Pommes Frites (Pl.)" to listOf("Pommes Frites"),
                "-e" to null,
                "–" to null,
                "selten" to null,
            ) { (field, plurals) -> word("Wort", "das", field).plurals shouldBe plurals }
            withData("Daten" to "nur Pl.", "Kosten" to "Kosten", "die Medien" to "Medien", "Leute" to "Only plural") { (word, plural) ->
                assertSoftly(word(word, "die", plural)) {
                    front shouldBe "die ${word.removePrefix("die ")}"
                    pluralOnly shouldBe true
                    article shouldBe null
                    plurals shouldBe emptyList()
                }
            }
            test("a plural like the word is an ordinary plural after der and das") {
                word("Messer", "das", "Messer").run { pluralOnly to plurals } shouldBe (false to listOf("Messer"))
            }
            withData(
                nameFn = { it.first },
                "ab|biegen" to ("abbiegen" to "x"),
                "leid|-tun" to ("leidtun" to "x"),
                "sich informieren" to ("sich informieren" to "x"),
                "denken an +Akk" to ("denken an" to "x (+Akk)"),
                "warten auf + Akkusativ" to ("warten auf" to "x (+ Akkusativ)"),
                "+Dat helfen" to ("helfen" to "x (+Dat)"),
                "Zuhören +Dat" to ("Zuhören" to "x (+Dat)"),
                "sich streiten mit +Dat über +Akk" to ("sich streiten" to "x (mit +Dat über +Akk)"),
            ) { (field, sides) -> word(field).run { front to back } shouldBe sides }
        }

        context("decks that aren't German keep their text") {
            withData("amigo|amiga", "el|la", "ab|biegen", "foo +Akk", "die Katze", "der Hund, -e") { text ->
                for (language in listOf(null, "es", "en")) {
                    assertSoftly(word(text, language = language)) {
                        front shouldBe text
                        back shouldBe "x"
                        article shouldBe null
                        pluralOnly shouldBe false
                        plurals shouldBe null
                    }
                }
            }
            test("no field is read as German") {
                assertSoftly(word("Kosten", "die", "Kosten", language = null)) {
                    front shouldBe "die Kosten"
                    article shouldBe null
                    pluralOnly shouldBe false
                    plurals shouldBe listOf("Kosten")
                }
                word("casa", "la", "casas / casitas", "es").plurals shouldBe listOf("casas", "casitas")
                word("x", "", "nur Pl.", "es").run { pluralOnly to plurals } shouldBe (false to listOf("nur Pl."))
            }
            test("Spanish to English, with articles") {
                val type = noteType(listOf("English", "Word", "Article", "Plural"), "{{Article}} {{Word}}" to "$ANSWER{{English}}")
                val rows =
                    listOf(
                        note("friend", "amigo|amiga", "el/la", "amigos"),
                        note("house", "casa", "la", "casas"),
                        note("water", "agua", "el", ""),
                    )
                val mapping = guessMapping(type, rows)
                mapping shouldBe NoteMapping("5", true, "Word", "English", "Article", "Plural", null, null, null)
                guessLanguage(rows) shouldBe null
                rows.map { mapNote(it, type, mapping, null).single() }.map { Triple(it.front, it.back, it.plurals) } shouldBe
                    listOf(
                        Triple("el/la amigo|amiga", "friend", listOf("amigos")),
                        Triple("la casa", "house", listOf("casas")),
                        Triple("el agua", "water", null),
                    )
            }
            test("an article field without a telling name") {
                val type = noteType(listOf("A", "B", "C"), "{{A}} {{B}}" to "{{C}}")
                val rows = listOf(note("el", "perro", "dog"), note("la", "casa", "house"), note("", "comer", "to eat"))
                guessMapping(type, rows) shouldBe NoteMapping("5", true, "B", "C", "A", null, null, null, null)
            }
            test("English to Russian, without articles") {
                val type =
                    noteType(
                        listOf("English", "Russian"),
                        "{{English}}" to "$ANSWER{{Russian}}",
                        "{{Russian}}" to "$ANSWER{{English}}",
                    )
                val rows = listOf(note("house", "дом"), note("to give up", "сдаваться"), note("die", "умирать"))
                val mapping = guessMapping(type, rows)
                mapping shouldBe NoteMapping("5", true, "English", "Russian", null, null, null, null, null)
                guessLanguage(rows) shouldBe null
                rows.map { mapNote(it, type, mapping, null).single() }.map { it.front to it.back } shouldBe
                    listOf("house" to "дом", "to give up" to "сдаваться", "die" to "умирать")
            }
        }

        test("an example too long for the database is left out") {
            val row = wordRow("Abend", "der", "Abende", "вечер", example = "a".repeat(20_001))
            mapNote(row, wordList, guessMapping(wordList, wordRows), "de").single().example shouldBe null
        }

        context("hostile notes end quickly and small") {
            withData("<hr id=answer ", "<hr ", "<hr id=", "<hr id=answer>", "{{c1::", "___ ", "[sound:", "<img src='") { part ->
                val text = part.repeat(HOSTILE_REPEATS)
                val hostile = note(text, "dem").copy(cards = listOf(card(0), card(1)))
                measureTime {
                    for (isWords in listOf(true, false)) mapped(reversed, hostile) { copy(isWords = isWords) }
                    mapped(reversed.copy(templates = listOf(AnkiTemplate(0, "{{Front}}", text))), hostile)
                    mapped(cloze, hostile)
                } shouldBeLessThan 10.seconds
            }
            test("a note with too much text on all its cards together is skipped") {
                val text = (1..400).joinToString(" ") { "{{c$it::wort}} und noch viel mehr Text dazwischen" }
                mapped(cloze, note(text, "").copy(cards = List(400) { card(it) })).shouldBeEmpty()
                val type = noteType(listOf("Front", "Back"), *Array(400) { "$it {{Front}}" to "{{Back}}" })
                mapped(type, note("a ".repeat(9_000), "b").copy(cards = List(400) { card(it) })) { copy(isWords = false) }.shouldBeEmpty()
            }
            test("a note with more cards than Anki allows gaps is skipped") {
                mapped(cloze, note("{{c1::x}} y", "").copy(cards = List(501) { card(it) })).shouldBeEmpty()
            }
            test("a long list of short gaps is fine") {
                val text = (1..60).joinToString(" ") { "{{c$it::wort}} und" }
                mapped(cloze, note(text, "").copy(cards = List(60) { card(it) })).size shouldBe 60
            }
        }

        context("gap cards") {
            test("a cloze note is one gap card per number, with the other gaps filled in") {
                val note =
                    note("Ich habe {{c1::<b>eine</b>}} Katze und {{c2::einen::ein}} Hund.", "")
                        .copy(cards = listOf(card(0, PastReview(3, 0f)), card(1)))
                val (first, second) = mapped(cloze, note)
                first shouldBe
                    DraftItem(
                        sourceKey = "guid:0",
                        kind = ItemKind.GAP,
                        front = "Ich habe eine Katze und einen Hund.",
                        back = "eine",
                        gap = Gap("Ich habe […] Katze und einen Hund.", "eine", null, null, null, null),
                        histories = mapOf(TrackKind.GAP to DraftHistory(listOf(PastReview(3, 0f)), 1000)),
                    )
                second.sourceKey shouldBe "guid:1"
                second.gap shouldBe Gap("Ich habe eine Katze und […] Hund.", "einen", "ein", null, null, null)
            }
            test("hint, note and recording come along") {
                mapped(cloze, note("Ich helfe {{c1::dem::der}} Mann.[sound:mann.mp3]", "helfen + dative")).single().gap shouldBe
                    Gap("Ich helfe […] Mann.", "dem", "der", null, "helfen + dative", "mann.mp3")
            }
            withData(
                "Ich habe {{c1::eine }}Katze.",
                "Ich habe{{c1:: eine}} Katze.",
                "Ich habe {{c1::<b>eine&nbsp;</b>}}Katze.",
                "Ich habe {{c1:: eine ::ein}} Katze.",
            ) { text ->
                val item = mapped(cloze, note(text, "")).single()
                item.front shouldBe "Ich habe eine Katze."
                item.gap?.sentence shouldBe "Ich habe […] Katze."
                item.back shouldBe "eine"
            }
            test("a line break inside a gap stays outside of the marker") {
                mapped(cloze, note("Eins{{c1::<div>zwei</div>}}drei", "")).single().run { gap?.sentence to front } shouldBe
                    ("Eins\n[…]\ndrei" to "Eins\nzwei\ndrei")
            }
            test("a question that quotes an omission is no gap card") {
                val item = mapped(basic, note("What does […] mean?", "omission")) { copy(isWords = false) }.single()
                item.kind shouldBe ItemKind.PLAIN
                item.front shouldBe "What does […] mean?"
            }
            test("two gaps at once or a long answer are plain cards") {
                val two = mapped(cloze, note("Ich {{c1::rufe}} dich {{c1::an}}.", "")).single()
                two.kind shouldBe ItemKind.PLAIN
                two.front shouldBe "Ich […] dich […]."
                two.back shouldBe "Ich rufe dich an."
                val long = mapped(cloze, note("Er sagt, {{c1::dass er nicht kommt}}.", "word order")).single()
                long.kind shouldBe ItemKind.PLAIN
                long.front shouldBe "Er sagt, […]."
                long.back shouldBe "Er sagt, dass er nicht kommt.\nword order"
            }
            test("gaps can be nested, unclosed or missing") {
                val nested = note("{{c1::der {{c2::alte}} Mann}}", "").copy(cards = listOf(card(0), card(1), card(2)))
                mapped(cloze, nested).map { it.gap?.sentence to it.back } shouldBe
                    listOf("[…]" to "der alte Mann", "der […] Mann" to "alte")
                mapped(cloze, note("Ich habe {{c1::eine Katze.", "")).shouldBeEmpty()
                mapped(cloze, note("{{c1::".repeat(200_000) + "x" + "}}".repeat(200_000), "")) // only has to end
            }
            test("a question with one blank is a gap card, whatever the mapping says") {
                for (isWords in listOf(true, false)) {
                    val item = mapped(basic, note("Ich helfe ___ Mann. (der)", "dem")) { copy(isWords = isWords) }.single()
                    item.sourceKey shouldBe "guid:0"
                    item.kind shouldBe ItemKind.GAP
                    item.front shouldBe "Ich helfe dem Mann. (der)"
                    item.back shouldBe "dem"
                    item.gap shouldBe Gap("Ich helfe […] Mann. (der)", "dem", null, null, null, null)
                }
            }
            test("two blanks, a short blank or a long answer make a plain card") {
                plain("{{Front}}", "$ANSWER{{Back}}", "___ Mann hilft ___ Frau.", "der", "").kind shouldBe ItemKind.PLAIN
                plain("{{Front}}", "$ANSWER{{Back}}", "snake__case", "a name", "").kind shouldBe ItemKind.PLAIN
                plain("{{Front}}", "$ANSWER{{Back}}", "Er sagt, ___.", "dass er nicht kommt", "").kind shouldBe ItemKind.PLAIN
            }
        }

        context("plain cards") {
            test("are rendered from their template") {
                plain("{{Front}}?", "$ANSWER{{Back}}", "7 × 8", "56", "").run { front to back } shouldBe ("7 × 8?" to "56")
                plain("{{Front}}", "{{FrontSide}} = {{Back}}", "7 × 8", "56", "").back shouldBe "7 × 8 = 56"
            }
            test("the answer starts after the template's line, not after one in a field") {
                val question = "{{Front}}"
                plain(question, "$ANSWER{{Back}}", "a", "b<hr id=answer>c", "").back shouldBe "b\nc"
                plain(question, "{{Front}}<HR class=x id='answer' />{{Back}}", "a", "b", "").back shouldBe "b"
                val either = "{{#Extra}}x<hr id=answer>{{Extra}}{{/Extra}}{{^Extra}}y<hr id=answer>{{Back}}{{/Extra}}"
                plain(question, either, "a", "b", "c").back shouldBe "c"
                plain(question, either, "a", "b", "").back shouldBe "b"
            }
            test("sections depend on whether the field has content") {
                val question = "{{Front}}{{#Extra}} ({{Extra}}){{/Extra}}{{^Extra}} (nothing){{/Extra}}"
                plain(question, "{{Back}}", "a", "b", "c").front shouldBe "a (c)"
                plain(question, "{{Back}}", "a", "b", "<br>").front shouldBe "a (nothing)"
                plain("{{#Extra}}{{#Front}}no{{/Front}}no{{/Extra}}{{Front}}", "{{Back}}", "a", "b", "").front shouldBe "a"
            }
            test("unknown filters show the field, unknown fields nothing") {
                plain("{{hint:Front}} {{ furigana:hint:Back }}{{Tags}}", "{{Back}}", "a", "b", "").front shouldBe "a b"
            }
            test("broken templates don't fail") {
                plain("{{/Front}}{{Front}}{{#Back}}", "{{Back}} {{Front", "a", "b", "").run { front to back } shouldBe ("a" to "b {{Front")
            }
            test("a picture can be the question") {
                val item = plain("{{Front}}", "$ANSWER{{Back}}", "<img src='hund.jpg'>", "dog", "")
                Triple(item.front, item.back, item.image) shouldBe Triple("", "dog", "hund.jpg")
            }
        }

        context("guessMapping") {
            test("finds every field of the word list by name") {
                guessMapping(wordList, wordRows) shouldBe
                    NoteMapping(
                        noteTypeKey = "5",
                        isWords = true,
                        wordField = "Word",
                        meaningField = "Translation",
                        articleField = "ArticleDisplay",
                        pluralField = "Plural",
                        exampleField = "Example",
                        audioField = "Audio",
                        imageField = "Image",
                    )
            }
            test("understands German and combined names") {
                val fields =
                    listOf(
                        "Nr",
                        "Übersetzung",
                        "Beispielsatz",
                        "Beispiel Audio",
                        "Wort Audio",
                        "Wortart",
                        "Wort",
                        "Artikel",
                        "Mehrzahl",
                        "Bild",
                    )
                val row = note("17", "dog", "Der Hund bellt.", "[sound:b.mp3]", "[sound:a.mp3]", "Nomen", "Hund", "der", "Hunde", "")
                guessMapping(noteType(fields, "{{Wort}}" to "{{Übersetzung}}"), listOf(row)) shouldBe
                    NoteMapping("5", true, "Wort", "Übersetzung", "Artikel", "Mehrzahl", "Beispielsatz", "Wort Audio", "Bild")
            }
            test("finds the German side by its articles and umlauts, whichever comes first") {
                val rows = listOf("dog" to "der Hund", "tired" to "müde", "to go" to "gehen")
                guessMapping(basic, rows.map { (a, b) -> note(a, b) }).run { wordField to meaningField } shouldBe ("Back" to "Front")
                guessMapping(basic, rows.map { (a, b) -> note(b, a) }).run { wordField to meaningField } shouldBe ("Front" to "Back")
            }
            test("a German explanation is not the word") {
                val rows = listOf(note("Hund", "Der Hund ist ein Tier, das bellt."), note("Tür", "Durch die Tür kommt man in das Haus."))
                guessMapping(basic, rows).wordField shouldBe "Front"
            }
            test("takes the first field without such signs") {
                val mapping = guessMapping(basic, listOf(note("perro", "dog"), note("gato", "cat")))
                mapping shouldBe NoteMapping("5", true, "Front", "Back", null, null, null, null, null)
            }
            test("finds media, articles and pictures by content") {
                val type = noteType(listOf("A", "B", "C", "D", "E"), "{{A}}" to "{{B}}")
                val rows =
                    listOf(
                        note("das", "Haus", "house", "[sound:h.mp3]", "<img src=h.jpg>"),
                        note("", "gehen", "to go", "[sound:g.mp3]", ""),
                    )
                guessMapping(type, rows) shouldBe NoteMapping("5", true, "B", "C", "A", null, null, "D", "E")
            }
            test("a number is neither the word nor the meaning") {
                val german = noteType(listOf("Nr", "German", "English"), "{{German}}" to "{{English}}")
                guessMapping(german, listOf(note("1", "gehen", "to go"), note("2", "Hund", "dog"))) shouldBe
                    NoteMapping("5", true, "German", "English", null, null, null, null, null)
                val unnamed = noteType(listOf("Nr", "A", "B"), "{{A}}" to "{{B}}")
                guessMapping(unnamed, listOf(note("1", "perro", "dog"), note("2", "gato", "cat"))) shouldBe
                    NoteMapping("5", true, "A", "B", null, null, null, null, null)
            }
            test("one double article doesn't hide the article field") {
                val rows = wordRows + wordRow("Joghurt", "der/das", "Joghurts", "йогурт")
                guessMapping(wordList, rows).articleField shouldBe "ArticleDisplay"
            }
            test("sums, sentences and cloze notes are not words") {
                guessMapping(basic, listOf(note("7 × 8", "56"))).isWords shouldBe false
                guessMapping(basic, listOf(note("Which of these rivers is the longest one?", "the Nile"))).isWords shouldBe false
                guessMapping(cloze, listOf(note("{{c1::eine}} Katze", "x"))).isWords shouldBe false
            }
            test("copes with a type without samples or with one field") {
                guessMapping(wordList, emptyList()).run { wordField to articleField } shouldBe ("Word" to "ArticleDisplay")
                guessMapping(noteType(listOf("Only"), "{{Only}}" to ""), listOf(note("a"))).isWords shouldBe false
            }
        }

        context("guessLanguage") {
            test("knows German by its articles and umlauts") {
                val fixture =
                    listOf(
                        note("<b>der Hund</b>&nbsp;[sound:hund.mp3]", "dog"),
                        note("Ich habe {{c1::eine}} Katze.", ""),
                        note("die Maus", ""),
                    )
                guessLanguage(fixture) shouldBe "de"
                guessLanguage(wordRows) shouldBe "de"
            }
            test("says nothing about anything else") {
                guessLanguage(listOf(note("7 × 8", "56"))) shouldBe null
                guessLanguage(emptyList()) shouldBe null
                guessLanguage(listOf(note("tyttö", "girl"), note("yö", "night"), note("to die", "kuolla"))) shouldBe null
                guessLanguage(listOf(note("de hond", "the dog"), note("die man", "that man"))) shouldBe null
            }
        }

        test("a mapping whose fields are gone skips the note") {
            mapped(reversed, note("a", "b")) { copy(isWords = true, wordField = "Gone") }.shouldBeEmpty()
        }

        test("a listening card keeps its recording") {
            val type = noteType(listOf("Front", "Back"), "{{Front}}" to "{{Back}}", "Listen: {{Front}} {{Back}}" to "{{Back}}")
            val note = note("Hund [sound:h.mp3]", "dog").copy(cards = listOf(card(1)))
            mapped(type, note).last().audio.shouldNotBeNull() shouldBe "h.mp3"
        }
    })

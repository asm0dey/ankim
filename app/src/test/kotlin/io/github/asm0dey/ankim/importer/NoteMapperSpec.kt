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
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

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
    change: NoteMapping.() -> NoteMapping = { copy(isWords = true) },
) = mapNote(note, type, guessMapping(type, listOf(note)).change())

private fun plain(
    question: String,
    answer: String,
    vararg fields: String,
) = mapped(noteType(listOf("Front", "Back", "Extra"), question to answer), note(*fields)) { copy(isWords = false) }.single()

private fun word(
    word: String,
    article: String = "",
    plural: String = "",
) = mapNote(wordRow(word, article, plural, "x"), wordList, guessMapping(wordList, wordRows)).single()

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
                "Zuhören +Dat" to ("Zuhören" to "x (+Dat)"),
                "sich streiten mit +Dat über +Akk" to ("sich streiten" to "x (mit +Dat über +Akk)"),
            ) { (field, sides) -> word(field).run { front to back } shouldBe sides }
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

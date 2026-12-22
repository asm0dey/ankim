package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.ExtraField
import io.github.asm0dey.ankim.data.Gap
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

internal const val ANSWER = "{{FrontSide}}\n\n<hr id=answer>\n\n"

private val reversed =
    noteType(listOf("Front", "Back"), "{{Front}}" to "$ANSWER{{Back}}", "{{Back}}" to "$ANSWER{{Front}}")
private val basic = noteType(listOf("Front", "Back"), "{{Front}}" to "$ANSWER{{Back}}")
private val cloze =
    noteType(listOf("Text", "Back Extra"), "{{cloze:Text}}" to "{{cloze:Text}}<br>\n{{Back Extra}}", isCloze = true)

private val wordList =
    noteType(
        listOf("Word", "Article", "Plural", "Meaning", "Example", "Grammar", "Image", "Audio"),
        """{{Image}}<!-- {{Meaning}} --><b class="{{Article}}">{{Article}}</b> {{Word}}{{Plural}}{{Audio}}""" to
            """{{FrontSide}}<hr>{{Meaning}}{{Grammar}}<a href="https://example.org/?word={{Word}}">more</a>""",
    )
private val wordMapping =
    NoteMapping(
        noteTypeKey = "5",
        isWords = true,
        wordField = "Word",
        meaningField = "Meaning",
        extraFields =
            listOf(
                ExtraField("Article", listOf("die", "der", "das"), beforeWord = true, ignored = emptyList()),
                ExtraField("Plural", emptyList(), beforeWord = false, ignored = listOf("kein Pl.", "–")),
            ),
        exampleField = "Example",
        noteField = "Grammar",
        audioField = "Audio",
        imageField = "Image",
    )

private fun wordRow(
    word: String,
    article: String = "",
    plural: String = "",
    example: String = "Das ist der Satz mit dem Wort.<br>Это предложение.<br>[sound:satz.mp3]",
    grammar: String = "",
) = note(
    word,
    article,
    plural,
    "x",
    example,
    grammar,
    """<img src="bild.jpg">""",
    "[sound:eins.mp3][sound:silence.wav][sound:viele.mp3]",
)

internal fun noteType(
    fields: List<String>,
    vararg templates: Pair<String, String>,
    isCloze: Boolean = false,
) = AnkiNoteType(5, "Made up", isCloze, fields, templates.mapIndexed { ord, (question, answer) -> AnkiTemplate(ord, question, answer) })

internal fun note(vararg fields: String) = AnkiNote("guid", 5, fields.toList(), listOf(card(0)))

internal fun card(
    ord: Int,
    vararg reviews: PastReview,
) = AnkiCard(ord, 1, reviews.toList(), if (reviews.isEmpty()) null else 1000L + ord)

private fun mapped(
    type: AnkiNoteType,
    note: AnkiNote,
    change: NoteMapping.() -> NoteMapping = { this },
) = mapNote(note, type, NoteMapping("5", true, type.fields[0], type.fields[1], emptyList(), null, null, null, null).change())

private fun plain(
    question: String,
    answer: String,
    vararg fields: String,
) = mapped(noteType(listOf("Front", "Back", "Extra"), question to answer), note(*fields)) { copy(isWords = false) }.single()

private fun word(
    word: String,
    article: String = "",
    plural: String = "",
    mapping: NoteMapping = wordMapping,
) = mapNote(wordRow(word, article, plural), wordList, mapping).single()

/** A mapping for [cloze]. */
private val clozeNote: NoteMapping.() -> NoteMapping = { copy(isWords = false, meaningField = null, noteField = "Back Extra") }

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
                            extras = emptyList(),
                            note = null,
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
                val note = wordRow("Abend").copy(cards = listOf(card(0, PastReview(3, 0f))))
                mapNote(note, wordList, wordMapping).single().histories.keys shouldBe setOf(TrackKind.UNDERSTAND)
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
            test("a card that shows both sides and asks only for extras is left out, unless it has reviews") {
                val fields = listOf("Verb", "Meaning", "Past", "Why", "Sound", "More")

                fun items(
                    answer: String,
                    vararg reviews: PastReview,
                ) = mapped(
                    noteType(fields, "{{Verb}} {{Meaning}}" to answer),
                    note("gehen", "to go", "ging", "strong", "[sound:g.mp3]", "more").copy(cards = listOf(card(0, *reviews))),
                ) { copy(extraFields = listOf(ExtraField("Past", emptyList(), false, emptyList())), noteField = "Why") }.map { it.kind }
                val answer = "{{Verb}}<hr>{{Past}}{{Sound}}{{Meaning}}{{Why}}"
                items(answer) shouldBe listOf(ItemKind.WORD)
                items(answer, PastReview(3, 0f)) shouldBe listOf(ItemKind.WORD, ItemKind.PLAIN)
                items("$answer{{More}}") shouldBe listOf(ItemKind.WORD, ItemKind.PLAIN)
            }
            context("a card that shows both sides stays if the word doesn't have what its answer adds") {
                val fields = listOf("A", "B", "Helper", "Past", "Why", "S1", "S2")
                val type = noteType(fields, "{{A}}{{S1}}" to "{{B}}", "{{A}} {{B}}" to "{{Helper}}{{Past}}{{Why}}{{S2}}")

                fun items(vararg values: String) =
                    mapped(type, note("gehen", "to go", *values).copy(cards = listOf(card(0), card(1)))) {
                        copy(
                            extraFields =
                                listOf(
                                    ExtraField("Helper", listOf("hat", "ist"), false, emptyList()),
                                    ExtraField("Past", emptyList(), false, listOf("-")),
                                ),
                            noteField = "Why",
                            audioField = "S1",
                        )
                    }.map { it.kind to it.audio }
                val word = ItemKind.WORD to "1.mp3"
                val s1 = "[sound:1.mp3]"
                val s2 = "[sound:2.mp3]"
                val picture = "<img src=p.jpg>"
                test("a value that is no option") {
                    items("hat or ist", "", "", s1, "") shouldBe listOf(word, ItemKind.PLAIN to null)
                    items("hat or ist", "ging", "strong", s1, "") shouldBe listOf(word, ItemKind.PLAIN to null)
                }
                test("a value too long to type") {
                    items("", "x".repeat(101), "", s1, "") shouldBe listOf(word, ItemKind.PLAIN to null)
                }
                test("a recording, unless it comes with an extra") {
                    items("", "", "", s1, s2) shouldBe listOf(word, ItemKind.PLAIN to "2.mp3")
                    items("", "-", "", s1, s2) shouldBe listOf(word, ItemKind.PLAIN to "2.mp3")
                    items("ist", "ging", "", s1, s2) shouldBe listOf(word)
                    items("", "", "", s1, s1) shouldBe listOf(word)
                }
                test("a picture, even with an extra") {
                    items("", "", "", s1, picture) shouldBe listOf(word, ItemKind.PLAIN to null)
                    items("ist", "", "", s1, picture) shouldBe listOf(word, ItemKind.PLAIN to null)
                    items("", "", "strong $picture", s1, "") shouldBe listOf(word, ItemKind.PLAIN to null)
                }
                test("but not for a filler or the note") {
                    items("", "-", "strong", s1, "") shouldBe listOf(word)
                }
            }
            test("a card that only plays the word asks for its meaning") {
                val type = noteType(listOf("Word", "Meaning", "Sound"), "Listen: {{Sound}}" to "{{Word}} {{Meaning}}")
                val note = note("Hund", "dog", "[sound:h.mp3]").copy(cards = listOf(card(0, PastReview(3, 0f))))
                mapped(type, note) { copy(audioField = "Sound") }.single().run { audio to histories.keys } shouldBe
                    ("h.mp3" to setOf(TrackKind.UNDERSTAND))
            }
            test("without a meaning field there are only plain cards") {
                mapped(basic, note("Haus", "das")) { copy(meaningField = null) }.single().kind shouldBe ItemKind.PLAIN
            }
            test("a word gets everything the mapping names") {
                assertSoftly(word("Abend", "<i>der</i>", "Abende")) {
                    front shouldBe "der Abend"
                    back shouldBe "x"
                    extras shouldBe
                        listOf(Extra("Article", "der", listOf("die", "der", "das")), Extra("Plural", "Abende", emptyList()))
                    audio shouldBe "eins.mp3"
                    image shouldBe "bild.jpg"
                    example shouldBe "Das ist der Satz mit dem Wort.<br>Это предложение.<br>[sound:satz.mp3]"
                    note shouldBe null
                }
            }
            test("only a value from before the word goes in front, and only once") {
                val before = wordMapping.copy(extraFields = listOf(ExtraField("Article", listOf("el", "la"), true, emptyList())))
                val after = wordMapping.copy(extraFields = listOf(ExtraField("Article", listOf("f", "m"), false, emptyList())))
                word("amigo", "el", mapping = before).front shouldBe "el amigo"
                word("el amigo", "el", mapping = before).front shouldBe "el amigo"
                word("comer", mapping = before).front shouldBe "comer"
                word("casa", "f", mapping = after).front shouldBe "casa"
                word("casa", "la", mapping = wordMapping.copy(extraFields = emptyList())).run { front to extras } shouldBe
                    ("casa" to emptyList())
            }
            withData(
                "ab|biegen",
                "leid|-tun",
                "amigo|amiga",
                "denken an +Akk",
                "sich streiten mit +Dat über +Akk",
                "der Hund, -e",
                "молоко́",
                "食べる",
            ) { text -> word(text).run { Triple(front, back, extras) } shouldBe Triple(text, "x", emptyList()) }
            withData("Abende / Abenden", "nur Pl.", "die Worte, Wörter", "-e", "Häuser (Pl.)") { text ->
                word("Wort", plural = text).extras shouldBe listOf(Extra("Plural", text, emptyList()))
            }
            test("an empty, ignored or endless value is not asked") {
                for (value in listOf("", "<br>", "kein Pl.", "<b>kein</b> Pl.", "–", "a".repeat(101))) {
                    word("Wort", plural = value).extras.shouldBeEmpty()
                }
            }
            test("a value that is none of the options is shown but not asked") {
                word("Joghurt", "der/das").run { front to extras } shouldBe ("der/das Joghurt" to emptyList())
            }
        }

        context("a note") {
            fun noteOf(html: String) = mapNote(wordRow("Wort", grammar = html), wordList, wordMapping).single().note
            test("keeps its tables as lines with tabs") {
                noteOf(
                    """<p>The <b>present</b>:</p>
                    <table><thead><tr><th>Person</th><th>sein</th></tr></thead>
                    <tbody><tr>
                      <td>ich</td>
                      <td>bin</td>
                    </tr><tr><td>du</td><td>bist</td></tr></tbody></table><p>Learn it.</p>""",
                ) shouldBe "The present:\nPerson\tsein\nich\tbin\ndu\tbist\nLearn it."
            }
            test("keeps empty cells, and rows with lines or lists in a cell") {
                noteOf("<table><tr><th></th><th>m</th><th>f</th></tr><tr><td>Dat.</td><td>dem</td><td></td></tr></table>") shouldBe
                    "\tm\tf\nDat.\tdem\t"
                noteOf("<table><tr><td><p>a</p><p>b</p></td><td>c<br>d</td></tr></table>x<br>y") shouldBe "a b\tc d\nx\ny"
                noteOf("<table><tr><td>a<td>b<tr><td>c<td>d</table>e") shouldBe "a\tb\nc\td\ne"
                noteOf("<table><tr><td></td><td> </td></tr></table>") shouldBe null
            }
            test("is kept apart from the back of a plain card") {
                val type = noteType(listOf("Front", "Back", "Why"), "{{Front}}" to "$ANSWER{{Back}}<hr>{{Why}}")
                val row = note("7 × 8", "56", "<table><tr><td>7</td><td>8</td></tr></table><img src=t.png>")
                val plain = mapped(type, row) { copy(isWords = false, noteField = "Why") }.single()
                plain.run { listOf(back, note, image) } shouldBe listOf("56", "7\t8", "t.png")
            }
            test("is the back when there is nothing else") {
                val plain = mapped(basic, note("Why?", "Because.")) { copy(isWords = false, noteField = "Back") }.single()
                plain.run { back to note } shouldBe ("Because." to null)
            }
            withData(
                "{{FrontSide}}<hr>{{Back}}" to "Why?\nBecause.",
                "{{FrontSide}}<hr id=answer>Answer: {{Back}}" to "Answer: Because.",
                "{{Front}}<hr>{{Back}} {{Empty}}{{Sound}}" to "Why?\nBecause.",
            ) { (answer, back) ->
                val type = noteType(listOf("Front", "Back", "Empty", "Sound"), "{{Front}}" to answer)
                val row = note("Why?", "Because.", "", "[sound:b.mp3]")
                val plain = mapped(type, row) { copy(isWords = false, noteField = "Back") }.single()
                plain.run { this.back to note } shouldBe (back to null)
            }
            test("of a gap card has no cloze syntax") {
                val type =
                    noteType(listOf("T", "Extra"), "{{cloze:T}}" to "{{cloze:T}}<br>{{T}}<br>{{Extra}}", isCloze = true)
                val row = note("Ich {{c1::sehe}} dich.", "a verb")
                mapped(type, row) { copy(isWords = false, meaningField = null, noteField = "Extra") }.single().note shouldBe "a verb"
            }
            test("doesn't stop a blank from being a gap") {
                val type = noteType(listOf("Front", "Back", "Why"), "{{Front}}" to "$ANSWER{{Back}}<hr>{{Why}}")
                val gap =
                    mapped(
                        type,
                        note("Ich helfe ___ Mann.", "dem", "The verb takes the dative."),
                    ) { copy(noteField = "Why") }.single()
                gap.run { listOf(kind, back, note) } shouldBe listOf(ItemKind.GAP, "dem", "The verb takes the dative.")
            }
        }

        test("an example too long for the database is left out") {
            mapNote(wordRow("Abend", example = "a".repeat(20_001)), wordList, wordMapping).single().example shouldBe null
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
                        gap = Gap("Ich habe […] Katze und einen Hund.", "eine", null, null, null),
                        histories = mapOf(TrackKind.GAP to DraftHistory(listOf(PastReview(3, 0f)), 1000)),
                    )
                second.sourceKey shouldBe "guid:1"
                second.gap shouldBe Gap("Ich habe eine Katze und […] Hund.", "einen", "ein", null, null)
            }
            test("hint, note and recording come along") {
                val item = mapped(cloze, note("Ich helfe {{c1::dem::der}} Mann.[sound:mann.mp3]", "helfen + dative"), clozeNote).single()
                item.gap shouldBe Gap("Ich helfe […] Mann.", "dem", "der", null, "mann.mp3")
                item.note shouldBe "helfen + dative"
            }
            test("the meaning comes from its field, once, and the note from its own") {
                val type =
                    noteType(
                        listOf("Text", "English", "Grammar"),
                        "{{cloze:Text}}<br>{{English}}" to "{{cloze:Text}}<br>{{English}}<br>{{Grammar}}",
                        isCloze = true,
                    )
                val both: NoteMapping.() -> NoteMapping = { copy(isWords = false, noteField = "Grammar") }
                val gap = mapped(type, note("Ich helfe {{c1::dem}} Mann.", "I help the man.", "<td>der<td>dem"), both).single()
                gap.gap shouldBe Gap("Ich helfe […] Mann.", "dem", null, "I help the man.", null)
                gap.run { front to note } shouldBe ("Ich helfe dem Mann." to "der\tdem")
                val plain = mapped(type, note("Ich {{c1::rufe}} dich {{c1::an}}.", "I call you.", "<td>a<td>b"), both).single()
                plain.run { listOf(back, note) } shouldBe listOf("Ich rufe dich an.\nI call you.", "a\tb")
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
                val long = mapped(cloze, note("Er sagt, {{c1::dass er nicht kommt}}.", "word order"), clozeNote).single()
                long.kind shouldBe ItemKind.PLAIN
                long.front shouldBe "Er sagt, […]."
                long.back shouldBe "Er sagt, dass er nicht kommt."
                long.note shouldBe "word order"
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
                    item.gap shouldBe Gap("Ich helfe […] Mann. (der)", "dem", null, null, null)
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

        test("a mapping whose fields are gone skips the note") {
            mapped(reversed, note("a", "b")) { copy(isWords = true, wordField = "Gone") }.shouldBeEmpty()
        }

        test("a listening card keeps its recording") {
            val type = noteType(listOf("Front", "Back"), "{{Front}}" to "{{Back}}", "Listen: {{Front}} {{Back}}" to "{{Back}}")
            val note = note("Hund [sound:h.mp3]", "dog").copy(cards = listOf(card(1, PastReview(3, 0f))))
            mapped(type, note).last().audio.shouldNotBeNull() shouldBe "h.mp3"
        }
    })

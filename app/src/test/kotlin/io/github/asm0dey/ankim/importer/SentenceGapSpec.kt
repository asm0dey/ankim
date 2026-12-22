package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.ItemKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.spec.style.scopes.FunSpecContainerScope
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

// All decks are made up.

private fun word(
    front: String,
    example: String?,
    options: List<String> = emptyList(),
) = DraftItem(
    sourceKey = front,
    kind = ItemKind.WORD,
    front = front,
    back = "meaning",
    example = example,
    extras =
        listOf(Extra("Forms", front, emptyList())) +
            options.filter { front.startsWith("$it ") }.map { Extra("Article", it, options) },
    audio = "word.mp3",
)

private class GapDeck(
    private val options: List<String>,
    rows: List<Pair<String, String>>,
) {
    private val words = rows.map { (front, sentence) -> translated(front, sentence) }
    private val gaps = SentenceGaps().apply { words.forEach(::learn) }

    private fun translated(
        front: String,
        sentence: String,
    ) = word(front, "$sentence<br>translation", options)

    fun gap(
        front: String,
        sentence: String,
    ) = gaps.gap(translated(front, sentence))

    fun raw(
        front: String,
        example: String?,
    ) = gaps.gap(word(front, example, options))

    fun all() = words.mapNotNull(gaps::gap)
}

/** Every word with every sentence. `_` stands for the word without what is before it. */
private fun rows(
    words: String,
    vararg sentences: String,
) = words.split(", ").flatMap { front -> sentences.map { front to it.replace("_", front.substringAfter(' ')) } }

private val german =
    GapDeck(
        listOf("die", "der", "das"),
        rows(
            "der Garten, der Tisch, der Hafen, der Mantel, der Koffer",
            "Der _ ist neu.",
            "Wir sehen den _.",
            "Er steht neben dem _.",
            "Das ist der alte _.",
        ) +
            rows(
                "die Lampe, die Tasse, die Brücke, die Wolke, die Schule",
                "Die _ ist neu.",
                "Wir sehen die _.",
                "Er steht neben der _.",
                "Hier sind viele _n.",
            ) +
            rows(
                "das Messer, das Fenster, das Zimmer, das Kissen, das Ufer",
                "Das _ ist neu.",
                "Wir sehen das _.",
                "Er steht neben dem _.",
                "Die Farbe des _s ist schön.",
            ) +
            listOf(
                "das Beispiel" to "Ich gebe dir ein Beispiel.",
                "das Bargeld" to "Hast du Bargeld?",
                "das Obst" to "Magst du Obst?",
            ),
    )

private val spanish =
    GapDeck(
        listOf("la", "el"),
        rows(
            "la casa, la mesa, la silla, la puerta, la ventana",
            "La _ es nueva.",
            "Vemos la _.",
            "Pinto las _s.",
        ) +
            rows(
                "el libro, el coche, el vaso, el plato, el banco",
                "El _ es nuevo.",
                "Vemos el _.",
                "Compro los _s.",
                "Está en el _.",
                "Hay algo en _.",
            ),
    )

private suspend fun FunSpecContainerScope.gapTests(
    deck: GapDeck,
    vararg cases: Pair<Pair<String, String>, Triple<String, String, String>?>,
) = withData<Pair<Pair<String, String>, Triple<String, String, String>?>>(
    { (question, _) -> "${question.first}: ${question.second}" },
    cases.toList(),
) { (question, expected) ->
    val (front, sentence) = question
    val gap = deck.gap(front, sentence)
    gap?.run { Triple(this.sentence, answer, hint) } shouldBe expected
    if (gap != null) gap.sentence.replace(GAP, gap.answer) shouldBe sentence
}

class SentenceGapSpec :
    FunSpec({
        context("German") {
            gapTests(
                german,
                "der Kampf" to "Ich sehe den Kampf." to Triple("Ich sehe […] Kampf.", "den", "der"),
                "die Reihe" to "Wir sitzen in der ersten Reihe." to null,
                "die Reihe" to "Wir sitzen in der Reihe." to Triple("Wir sitzen in […] Reihe.", "der", "die"),
                "der Käse" to "Das ist Käse." to null,
                "die Kartoffeln" to "Das sind Kartoffeln." to null,
                "die Kartoffel" to "Das sind Kartoffeln." to Triple("Das sind […].", "Kartoffeln", "Kartoffel"),
                "das Brot" to "Die kaufen Brot." to null,
                "das Lied" to "Das Lied ist alt." to Triple("[…] Lied ist alt.", "Das", "das"),
                "das Beispiel" to "Ich gebe dir ein Beispiel." to null,
                "das Beispiel" to "Ich gebe dir zwei Beispiele." to Triple("Ich gebe dir zwei […].", "Beispiele", "Beispiel"),
                "das Bargeld" to "Hast du Bargeld?" to null,
                "leise" to "Bitte sprich mit leiser Stimme." to Triple("Bitte sprich mit […] Stimme.", "leiser", "leise"),
                "manchmal" to "Manchmal koche ich." to null,
                "ab|biegen" to "Hier darf man nicht abbiegen." to null,
                "wandern" to "Ich wandere, und du wanderst." to null,
                "wandern" to "Ich bleibe hier." to null,
                "das Geld" to "Was ist das? Geld!" to null,
                "der Garten" to "Ich mag den „Garten der Rosen“." to
                    Triple("Ich mag […] „Garten der Rosen“.", "den", "der"),
                "rot" to "Ich esse rote Äpfel und Brot." to Triple("Ich esse […] Äpfel und Brot.", "rote", "rot"),
                "Lehrer/in" to "Wir haben zwei Lehrerinnen." to null,
                "Kind,-er" to "Wir spielen mit Kindern." to null,
                "sich freuen" to "Wir freuten uns." to null,
                "der Kampf" to "Hier ist […], ich sehe den Kampf." to null,
                "leise" to "[…] mit leiser Stimme." to null,
                "leise" to "Leiser!" to null,
            )
        }

        context("Spanish") {
            gapTests(
                spanish,
                "la casa" to "Vivo en las casas." to Triple("Vivo en […] casas.", "las", "la"),
                "la calle" to "La calle es larga." to Triple("[…] calle es larga.", "La", "la"),
                "el árbol" to "Veo los árboles." to Triple("Veo los […].", "árboles", "árbol"),
                // "en" often stands before such words, too, but also before their article.
                "el tren" to "Viajamos en tren." to null,
                "el tren" to "Viajamos en el tren." to Triple("Viajamos en […] tren.", "el", "el"),
                "rojo" to "Tengo dos coches rojos." to Triple("Tengo dos coches […].", "rojos", "rojo"),
            )
        }

        test("Japanese has no spaces, so nothing can be told apart") {
            GapDeck(
                emptyList(),
                rows("猫, 美味しい, 食べる, ありがとう", "_。", "_です。", "はい、_よ。", "これは_ですか。"),
            ).all().shouldBeEmpty()
        }

        test("a deck too small to learn from hides no word before a noun") {
            GapDeck(listOf("die", "der"), rows("der Garten, der Tisch", "Wir sehen den _.")).all().shouldBeEmpty()
        }

        test("the second line is the meaning, and the recording is the sentence's") {
            german.raw("leise", "Er singt <b>leiser</b>.<br>He sings&nbsp;more quietly.<br>[sound:s1.mp3]") shouldBe
                Gap("Er singt […].", "leiser", "leise", "He sings more quietly.", "s1.mp3")
            german.raw("leise", "Er singt leiser.<br>He sings more quietly.")?.audio shouldBe null
        }

        context("a second line with the answer or the form is no translation") {
            withData(
                "leise" to "Er singt leiser.<br>Er singt leiser.",
                "leise" to "Er singt leiser.<br>Sie spricht LEISER.",
                "der Kampf" to "Ich sehe den Kampf.<br>Er verliert den Kampf.",
                "der Kampf" to "Ich sehe den Kampf.<br>Kampf!",
                "der Kampf" to "Ich sehe den Kampf.<br>Den sehe ich.",
            ) { (front, example) -> german.raw(front, example) shouldBe null }
        }

        test("a word is hidden before others only if that is common in the deck") {
            fun deck(size: Int) =
                GapDeck(
                    listOf("la", "el"),
                    List(size) { "el libro" to "Vemos el libro." } + List(5) { "el libro" to "Vemos ese libro." },
                )
            deck(120).gap("el coche", "Vemos ese coche.")?.answer shouldBe "ese"
            deck(121).gap("el coche", "Vemos ese coche.") shouldBe null
            deck(121).gap("el coche", "Vemos el coche.")?.answer shouldBe "el"
        }

        test("a word that stands before the value of other words is no lead") {
            val withoutArticle = rows("el tren, el coche, el barco, el metro, el avión", "Viajamos en _.")
            val rows = withoutArticle + rows("la casa, la mesa, la silla, la puerta, la ventana", "Está en la _.")
            GapDeck(listOf("la", "el"), withoutArticle).gap("el taxi", "Viajamos en taxi.")?.answer shouldBe "en"
            GapDeck(listOf("la", "el"), rows).gap("el taxi", "Viajamos en taxi.") shouldBe null
            GapDeck(listOf("la", "el"), rows).gap("la calle", "Está en la calle.")?.answer shouldBe "la"

            // A German deck whose field to choose from isn't the article.
            val bare = rows("im Januar, im Februar, im April, im Juni, im Juli", "Heute ist _.")
            val german = bare + rows("am Montag, am Dienstag, am Freitag, am Samstag, am Sonntag", "Es ist am _.")
            GapDeck(listOf("im", "am"), bare).gap("im August", "Heute ist August.")?.answer shouldBe "ist"
            GapDeck(listOf("im", "am"), german).gap("im August", "Heute ist August.") shouldBe null
            GapDeck(listOf("im", "am"), german).gap("am Mittwoch", "Es ist am Mittwoch.")?.answer shouldBe "am"
        }

        test("an invisible mark can join the parts of a word") {
            GapDeck(emptyList(), emptyList()).gap("رفته", "من رفته\u200Cام.") shouldBe
                Gap("من $GAP.", "رفته\u200Cام", "رفته", "translation", null)
        }

        test("a very long word is not asked") {
            val long = "a".repeat(101)
            GapDeck(emptyList(), emptyList()).gap(long, "Dos ${long}s altos.") shouldBe null
        }

        test("no translation, no gap") {
            german.raw("leise", "Er singt leiser.<br>[sound:s1.mp3]") shouldBe null
            german.raw("leise", null) shouldBe null
        }

        test("spelled with combining marks") {
            spanish.gap("a\u0301rbol", "Dos árboles altos.")?.answer shouldBe "árboles"
        }

        test("hostile examples take little time") {
            val texts = listOf("a-", "a ", "<", "&", "a\u0301", "leiser ", "𝒜").map { it.repeat(20_000 / it.length) }
            val gaps = SentenceGaps()
            measureTime {
                for (text in texts) {
                    val item = word("der $text", "$text<br>$text", listOf("der", "die"))
                    gaps.learn(item)
                    gaps.gap(item)
                    gaps.learn(word("der leise", "$text leiser<br>$text", listOf("der", "die")))
                    gaps.gap(word("leise", "$text leiser<br>$text"))
                }
            } shouldBeLessThan 5.seconds
        }
    })

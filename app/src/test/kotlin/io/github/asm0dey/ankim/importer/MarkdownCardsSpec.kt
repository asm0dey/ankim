package io.github.asm0dey.ankim.importer

import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.ItemKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeUnique
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

private fun sides(text: String) = parseMarkdownCards(text).map { it.front to it.back }

class MarkdownCardsSpec :
    FunSpec({
        context("the user's own file") {
            val cards =
                parseMarkdownCards(
                    MarkdownCardsSpec::class.java
                        .getResource("/markdown/pronouns-articles.md")
                        .shouldNotBeNull()
                        .readText(),
                )

            test("has 32 cards with different keys") {
                cards shouldHaveSize 32
                cards.map { it.sourceKey }.shouldBeUnique()
                cards.count { it.kind == ItemKind.GAP } shouldBe 12
            }
            test("a question and its answer are a plain card") {
                val card = cards.single { it.front == "Dative: Masculine (der)" }
                card.kind shouldBe ItemKind.PLAIN
                card.back shouldBe "dem"
                card.gap shouldBe null
            }
            test("a sentence with a gap is a gap card") {
                val card = cards.single { it.front == "Accusative Masculine: Ich habe einen Hund." }
                card.kind shouldBe ItemKind.GAP
                card.back shouldBe "einen"
                card.gap shouldBe Gap("Accusative Masculine: Ich habe […] Hund.", "einen", null, null, null, null)
            }
            test("two gaps give two cards, each hiding one") {
                cards.takeLast(2).map { it.gap?.sentence to it.back } shouldBe
                    listOf(
                        "(Dative) Wir geben […] Kindern die Äpfel." to "den",
                        "(Dative) Wir geben den Kindern […] Äpfel." to "die",
                    )
            }
        }

        test("keys depend on the text only") {
            val key = parseMarkdownCards("Q: a\nA: b").single().sourceKey
            parseMarkdownCards("---\r\nname = \"x\"\r\n---\r\n\r\nQ: c\r\nA: d\r\n\r\nQ: a\r\nA: b\r\n")[1].sourceKey shouldBe key
            parseMarkdownCards("Q: a\nA: c").single().sourceKey shouldNotBe key
        }
        test("texts can have several lines, and the same entry counts once") {
            sides("\uFEFFQ: a\nb\n\nA: c\n\nd\n---\nstray\nQ: a\nb\n\nA: c\n\nd") shouldBe listOf("a\nb" to "c\nd")
        }
        test("a blank in a question makes a gap card, a long gap a plain one") {
            parseMarkdownCards("Q: Ich helfe ___ Mann.\nA: dem").single().gap?.answer shouldBe "dem"
            val long = parseMarkdownCards("C: Er sagt, [dass er nicht kommt].").single()
            long.kind shouldBe ItemKind.PLAIN
            (long.front to long.back) shouldBe ("Er sagt, […]." to "Er sagt, dass er nicht kommt.")
        }
        test("spaces inside a gap belong to the sentence") {
            for (text in listOf("C: Ich habe[ eine] Katze", "C: Ich habe [eine ]Katze", "C: Ich habe [ eine ] Katze")) {
                val card = parseMarkdownCards(text).single()
                card.front shouldBe "Ich habe eine Katze"
                card.gap?.sentence shouldBe "Ich habe […] Katze"
                card.back shouldBe "eine"
            }
        }
        test("a quoted omission is no gap") {
            parseMarkdownCards("Q: What does […] mean?\nA: omission").single().kind shouldBe ItemKind.PLAIN
            parseMarkdownCards("C: What does […] mean?").shouldBeEmpty()
        }
        test("entries that are too long or have too many gaps are skipped and counted, the others stay") {
            val long = "Q: a\nA: ${"b".repeat(3_000_000)}"
            val gaps = "C: ${"[a] b ".repeat(8_000)}"
            val text = "Q: a\nA: b\n\n$long\n\n$gaps\n\nQ: no answer\n\nC: [ein] Hund"
            parseMarkdownCards(text).map { it.back } shouldBe listOf("b", "ein")
            skippedMarkdownEntries(text) shouldBe 3
            parseMarkdownCards("C: ${"[a] b ".repeat(20)}") shouldHaveSize 20
            parseMarkdownCards("C: ${"[a] b ".repeat(21)}").shouldBeEmpty()
        }
        test("incomplete entries are left out") {
            parseMarkdownCards("just text\n\nQ: no answer\n\nQ:\nA: no question\n\nA: alone\n\nC: no gap\n\nC: empty []").shouldBeEmpty()
        }
    })

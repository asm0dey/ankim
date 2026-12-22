package io.github.asm0dey.ankim.dictionary

import io.github.asm0dey.ankim.data.Gender
import io.github.asm0dey.ankim.data.Gender.F
import io.github.asm0dey.ankim.data.Gender.M
import io.github.asm0dey.ankim.data.Gender.N
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File
import java.io.FilterInputStream
import java.util.zip.GZIPInputStream

private fun asset() = GZIPInputStream(File("src/main/assets/nouns.tsv.gz").inputStream())

private fun find(
    word: String,
    article: Gender? = null,
): Noun? {
    val card = GermanWord(article, word)
    return NounDictionary(::asset).find(setOf(card))[card]
}

class NounDictionarySpec :
    FunSpec({
        context("the shipped dictionary") {
            test("Hund is masculine, and its main plural is Hunde") {
                val hund = find("Hund")!!
                hund.gender shouldBe M
                hund.plurals.first() shouldBe "Hunde"
            }
            test("Butter is feminine and has no plural") {
                find("Butter") shouldBe Noun("Butter", F, emptyList())
            }
            test("See needs its article") {
                find("See") shouldBe null
                find("See", M)?.gender shouldBe M
                find("See", F)?.gender shouldBe F
                find("See", N) shouldBe null
            }
            test("Mutter keeps the plurals of both its entries, in order") {
                find("Mutter") shouldBe Noun("Mutter", F, listOf("Mütter", "Muttern"))
            }
            test("Band needs its article, and each one has its own plural") {
                find("Band") shouldBe null
                find("Band", N) shouldBe Noun("Band", N, listOf("Bänder"))
                find("Band", M) shouldBe Noun("Band", M, listOf("Bände"))
            }
            test("a word nobody knows and a plural-only word are absent") {
                find("Xyzzy") shouldBe null
                find("Leute") shouldBe null
            }
            test("nouns with two declensions have their main plural") {
                find("Bauer", M)?.plurals?.first() shouldBe "Bauern"
                find("Herr") shouldBe Noun("Herr", M, listOf("Herren"))
                find("Nachbar") shouldBe Noun("Nachbar", M, listOf("Nachbarn"))
                find("Autor") shouldBe Noun("Autor", M, listOf("Autoren"))
            }
            test("a gender the source gives unclearly makes the word need its article") {
                find("Cola") shouldBe null
                find("Cola", F)?.plurals?.first() shouldBe "Colas"
                find("Alter") shouldBe null
                find("Alter", N) shouldBe Noun("Alter", N, listOf("Alter"))
                find("Bund") shouldBe null
                find("Bund", M) shouldBe Noun("Bund", M, listOf("Bünde"))
                find("Gepard") shouldBe null
                find("Gepard", M) shouldBe Noun("Gepard", M, listOf("Geparde", "Geparden"))
            }
            test("a plural-only word is no feminine singular") {
                find("Shorts") shouldBe null
                find("Shorts", F) shouldBe null
            }
            test("a gender that contradicts the last part of the word or its suffix is left out") {
                listOf("Kondenswasser", "Beefsteak", "Kamerafrau", "Schlußstein", "Zarentum", "Elektrik").forEach {
                    find(it) shouldBe null
                }
            }
            test("everyday words that only look like such compounds stay") {
                find("Antwort")?.gender shouldBe F
                find("Kartoffel")?.gender shouldBe F
                find("Samstag")?.gender shouldBe M
                find("Haustier")?.gender shouldBe N
                find("Kuchen")?.gender shouldBe M
            }
            test("case matters") {
                find("hund") shouldBe null
            }
        }

        context("lookup") {
            val rows = "Laptop\tm:n\tLaptops\nBuch\tn\tBücher\nBuch\tn\tBücher\nObst\tn\t\n"

            test("a gender list is ambiguous until the card has an article") {
                val dictionary = NounDictionary { rows.byteInputStream() }
                val withArticle = GermanWord(N, "Laptop")
                dictionary.find(setOf(GermanWord(null, "Laptop"), withArticle)) shouldBe
                    mapOf(withArticle to Noun("Laptop", N, listOf("Laptops")))
            }
            test("a plural that two entries share is listed once") {
                val card = GermanWord(null, "Buch")
                NounDictionary { rows.byteInputStream() }.find(setOf(card)) shouldBe
                    mapOf(card to Noun("Buch", N, listOf("Bücher")))
            }
            test("a whole deck reads the file once and closes it") {
                var opened = 0
                var closed = 0
                val dictionary =
                    NounDictionary {
                        opened++
                        object : FilterInputStream(rows.byteInputStream()) {
                            override fun close() {
                                closed++
                                super.close()
                            }
                        }
                    }
                dictionary.find(setOf(GermanWord(null, "Buch"), GermanWord(N, "Obst"), GermanWord(M, "Obst"))).keys shouldBe
                    setOf(GermanWord(null, "Buch"), GermanWord(N, "Obst"))
                opened shouldBe 1
                closed shouldBe 1
            }
        }

        context("parseGermanWord") {
            withData(
                nameFn = { (text, expected) -> "\"$text\" is ${expected.article} ${expected.word}" },
                "der Hund, -e" to GermanWord(M, "Hund"),
                "Hund (m)" to GermanWord(M, "Hund"),
                "die Katze / Katzen" to GermanWord(F, "Katze"),
                "  das  Buch " to GermanWord(N, "Buch"),
                "Hund" to GermanWord(null, "Hund"),
                "Das Auto" to GermanWord(N, "Auto"),
                "das\u00a0Haus, \u00a8-er" to GermanWord(N, "Haus"),
                "der Hund, des Hundes, die Hunde" to GermanWord(M, "Hund"),
                "das i-Tüpfelchen" to GermanWord(N, "i-Tüpfelchen"),
                "die Bank (Geldinstitut), -en" to GermanWord(F, "Bank"),
                // A decomposed umlaut, as macOS writes it.
                "das Ma\u0308dchen" to GermanWord(N, "Mädchen"),
                // The gender after the noun.
                "See, der" to GermanWord(M, "See"),
                "See (f.)" to GermanWord(F, "See"),
                "Laptop (m/n)" to GermanWord(null, "Laptop"),
            ) { (text, expected) -> parseGermanWord(text) shouldBe expected }
        }

        context("text that is not one noun has no article and finds nothing") {
            val texts =
                listOf(
                    "",
                    " ",
                    "der",
                    "gehen",
                    "das stimmt",
                    "Der Hund schläft.",
                    "Hund, komm her!",
                    "der/die Angestellte",
                    "die Hunde (Pl.)",
                    "die Lehrer (Plural)",
                    "der Hund (f)",
                    "(m)",
                    ", -e",
                    "((",
                )
            withData(nameFn = { "\"$it\"" }, texts) { parseGermanWord(it).article shouldBe null }
            test("in the shipped dictionary") {
                NounDictionary(::asset).find(texts.map(::parseGermanWord).toSet()).shouldBeEmpty()
            }
        }
    })

package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.fsrs.Rating
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.core.spec.style.scopes.FunSpecContainerScope
import io.kotest.datatest.withData
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import java.util.Locale
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

private data class Answer(
    val typed: String,
    val accepted: List<String>,
    val allowTypo: Boolean,
    val expected: Verdict,
)

private fun answer(
    typed: String,
    accepted: String,
    allowTypo: Boolean,
    rating: Rating,
    note: String? = null,
) = Answer(typed, listOf(accepted), allowTypo, Verdict(rating, note))

private suspend fun FunSpecContainerScope.check(vararg answers: Answer) =
    withData<Answer>({ "'${it.typed}' for ${it.accepted}, typo ${it.allowTypo}" }, answers.toList()) {
        checkTyped(it.typed, it.accepted, it.allowTypo) shouldBe it.expected
    }

private suspend fun FunSpecContainerScope.allGood(vararg answers: Pair<String, String>) =
    check(*answers.map { (typed, accepted) -> answer(typed, accepted, false, Rating.GOOD) }.toTypedArray())

private suspend fun FunSpecContainerScope.allWrong(vararg answers: Pair<String, String>) =
    check(*answers.map { (typed, accepted) -> answer(typed, accepted, true, Rating.AGAIN) }.toTypedArray())

private fun checkTyped(
    typed: String,
    accepted: List<String>,
    allowTypo: Boolean,
    hint: String? = null,
    alsoFits: List<String> = emptyList(),
    notTypos: List<String> = emptyList(),
) = checkTyped(typed, Exercise.Type(1, 1, "prompt", hint, accepted, allowTypo, alsoFits, notTypos))

class AnswerCheckSpec :
    FunSpec({
        context("the table of the plan") {
            check(
                answer("Hunde", "Hunde", false, Rating.GOOD),
                answer(" hunde ", "Hunde", false, Rating.GOOD),
                answer("strasse", "Straße", false, Rating.GOOD),
                answer("Mutter", "Mütter", true, Rating.AGAIN, "Check the accents: Mütter"),
                answer("manana", "mañana", true, Rating.AGAIN, "Check the accents: mañana"),
                answer("Geburstag", "Geburtstag", true, Rating.HARD),
                answer("Geburstag", "Geburtstag", false, Rating.AGAIN),
                answer("gato", "pato", true, Rating.AGAIN),
                Answer("Muttern", listOf("Mütter", "Muttern"), false, Verdict(Rating.GOOD)),
                answer("abbiegen", "ab|biegen", false, Rating.GOOD),
                answer("amigo", "amigo|amiga", false, Rating.GOOD),
                answer("biegen", "ab|biegen", false, Rating.AGAIN),
                answer("denken an", "denken an +Akk", false, Rating.GOOD),
                answer("кошка", "ко\u0301шка", false, Rating.GOOD),
                answer("食べる", "食べる(たべる)", false, Rating.GOOD),
                answer("", "Hunde", true, Rating.AGAIN),
            )
        }

        context("case, spaces, punctuation, brackets and words with a plus never matter") {
            allGood(
                "echt" to "echt?",
                "entweder oder" to "entweder … oder",
                "wie gehts" to "Wie geht’s?",
                "geht´s" to "geht's",
                "мʼята" to "м'ята",
                "STRAẞE" to "Straße",
                "ΟΔΟΣ" to "οδός".replace("ό", "ο"),
                "ｃａｓａ" to "casa",
                "sich freuen" to "(sich) freuen",
                "freuen" to "(sich) freuen",
                "freuen (sich)" to "freuen",
                "essen" to "essen (a, (b), c)",
                "食べる" to "食べる（たべる）",
                "Müll" to "Mu\u0308ll",
                "EMail" to "E-Mail",
            )
        }

        context("each part is right, and so is the whole") {
            allGood(
                "herunter" to "herunter-, runter-",
                "runter" to "herunter-, runter-",
                "herunter runter" to "herunter-, runter-",
                "coche" to "coche; carro / auto",
                "carro" to "coche; carro / auto",
                "auto" to "coche; carro / auto",
                "sich freuen" to "(sich) freuen, jubeln",
                "amiga" to "amigo|amiga",
                "amigo|amiga" to "amigo|amiga",
                "buena amiga" to "bueno|buena amigo|amiga",
                "Hund" to "Hund | Köter",
                "いぬ" to "いぬ、わんこ",
                "Direktoren" to "Direktoren /",
                "3,50" to "3,50",
                "Adios" to "¡Hola! / ¡Adiós!".replace("ó", "o"),
                "wirklich" to "echt?, wirklich?",
                "La cuenta por favor" to "La cuenta, por favor.",
            )
        }

        context("wrong") {
            allWrong(
                "3" to "3,50",
                "bitte" to "Die Karte, bitte.",
                "por favor" to "¡La cuenta, por favor! (formal)",
                "b" to "essen (a, b), trinken",
                "Dat" to "denken an +Akk, +Dat",
                "Akk" to "denken an +Akk",
                "Hund, Katze" to "Hund",
                "?" to "Hund?",
                " " to "?",
                "buena amigo" to "bueno|buena amigo|amiga",
            )
        }

        context("a part of a sentence isn't the whole, whatever ends or closes it") {
            allWrong(
                "bitte" to "„Die Speisekarte, bitte.“",
                "bitte" to "\"Die Speisekarte, bitte.\"",
                "bitte" to "»Die Speisekarte, bitte!« (formal)",
                "bitte" to "Die Speisekarte; bitte.",
                "por favor" to "«La cuenta, por favor.»",
                "por favor" to "“¡La cuenta, por favor!”",
                "جناب" to "شکریہ، جناب۔",
                "Γιάννη" to "Εσύ, Γιάννη\u037E",
                "պարոն" to "Այո, պարոն։",
                "gut" to "Also …, gut.",
            )
            allGood(
                "Die Speisekarte, bitte" to "„Die Speisekarte, bitte.“",
                "laufen" to "gehen, laufen …",
                "laufen" to "gehen, laufen...",
                "correr" to "andar, correr…",
                "Hallo" to "„Hallo!“, „Guten Tag!“",
                "Guten Tag" to "„Hallo!“, „Guten Tag!“",
                "Hola" to "«¡Hola!», «¡Buenos días!»",
                "ለ" to "ሀ፣ ለ",
                "ለ" to "ሀ፤ ለ",
                "պարոն" to "այո՝ պարոն",
            )
        }

        test("another form or another word of the deck is no typo") {
            val notTypos = listOf("Kirchen", "die Kirchen", "Kirsche", "die Kirsche")
            for (typed in listOf("Kirchen", "die kirchen", "Kirsche", "die Kirsche")) {
                checkTyped(typed, listOf("die Kirche", "Kirche"), true, notTypos = notTypos) shouldBe Verdict(Rating.AGAIN)
            }
            checkTyped("Kirhce", listOf("die Kirche", "Kirche"), true, notTypos = notTypos) shouldBe Verdict(Rating.HARD)
            checkTyped("puerto", listOf("la puerta", "puerta"), true, notTypos = listOf("puerto")) shouldBe Verdict(Rating.AGAIN)
        }

        test("another word that fits gets a second try") {
            val german = listOf("an|bieten", "bieten")
            checkTyped("anbieten", listOf("vor|schlagen"), true, alsoFits = german) shouldBe
                Verdict(null, "That fits too. This one starts with “v”.")
            checkTyped("Bieten", listOf("vor|schlagen"), true, alsoFits = german).rating shouldBe null
            checkTyped("vorschlagen", listOf("vor|schlagen"), true, alsoFits = german) shouldBe Verdict(Rating.GOOD)
            checkTyped("vorschlage", listOf("vor|schlagen"), true, alsoFits = german) shouldBe Verdict(Rating.HARD)
            checkTyped("coche", listOf("el auto", "auto"), true, alsoFits = listOf("el coche", "coche")) shouldBe
                Verdict(null, "That fits too. This one starts with “a”.")
            checkTyped("coche", listOf("¿(el) Óscar?"), true, alsoFits = listOf("coche")).note shouldBe
                "That fits too. This one starts with “Ó”."
            // Without its lead value, it is the same word.
            checkTyped("Band", listOf("die Band", "Band"), true, alsoFits = listOf("der Band", "Band")) shouldBe Verdict(Rating.GOOD)
        }

        test("the note never cuts a character in half") {
            checkTyped("coche", listOf("🚗"), true, alsoFits = listOf("coche")).note shouldBe "That fits too. This one starts with “🚗”."
        }

        test("comparing with a whole deck takes a shorter way to the same result") {
            val texts =
                listOf(
                    "Straße",
                    "strasse",
                    "vecino, amiga",
                    "Amiga!",
                    "ab-, zu",
                    "zu",
                    "Wie geht’s?",
                    "wie gehts",
                    "ΟΔΟΣ, οδός",
                    "οδοσ",
                    "ја, ты",
                    "ты",
                    "食べる",
                    "食べる（たべる）",
                    "a,, b",
                    ", a",
                    "a;b",
                    "ﬁn, x",
                    "fin",
                    "ı, I, İ",
                    "i",
                    "ﾊﾟｽ, ﾊ",
                    "パス",
                    "ко\u0301шка",
                    "кошка",
                    "Ja, gut.",
                    "gut",
                    "a|b",
                    "ab",
                    "Kirche",
                    "Kirsche",
                    "Kirchen",
                    "Krische",
                    "iKrche",
                    "Kirceh",
                    "die Kirche",
                    "Kirhe, Dom",
                    "Dom",
                    "",
                    "…",
                    "?",
                    "!?",
                    "- ?",
                    "schließen",
                    "schießen",
                    "die Größen",
                    "Größe",
                    "Größen",
                    "die Straßen",
                    "Straßen",
                    "Straße",
                    "Straßenfest",
                    "oﬃcina",
                    "oficina",
                    "ﬁnanzas",
                    "ﬁnanza",
                    "conﬁanza",
                    "conﬁanzas",
                    "éééééé",
                    "e\u0301e\u0301e\u0301e\u0301e\u0301",
                    "각각각각각각",
                    "각각각각각",
                    "𐐨𐐨𐐨𐐨𐐨𐐨",
                    "𐐨𐐨𐐨𐐨𐐨",
                    "abcde𐐨f",
                    "abcdef",
                )
            for (one in texts) {
                val set = AnswerSet(listOf(one))
                for (other in texts) {
                    set.shares(other) shouldBe answerKeys(one).any(answerKeys(other)::contains)
                    val isTypo = checkTyped(other, listOf(one), true).rating == Rating.HARD
                    if (isTypo) set.isClose(other) shouldBe true
                }
            }
            for (typo in listOf("Kirsche", "Kirchen", "iKrche", "Kirceh", "Kirhe, Dom")) {
                AnswerSet(listOf("Kirche")).isClose(typo) shouldBe true
            }
            AnswerSet(listOf("Kirche")).isClose("Kirche") shouldBe false
            AnswerSet(listOf("Kirche")).isClose("Dom") shouldBe false
        }

        test("whatever is a typo is found in the deck") {
            val random = Random(1)
            val letters =
                listOf(
                    "a",
                    "b",
                    "É",
                    "e\u0301",
                    "ß",
                    "ﬁ",
                    "ﬃ",
                    "ŉ",
                    "ǆ",
                    "İ",
                    "각",
                    "\u1100\u1161",
                    "ﾊﾟ",
                    "㌔",
                    "𐐀",
                    "𝒜",
                    "й",
                    "-",
                    "’",
                    " ",
                )
            var typos = 0
            repeat(20_000) {
                val one = List(random.nextInt(4, 10)) { letters.random(random) }
                val at = random.nextInt(one.size)
                val changed = one.toMutableList()
                when (random.nextInt(4)) {
                    0 -> changed.add(at, letters.random(random))
                    1 -> changed.removeAt(at)
                    2 -> changed[at] = letters.random(random)
                    else -> changed.add(random.nextInt(one.size), changed.removeAt(at))
                }
                val answer = one.joinToString("")
                val typed = changed.joinToString("")
                if (checkTyped(typed, listOf(answer), true).rating == Rating.HARD) {
                    typos++
                    withClue("$typed for $answer") { AnswerSet(listOf(answer)).isClose(typed) shouldBe true }
                }
            }
            typos shouldBeGreaterThan 1000
        }

        test("without any letter, the text itself counts") {
            checkTyped("?", listOf("?"), false).rating shouldBe Rating.GOOD
            checkTyped("!", listOf("?"), true).rating shouldBe Rating.AGAIN
            checkTyped("😀", listOf("❤\uFE0F"), true).rating shouldBe Rating.AGAIN
            checkTyped("", listOf(""), true).rating shouldBe Rating.AGAIN
            checkTyped("Hund", emptyList(), true).rating shouldBe Rating.AGAIN
        }

        context("a typo is one letter of a long word") {
            check(
                answer("Geburtsstag", "Geburtstag", true, Rating.HARD),
                answer("Geburtstak", "Geburtstag", true, Rating.HARD),
                answer("Geburtstga", "Geburtstag", true, Rating.HARD),
                answer("Geburtsatg", "Geburtstag", true, Rating.HARD),
                answer("Gebrustga", "Geburtstag", true, Rating.AGAIN),
                answer("la ventanna", "la ventana", true, Rating.HARD),
                answer("le ventana", "la ventana", true, Rating.AGAIN),
                answer("la casaa", "la casa", true, Rating.AGAIN),
                answer("abbigen", "ab|biegen", true, Rating.HARD),
                answer("собка", "соба\u0301ка", true, Rating.HARD),
                answer("123457", "123456", true, Rating.AGAIN),
            )
        }

        context("a difference of accents only is no typo, also when the letter can't be taken apart") {
            check(
                answer("glupota", "głupota", true, Rating.AGAIN, "Check the accents: głupota"),
                answer("kapi", "kapı", true, Rating.AGAIN, "Check the accents: kapı"),
                answer("ventaná", "ventana", true, Rating.AGAIN, "Check the accents: ventana"),
                answer("runter uber", "herunter, runter über (etw.)", true, Rating.AGAIN, "Check the accents: runter über"),
            )
        }

        test("the base form gets a note of its own") {
            val wrongForm = Verdict(Rating.AGAIN, "Right word, wrong form")
            checkTyped("der", listOf("dem"), false, "der") shouldBe wrongForm
            checkTyped("La", listOf("las"), false, "la") shouldBe wrongForm
            checkTyped("Mutter", listOf("Mütter"), false, "Mutter") shouldBe wrongForm
            checkTyped("biegen", listOf("biegend"), true, "biegen") shouldBe wrongForm
            checkTyped("das", listOf("Das"), false, "das") shouldBe Verdict(Rating.GOOD)
            checkTyped("den", listOf("dem"), false, "der") shouldBe Verdict(Rating.AGAIN)
        }

        test("the phone's language changes nothing") {
            val locale = Locale.getDefault()
            try {
                Locale.setDefault(Locale.forLanguageTag("tr"))
                checkTyped("ICH", listOf("ich"), false).rating shouldBe Rating.GOOD
            } finally {
                Locale.setDefault(locale)
            }
        }

        test("hostile answers take little time") {
            val texts =
                listOf("a|", "aaa|aab|", "(", "()", "(a,", "a,", "a ", "+a ", "a\u0301", "´", "𝒜", "abcdef").map {
                    it.repeat(20_000 / it.length)
                }
            measureTime {
                for (text in texts) for (typed in listOf("Hunde", text.drop(1))) checkTyped(typed, listOf(text), true, text)
            } shouldBeLessThan 5.seconds
        }
    })

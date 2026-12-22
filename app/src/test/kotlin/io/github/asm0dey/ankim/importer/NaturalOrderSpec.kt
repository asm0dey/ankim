package io.github.asm0dey.ankim.importer

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlin.math.sign

class NaturalOrderSpec :
    FunSpec({
        test("numbers go by their value, in the digits of any script") {
            val names = listOf("A1", "A1::2", "A1::02 b", "A1::10", "B1::01", "B1::٣", "B1::12", "Ä::1")
            names.reversed().sortedWith(naturalOrder) shouldContainExactly names
        }

        test("it is an order, whatever the names mix") {
            val parts = listOf("", "1", "01", "٣", "3", "१२", "7٣", " ", "!", "a", "é", "語", "𝟗", "::")
            val names = parts.flatMap { a -> parts.flatMap { b -> listOf("$a$b", "${a}x$b") } }.distinct()
            val signs = names.map { a -> IntArray(names.size) { naturalOrder.compare(a, names[it]).sign } }
            for (a in names.indices) {
                for (b in names.indices) {
                    withClue("${names[a]} and ${names[b]}") {
                        signs[a][b] shouldBe -signs[b][a]
                        (signs[a][b] == 0) shouldBe (a == b)
                    }
                    if (signs[a][b] < 0) {
                        val wrong = names.indices.find { signs[b][it] < 0 && signs[a][it] >= 0 }
                        withClue("${names[a]} < ${names[b]} < ${wrong?.let(names::get)}") { wrong shouldBe null }
                    }
                }
            }
        }
    })

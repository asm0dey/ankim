package io.github.asm0dey.ankim.importer

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe

class DeckNodeSpec :
    FunSpec({
        val tree =
            deckTree(
                listOf(
                    AnkiDeck(1, "Course", 0),
                    AnkiDeck(2, "Course::Part 10", 5),
                    AnkiDeck(3, "Course::Part 2", 7),
                    AnkiDeck(4, "Course::Part 2::Verbs", 3),
                    AnkiDeck(5, "Course::Part 2::Empty", 0),
                    AnkiDeck(6, "Default", 0),
                    AnkiDeck(7, "Lost::Child", 1),
                ),
            )
        val course = tree.first()
        val (two, ten) = course.children
        val verbs = two.children.single()

        test("levels come in the order of their numbers, with the notes below them, and without empty decks") {
            tree.map { it.label } shouldContainExactly listOf("Course", "Lost")
            course.children.map { it.label } shouldContainExactly listOf("Part 2", "Part 10")
            listOf(course, two, verbs, ten).map { it.noteCount } shouldContainExactly listOf(15, 10, 3, 5)
            two.ownNoteCount shouldBe 7
            verbs.name shouldBe "Course::Part 2::Verbs"
        }
        test("a ticked deck brings the ticked ones below along") {
            val all = course.branch().toSet()
            tree.leads(all) shouldContainExactly listOf(course)
            course.withTicked(all) shouldBe setOf(1L, 2L, 3L, 4L)
        }
        test("ticked decks whose parent isn't ticked stay apart") {
            val ticked = setOf(two, verbs, ten)
            tree.leads(ticked) shouldContainExactly listOf(two, ten)
            tree.leads(ticked).map { it.withTicked(ticked) } shouldContainExactly listOf(setOf(3L, 4L), setOf(2L))
        }
        test("a deck below one that isn't ticked is a deck of its own") {
            val ticked = setOf(course, ten, verbs)
            tree.leads(ticked) shouldContainExactly listOf(course, verbs)
            course.withTicked(ticked) shouldBe setOf(1L, 2L)
        }
        test("a name with a million levels does no harm") {
            val deep = deckTree(listOf(AnkiDeck(1, "a::".repeat(1_000_000), 1))).single()
            deep.branch() shouldHaveSize 10
            deep
                .branch()
                .last()
                .name.length shouldBe 200
        }
    })

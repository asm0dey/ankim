package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe

private fun load(
    secondsPerAnswer: Float = 12f,
    minutesPerDay: Float = 15f,
    dueCount: Int = 0,
) = Load(secondsPerAnswer, minutesPerDay, dueCount, newToday = 0, grammarToday = 0)

private fun track(
    id: Int,
    item: Int = id,
) = Track(id = id.toLong(), itemId = item.toLong(), kind = TrackKind.UNDERSTAND)

private fun due(
    id: Int,
    recall: Float,
    item: Int = id,
    front: String = "front $item",
) = DueTrack(track(id, item), front, recall)

private fun new(
    id: Int,
    item: Int = id,
    front: String = "front $item",
    isGrammar: Boolean = false,
) = FreshTrack(track(id, item), front, isGrammar)

private fun ids(tracks: List<Track>) = tracks.map { it.id.toInt() }

class SessionPlannerSpec :
    FunSpec({
        context("the time for an answer") {
            test("is 12 seconds until there are 20 answers") {
                secondsPerAnswer(List(19) { 5_000 }) shouldBe 12f
                secondsPerAnswer(List(20) { 5_000 }) shouldBe 5f
            }
            test("is the median, so one long break changes nothing") {
                secondsPerAnswer(List(20) { 5_000L } + 3_000_000) shouldBe 5f
                secondsPerAnswer(List(10) { 4_000L } + List(10) { 6_000L }) shouldBe 5f
            }
            test("never counts more than 60 seconds") {
                secondsPerAnswer(List(20) { 500_000 }) shouldBe 60f
            }
        }

        test("days are never negative, and parts of them count") {
            daysBetween(0, 43_200_000) shouldBe 0.5f
            daysBetween(43_200_000, 0) shouldBe 0f
        }

        test("a session takes 240 seconds, but has 8 to 40 questions") {
            sessionSize(load(secondsPerAnswer = 12f)) shouldBe 20
            sessionSize(load(secondsPerAnswer = 10f)) shouldBe 24
            sessionSize(load(secondsPerAnswer = 60f)) shouldBe 8
            sessionSize(load(secondsPerAnswer = 1f)) shouldBe 40
            sessionSize(load(secondsPerAnswer = 0f)) shouldBe 40
        }

        test("the limit for new items follows the minutes studied, up to the chosen ones") {
            newItemLimit(load(minutesPerDay = 15f), target = 15) shouldBe 9
            newItemLimit(load(minutesPerDay = 4f), target = 15) shouldBe 2
            newItemLimit(load(minutesPerDay = 30f), target = 30) shouldBe 18
            newItemLimit(load(minutesPerDay = 60f), target = 15) shouldBe 9
            newItemLimit(load(minutesPerDay = 0f), target = 15) shouldBe 1
        }

        test("grammar gets at most a third of the new items") {
            grammarLimit(9) shouldBe 3
            grammarLimit(8) shouldBe 2
            grammarLimit(18) shouldBe 6
        }

        test("new items pause above two days' worth of reviews, and go on below one") {
            // 15 minutes at 12 seconds are 75 answers.
            pauseNewItems(false, load(dueCount = 150)) shouldBe false
            pauseNewItems(false, load(dueCount = 151)) shouldBe true
            pauseNewItems(true, load(dueCount = 75)) shouldBe true
            pauseNewItems(false, load(dueCount = 75)) shouldBe false
            pauseNewItems(true, load(dueCount = 74)) shouldBe false
        }

        context("picking tracks") {
            test("takes the best known due tracks first") {
                val due = listOf(due(1, 0.2f), due(2, 0.8f), due(3, 0.5f))
                ids(pickTracks(due, emptyList(), emptyList(), size = 2, newLeft = 9, grammarLeft = 3)) shouldContainExactly listOf(2, 3)
            }
            test("keeps 5 places for new items") {
                val due = List(30) { due(it, 0.9f - it / 100f) }
                val new = List(30) { new(100 + it) }
                ids(pickTracks(due, new, emptyList(), size = 20, newLeft = 9, grammarLeft = 3)) shouldBe
                    (0 until 15) + (100 until 105)
                ids(pickTracks(due, new, emptyList(), size = 20, newLeft = 2, grammarLeft = 3)) shouldBe (0 until 18) + (100 until 102)
            }
            test("keeps none when new items are paused or used up") {
                val due = List(30) { due(it, 0.9f - it / 100f) }
                for (newLeft in listOf(0, -3)) {
                    ids(pickTracks(due, listOf(new(100)), emptyList(), size = 20, newLeft, grammarLeft = 0)) shouldBe (0 until 20).toList()
                }
            }
            test("lets new items take the places that due ones leave free, up to the day's limit") {
                val new = List(30) { new(100 + it) }
                ids(pickTracks(listOf(due(1, 0.9f)), new, emptyList(), size = 20, newLeft = 9, grammarLeft = 3)) shouldBe
                    listOf(1) + (100 until 109)
            }
            test("gives kept places back when the new items can't use them") {
                val due = List(30) { due(it, 0.9f - it / 100f) }
                val new = List(5) { new(100 + it, isGrammar = true) }
                ids(pickTracks(due, new, emptyList(), size = 20, newLeft = 9, grammarLeft = 1)) shouldBe
                    (0 until 15) + 100 + (15 until 19)
            }
            test("takes no more grammar than allowed") {
                val new = List(6) { new(it, isGrammar = it < 4) }
                ids(pickTracks(emptyList(), new, emptyList(), size = 20, newLeft = 9, grammarLeft = 2)) shouldContainExactly
                    listOf(0, 1, 4, 5)
            }
            test("never takes two tracks of one item, or two items with the same front") {
                val due = listOf(due(1, 0.9f, item = 1), due(2, 0.8f, item = 1), due(3, 0.7f, item = 3, front = "front 1"))
                val new = listOf(new(4, item = 1), new(5, item = 5, front = "front 1"), new(6))
                ids(pickTracks(due, new, emptyList(), size = 20, newLeft = 9, grammarLeft = 3)) shouldContainExactly listOf(1, 6)
            }
            test("fills what nothing due or new takes with the weakest early ones") {
                val early = listOf(due(1, 0.99f), due(2, 0.91f), due(3, 0.95f))
                ids(pickTracks(emptyList(), listOf(new(9)), early, size = 2, newLeft = 0, grammarLeft = 0)) shouldContainExactly
                    listOf(2, 3)
                ids(pickTracks(listOf(due(4, 0.5f)), listOf(new(9)), early, size = 3, newLeft = 9, grammarLeft = 3)) shouldContainExactly
                    listOf(4, 9, 2)
                pickTracks(emptyList(), emptyList(), emptyList(), size = 20, newLeft = 9, grammarLeft = 3).shouldBeEmpty()
            }
        }

        test("decks take turns with new items and with grammar, which gets every third place") {
            val words = List(4) { new(10 + it) } + List(2) { new(20 + it, isGrammar = true) }
            val gaps = List(2) { new(30 + it) }
            inTurns(listOf(words, gaps)).map { it.track.id.toInt() } shouldContainExactly listOf(10, 30, 20, 11, 31, 21, 12, 13)
        }
    })

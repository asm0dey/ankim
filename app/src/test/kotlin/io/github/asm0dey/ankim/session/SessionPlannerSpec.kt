package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.LastStart
import io.github.asm0dey.ankim.data.Started
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe

private fun load(
    secondsPerAnswer: Float = 12f,
    minutesPerDay: Float = 15f,
    dueCount: Int = 0,
    plannedPerDay: Float = 0f,
    startedPerDay: Float = 0f,
    rightShare: Float? = null,
) = Load(secondsPerAnswer, minutesPerDay, dueCount, newToday = 0, plannedPerDay, startedPerDay, rightShare)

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
    isFollowUp: Boolean = false,
    deck: Long = 1,
) = FreshTrack(track(id, item), deck, front, isFollowUp)

private fun pickTracks(
    due: List<DueTrack>,
    fresh: List<FreshTrack>,
    early: List<DueTrack>,
    size: Int,
    newLeft: Int,
) = pickTracks(due, fresh, early, size, newLeft, Started(0, 0), followUpsPerNewItem = 1)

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

        context("new items and follow-ups in a day") {
            val newItems = List(20) { new(it) }
            val followUps = List(20) { new(100 + it, isFollowUp = true) }

            /** What is started in sessions of these sizes, one after the other. True for a follow-up. */
            fun day(
                limit: Int,
                sizes: List<Int>,
                before: Started = Started(0, 0),
                perNewItem: Int = 1,
                fresh: List<FreshTrack> = newItems + followUps,
            ): List<Boolean> {
                val started = mutableListOf<Track>()
                for (size in sizes) {
                    val count = started.count { it.id < 100 }
                    val sum = Started(before.newItems + count, before.followUps + started.size - count)
                    val left = fresh.filter { it.track !in started }
                    started += pickTracks(emptyList(), left, emptyList(), size, limit - started.size, sum, perNewItem)
                }
                return started.map { it.id >= 100 }
            }

            /** Several days, each of which goes on from the last. */
            fun days(
                limits: List<Int>,
                perNewItem: Int,
            ) = limits.fold(emptyList<Boolean>()) { all, limit ->
                all + day(limit, listOf(20), startedBefore(all.takeLast(2).reversed(), perNewItem), perNewItem)
            }

            test("alternate, also from day to day") {
                val expected = List(12) { it % 2 == 1 }
                for (limits in listOf(listOf(12), listOf(5, 7), List(6) { 2 }, List(4) { 3 }, List(12) { 1 })) {
                    days(limits, 1) shouldBe
                        expected
                }
            }
            test("give two of three places to follow-ups when many wait, also from day to day") {
                val expected = List(12) { it % 3 != 0 }
                for (limits in listOf(listOf(12), listOf(5, 7), List(6) { 2 }, List(4) { 3 }, List(12) { 1 })) {
                    days(limits, 2) shouldBe
                        expected
                }
            }
            test("don't depend on how the day is cut into sessions") {
                for (sizes in listOf(listOf(5, 5), listOf(5, 2, 1, 1), listOf(8, 1), listOf(7, 2), List(9) { 1 })) {
                    for (before in listOf(Started(0, 0), Started(1, 0), Started(1, 1))) {
                        for (perNewItem in 1..2) day(9, sizes, before, perNewItem) shouldBe day(9, listOf(20), before, perNewItem)
                    }
                }
            }
            test("take all places when the other has none") {
                day(9, listOf(5, 5), fresh = newItems) shouldBe List(9) { false }
                day(9, listOf(5, 5), fresh = followUps) shouldBe List(9) { true }
                day(9, listOf(20), fresh = newItems + followUps.take(2)).count { it } shouldBe 2
                day(9, listOf(20), fresh = newItems.take(2) + followUps).count { it } shouldBe 7
            }
            test("are made up for later in the day") {
                day(5, listOf(20), Started(4, 0)) shouldBe listOf(true, true, true, true, false)
            }
            test("follow-ups get more places when more than a week's worth waits") {
                // Half of 10 a day.
                followUpsPerNewItem(waiting = 35, limit = 10) shouldBe 1
                followUpsPerNewItem(waiting = 36, limit = 10) shouldBe 2
                followUpsPerNewItem(waiting = 3, limit = 1) shouldBe 1
                followUpsPerNewItem(waiting = 4, limit = 1) shouldBe 2
            }
        }

        context("the limit for new items") {
            fun limit(
                planned: Float = 0f,
                started: Float = 0f,
                minutes: Float = 15f,
                right: Float? = null,
            ) = newItemLimit(load(minutesPerDay = minutes, plannedPerDay = planned, startedPerDay = started, rightShare = right))

            test("rises by a quarter above what was started lately, but doesn't fall below the usual one") {
                limit(started = 0f) shouldBe 9
                limit(started = 4f) shouldBe 9
                limit(started = 8f) shouldBe 10
                limit(started = 12f) shouldBe 15
            }
            test("never takes more than the room that reviews leave") {
                // 75 answers a day, and 4 for each new track.
                limit(started = 40f) shouldBe 18
                limit(planned = 35f, started = 40f) shouldBe 10
                limit(planned = 52f) shouldBe 5
            }
            test("is at least 1") {
                limit(planned = 74f) shouldBe 1
                limit(planned = 500f) shouldBe 1
                limit(minutes = 0f) shouldBe 1
            }
            test("follows the minutes studied") {
                limit(minutes = 5f) shouldBe 3
                limit(minutes = 30f) shouldBe 18
            }
            test("gives more to those who remember well, because a new track costs them fewer answers") {
                answersPerStart(null) shouldBe 4f
                answersPerStart(0.5f) shouldBe 4f
                answersPerStart(0.9f) shouldBe 4f
                answersPerStart(0.935f) shouldBe (3f plusOrMinus 0.001f)
                answersPerStart(0.97f) shouldBe (2f plusOrMinus 0.001f)
                answersPerStart(1f) shouldBe 2f
                limit(started = 40f, right = 0.98f) shouldBe 37
            }
        }

        test("new items pause above two days' worth of reviews, and go on below one") {
            // 15 minutes at 12 seconds are 75 answers.
            pauseNewItems(false, load(dueCount = 150)) shouldBe false
            pauseNewItems(false, load(dueCount = 151)) shouldBe true
            pauseNewItems(true, load(dueCount = 75)) shouldBe true
            pauseNewItems(false, load(dueCount = 75)) shouldBe false
            pauseNewItems(true, load(dueCount = 74)) shouldBe false
        }

        test("new items never pause when nothing is due, also after weeks without studying") {
            pauseNewItems(true, load(minutesPerDay = 0f, dueCount = 0)) shouldBe false
            pauseNewItems(false, load(minutesPerDay = 0f, dueCount = 0)) shouldBe false
            pauseNewItems(false, load(minutesPerDay = 0f, dueCount = 1)) shouldBe true
        }

        test("a further session starts more, the faster and the better today's answers were") {
            // 40 fit into a session at 6 seconds, and 20 at 12.
            extraStarts(load(secondsPerAnswer = 5f), answered = 20, missed = 0) shouldBe 40
            extraStarts(load(secondsPerAnswer = 6f), answered = 20, missed = 10) shouldBe 20
            // Only known ones today. 75 answers a day are room for 18, at 4 for each.
            extraStarts(load(), answered = 0, missed = 0) shouldBe 18
            extraStarts(load(plannedPerDay = 55f), answered = 20, missed = 0) shouldBe 5
            extraStarts(load(plannedPerDay = 200f), answered = 20, missed = 20) shouldBe 1
        }

        context("picking tracks") {
            test("extra new ones come after all that is due, and before early ones") {
                val due = List(3) { due(it, 0.9f - it / 100f) }
                val new = List(9) { new(100 + it) }
                val early = listOf(due(200, 0.95f), due(201, 0.95f))
                ids(pickTracks(due, new, early, 6, newLeft = 0, Started(0, 0), followUpsPerNewItem = 1, extra = 2)) shouldBe
                    listOf(0, 1, 2, 100, 101, 200)
            }
            test("takes the best known due tracks first") {
                val due = listOf(due(1, 0.2f), due(2, 0.8f), due(3, 0.5f))
                ids(pickTracks(due, emptyList(), emptyList(), size = 2, newLeft = 9)) shouldContainExactly listOf(2, 3)
            }
            test("keeps 5 places for new items") {
                val due = List(30) { due(it, 0.9f - it / 100f) }
                val new = List(30) { new(100 + it) }
                ids(pickTracks(due, new, emptyList(), size = 20, newLeft = 9)) shouldBe
                    (0 until 15) + (100 until 105)
                ids(pickTracks(due, new, emptyList(), size = 20, newLeft = 2)) shouldBe (0 until 18) + (100 until 102)
            }
            test("keeps none when new items are paused or used up") {
                val due = List(30) { due(it, 0.9f - it / 100f) }
                for (newLeft in listOf(0, -3)) {
                    ids(pickTracks(due, listOf(new(100)), emptyList(), size = 20, newLeft)) shouldBe (0 until 20).toList()
                }
            }
            test("lets new items take the places that due ones leave free, up to the day's limit") {
                val new = List(30) { new(100 + it) }
                ids(pickTracks(listOf(due(1, 0.9f)), new, emptyList(), size = 20, newLeft = 9)) shouldBe
                    listOf(1) + (100 until 109)
            }
            test("gives kept places back when the new items can't use them") {
                val due = List(30) { due(it, 0.9f - it / 100f) }
                // All but one belong to an item that is in the session already.
                val new = List(5) { new(100 + it, item = maxOf(it, 1)) } + new(200)
                ids(pickTracks(due, new, emptyList(), size = 20, newLeft = 9)) shouldBe
                    (0 until 15) + 200 + (15 until 19)
            }
            test("never takes two tracks of one item, or two items with the same front") {
                val due = listOf(due(1, 0.9f, item = 1), due(2, 0.8f, item = 1), due(3, 0.7f, item = 3, front = "front 1"))
                val new = listOf(new(4, item = 1), new(5, item = 5, front = "front 1"), new(6))
                ids(pickTracks(due, new, emptyList(), size = 20, newLeft = 9)) shouldContainExactly listOf(1, 6)
            }
            test("fills what nothing due or new takes with the weakest early ones") {
                val early = listOf(due(1, 0.99f), due(2, 0.91f), due(3, 0.95f))
                ids(pickTracks(emptyList(), listOf(new(9)), early, size = 2, newLeft = 0)) shouldContainExactly
                    listOf(2, 3)
                ids(pickTracks(listOf(due(4, 0.5f)), listOf(new(9)), early, size = 3, newLeft = 9)) shouldContainExactly
                    listOf(4, 9, 2)
                pickTracks(emptyList(), emptyList(), emptyList(), size = 20, newLeft = 9).shouldBeEmpty()
            }
        }

        test("decks take turns with new items, the one that waited longest first") {
            val fresh = List(3) { new(100 + it, deck = 1) } + List(2) { new(200 + it, deck = 2) } + List(2) { new(300 + it, deck = 3) }
            val lastStarts =
                listOf(
                    LastStart(1, isFollowUp = false, at = 9),
                    LastStart(2, isFollowUp = false, at = 5),
                    LastStart(2, isFollowUp = true, at = 99),
                )
            inTurns(fresh, lastStarts).map { it.track.id.toInt() } shouldContainExactly listOf(300, 200, 100, 301, 201, 101, 102)
        }
        test("follow-ups go in the order in which they were queued, whatever their deck") {
            val times = listOf(5L, 3L, 9L, 3L)
            val fresh = times.mapIndexed { at, time -> FreshTrack(track(at).copy(queuedAt = time), at % 2L, "$at", isFollowUp = true) }
            inTurns(fresh, emptyList()).map { it.track.id.toInt() } shouldContainExactly listOf(1, 3, 0, 2)
        }
    })

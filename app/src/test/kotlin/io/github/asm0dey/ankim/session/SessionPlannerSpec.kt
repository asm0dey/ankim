package io.github.asm0dey.ankim.session

import io.github.asm0dey.ankim.data.LastStart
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
    plannedPerDay: Float = 0f,
    startedPerDay: Float = 0f,
) = Load(secondsPerAnswer, minutesPerDay, dueCount, newToday = 0, plannedPerDay, startedPerDay)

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
) = pickTracks(due, fresh, early, size, newLeft, ahead = 0, followUpFirst = false)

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

        context("new items and follow-ups in a day") {
            val newItems = List(20) { new(it) }
            val followUps = List(20) { new(100 + it, isFollowUp = true) }

            /** What is started in sessions of these sizes, one after the other. True for a follow-up. */
            fun day(
                limit: Int,
                sizes: List<Int>,
                followUpFirst: Boolean = false,
                fresh: List<FreshTrack> = newItems + followUps,
            ): List<Boolean> {
                val started = mutableListOf<Track>()
                for (size in sizes) {
                    val ahead = started.sumOf { if (it.id < 100) 1L else -1L }.toInt()
                    val left = fresh.filter { it.track !in started }
                    started += pickTracks(emptyList(), left, emptyList(), size, limit - started.size, ahead, followUpFirst)
                }
                return started.map { it.id >= 100 }
            }

            test("alternate") {
                day(5, listOf(20)) shouldBe listOf(false, true, false, true, false)
                day(5, listOf(20), followUpFirst = true) shouldBe listOf(true, false, true, false, true)
                day(1, listOf(20)) shouldBe listOf(false)
                day(1, listOf(20), followUpFirst = true) shouldBe listOf(true)
            }
            test("don't depend on how the day is cut into sessions") {
                for (sizes in listOf(listOf(5, 5), listOf(5, 2, 1, 1), listOf(8, 1), listOf(7, 2), List(9) { 1 })) {
                    for (first in listOf(true, false)) day(9, sizes, first) shouldBe day(9, listOf(20), first)
                }
            }
            test("take all places when the other has none") {
                day(9, listOf(5, 5), fresh = newItems) shouldBe List(9) { false }
                day(9, listOf(5, 5), fresh = followUps) shouldBe List(9) { true }
                day(9, listOf(20), fresh = newItems + followUps.take(2)).count { it } shouldBe 2
                day(9, listOf(20), fresh = newItems.take(2) + followUps).count { it } shouldBe 7
            }
            test("are made up for later in the day") {
                ids(pickTracks(emptyList(), newItems + followUps, emptyList(), 20, newLeft = 5, ahead = 4, followUpFirst = false)) shouldBe
                    listOf(100, 101, 102, 103, 0)
            }
        }

        context("the limit for new items") {
            fun limit(
                planned: Float = 0f,
                started: Float = 0f,
                minutes: Float = 15f,
                target: Int = 15,
            ) = newItemLimit(load(minutesPerDay = minutes, plannedPerDay = planned, startedPerDay = started), target)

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
            test("follows the minutes studied, up to the chosen ones") {
                limit(minutes = 5f) shouldBe 3
                limit(minutes = 60f) shouldBe 9
                limit(minutes = 60f, target = 30) shouldBe 18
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

        context("picking tracks") {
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
        test("a day begins with whatever wasn't started for longer") {
            val newItem = LastStart(1, isFollowUp = false, at = 5)
            isFollowUpNext(emptyList()) shouldBe false
            isFollowUpNext(listOf(newItem)) shouldBe true
            isFollowUpNext(listOf(newItem, LastStart(2, isFollowUp = true, at = 4))) shouldBe true
            isFollowUpNext(listOf(newItem, LastStart(2, isFollowUp = true, at = 4), LastStart(1, isFollowUp = true, at = 6))) shouldBe false
        }
    })

package io.github.asm0dey.ankim.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import io.kotest.core.spec.style.StringSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import java.io.File
import java.time.LocalTime

class SettingsSpec :
    StringSpec({
        val dir = tempdir()

        fun settings(name: String) = Settings(PreferenceDataStoreFactory.create { File(dir, "$name.preferences_pb") })

        "defaults" {
            val s = settings("defaults")

            s.dailyMinutes.first() shouldBe 15
            s.usualTime.first().shouldBeNull()
            s.eveningTime.first() shouldBe LocalTime.of(20, 30)
            s.remindersOn.first() shouldBe true
            s.blockedHintClosed.first() shouldBe false
            s.learnsTimeSince.first() shouldBe 0
            s.newItemsPaused.first() shouldBe false
            s.welcomeSeen.first() shouldBe false
            s.fsrsParameters.first().toList() shouldBe emptyList()
            s.lastTunedAt.first().shouldBeNull()
        }

        "what was set comes back" {
            val s = settings("set")

            s.setDailyMinutes(30)
            s.setUsualTime(LocalTime.of(7, 5), 1_000)
            s.setEveningTime(LocalTime.of(22, 0))
            s.setRemindersOn(false)
            s.setNewItemsPaused(true)
            s.setFsrsParameters(floatArrayOf(0.1f, -2.5f, 1.0e-7f))
            s.setLastTunedAt(42)

            s.dailyMinutes.first() shouldBe 30
            s.usualTime.first() shouldBe LocalTime.of(7, 5)
            s.eveningTime.first() shouldBe LocalTime.of(22, 0)
            s.remindersOn.first() shouldBe false
            s.newItemsPaused.first() shouldBe true
            s.fsrsParameters.first().toList() shouldBe listOf(0.1f, -2.5f, 1.0e-7f)
            s.lastTunedAt.first() shouldBe 42

            s.learnsTimeSince.first() shouldBe 1_000
            s.setUsualTime(null, 2_000)
            s.setFsrsParameters(floatArrayOf())

            s.usualTime.first().shouldBeNull()
            // Someone who doesn't know takes what is learned.
            s.learnsTimeSince.first() shouldBe 1_000
            s.fsrsParameters.first().toList() shouldBe emptyList()
        }
    })

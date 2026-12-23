package io.github.asm0dey.ankim.session

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.data.Gap
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowMediaPlayer.MediaInfo
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

@RunWith(AndroidJUnit4::class)
class VoiceTest {
    @get:Rule
    val media = TemporaryFolder()

    private val players = mutableListOf<ShadowMediaPlayer>()
    private lateinit var voice: Voice

    private val spoken get() = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).spokenTextList.filter { it != "end" }

    @Before
    fun start() {
        ShadowTextToSpeech.addLanguageAvailability(Locale.forLanguageTag("de"))
        ShadowMediaPlayer.setCreateListener { _, player -> players += player }
        voice = Voice(ApplicationProvider.getApplicationContext<Context>(), media.root)
        shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).onInitListener.onInit(TextToSpeech.SUCCESS)
    }

    @After
    fun reset() {
        ShadowTextToSpeech.reset()
        ShadowMediaPlayer.resetStaticState()
    }

    private fun word(
        front: String,
        audio: String? = null,
        gap: Gap? = null,
        kind: ItemKind = ItemKind.WORD,
    ) = Item(1, "a", 1, kind, 0, front, "meaning", audio, gap = gap)

    private fun recording(
        name: String,
        failure: Exception? = null,
    ): String {
        val source = DataSource.toDataSource(media.newFile(name).path)
        when (failure) {
            is IOException -> ShadowMediaPlayer.addException(source, failure)
            is RuntimeException -> ShadowMediaPlayer.addException(source, failure)
            else -> ShadowMediaPlayer.addMediaInfo(source, MediaInfo(1000, 0))
        }
        return name
    }

    /** Waits until it was said: the voice does one thing after the other. */
    private fun say(
        item: Item,
        language: String? = "de",
        isSentence: Boolean = false,
    ) = runBlocking<Unit> {
        voice.say(item, language, isSentence)
        val before = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).spokenTextList.count { it == "end" }
        // What a player does can't be asked after the next word has stopped it.
        if (item.audio == null || !File(media.root, item.audio).exists()) {
            voice.say(word("end"), "de")
            eventually(5.seconds) {
                shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance()).spokenTextList.count { it == "end" } shouldBe before + 1
            }
        }
    }

    @Test
    fun `it speaks a language that the phone has a voice for`() {
        voice.canSpeak("de") shouldBe true
        voice.canSpeak("ru") shouldBe false
        voice.canSpeak(null) shouldBe false
    }

    @Test
    fun `it can't speak before the phone's voice is ready`() {
        Voice(ApplicationProvider.getApplicationContext<Context>(), media.root).canSpeak("de") shouldBe false
    }

    @Test
    fun `it leaves out brackets, bars and words with a plus`() {
        say(word("ab|biegen (ist)"))
        say(word("denken an +Akk"))
        say(word("amigo|amiga"))
        spoken shouldContainExactly listOf("abbiegen", "denken an", "amigo, amiga")
    }

    @Test
    fun `it says nothing in a language it can't speak`() {
        say(word("дом"), "ru")
        say(word("Haus"), null)
        spoken.shouldBeEmpty()
    }

    @Test
    fun `the deck's recording goes first`() =
        runBlocking<Unit> {
            say(word("Haus", recording("house")))
            eventually(5.seconds) { players.single().isReallyPlaying shouldBe true }
            spoken.shouldBeEmpty()
        }

    @Test
    fun `a recording that is missing or broken is replaced by the phone's voice`() =
        runBlocking<Unit> {
            say(word("Haus", "gone"))
            say(word("Maus", recording("broken", IOException("broken"))))
            eventually(5.seconds) { spoken shouldContainExactly listOf("Haus", "Maus") }
        }

    @Test
    fun `a player that fails doesn't take the app with it`() =
        runBlocking<Unit> {
            say(word("Haus", recording("house", IllegalStateException())))
            eventually(5.seconds) { spoken shouldContainExactly listOf("Haus") }
            // Without a voice for the language there is just no sound.
            say(word("дом", recording("dom", IllegalStateException())), "ru")
            say(word("Maus"))
            spoken shouldContainExactly listOf("Haus", "Maus")
        }

    @Test
    fun `a sentence is read with its answer in place`() {
        val gap = Gap("Ich sehe […] Kampf.", "den", "der", null, null)
        say(word("der Kampf", gap = gap), isSentence = true)
        spoken shouldContainExactly listOf("Ich sehe den Kampf.")
    }

    @Test
    fun `a plain card has only its recording, because nobody knows its language`() {
        say(word("Dative, masculine", kind = ItemKind.PLAIN))
        spoken.shouldBeEmpty()
        voice.canSay(word("Dative, masculine", kind = ItemKind.PLAIN), "de") shouldBe false
        val recorded = word("Dative, masculine", audio = "sound", kind = ItemKind.PLAIN)
        // Android's own backup leaves the recordings out.
        voice.canSay(recorded, null) shouldBe false
        media.newFile("sound")
        voice.canSay(recorded, null) shouldBe true
    }
}

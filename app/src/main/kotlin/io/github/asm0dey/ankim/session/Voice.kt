package io.github.asm0dey.ankim.session

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.importer.GAP
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** Reads aloud: plays the deck's recording from [mediaDir], or else uses the phone's own voice for the deck's language. */
class Voice(
    context: Context,
    private val mediaDir: File,
) {
    @Volatile
    private var isReady = false
    private val phone = TextToSpeech(context) { isReady = it == TextToSpeech.SUCCESS }

    /** One sound after the other, and off the main thread, because finding a voice or a file can take a while. */
    private val thread = Executors.newSingleThreadExecutor()

    // Only used on the thread.
    private var player: MediaPlayer? = null

    /** Whether the phone has a voice for [language]. Asks another app, so not on the main thread. */
    fun canSpeak(language: String?): Boolean =
        isReady && language != null && phone.isLanguageAvailable(Locale.forLanguageTag(language)) >= TextToSpeech.LANG_AVAILABLE

    fun canSay(
        item: Item,
        language: String?,
        isSentence: Boolean = false,
    ): Boolean = recording(item, isSentence) != null || (item.text(isSentence) != null && canSpeak(language))

    /** The word, or with [isSentence] the whole sentence of its gap. Stops what is still being said. */
    fun say(
        item: Item,
        language: String?,
        isSentence: Boolean = false,
    ) = thread.execute {
        hush()
        val file = recording(item, isSentence)
        if (file == null || !play(file)) item.text(isSentence)?.let { speak(spoken(it), language) }
    }

    /** Null also when the file is missing: Android's own backup leaves it out. */
    private fun recording(
        item: Item,
        isSentence: Boolean,
    ) = (if (isSentence) item.gap?.audio else item.audio)?.let { File(mediaDir, it) }?.takeIf(File::exists)

    fun stop() = thread.execute(::hush)

    private fun hush() {
        player?.release()
        player = null
        phone.stop()
    }

    private fun play(file: File): Boolean =
        try {
            val player = MediaPlayer().also { player = it }
            player.setAudioAttributes(
                AudioAttributes
                    .Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            player.setDataSource(file.path)
            player.prepare()
            player.start()
            true
        } catch (_: Exception) {
            // The file is damaged, this phone can't play its format, or the player is in no state to play anything.
            false
        }

    private fun speak(
        text: String,
        language: String?,
    ) {
        if (!hasText(text) || !canSpeak(language)) return
        phone.language = Locale.forLanguageTag(language!!)
        phone.speak(text, TextToSpeech.QUEUE_FLUSH, null, "answer")
    }
}

/** Null for a plain card: it can be in any language, such as a question about the one that the deck teaches. */
private fun Item.text(isSentence: Boolean) =
    when {
        isSentence -> gap?.run { sentence.replace(GAP, answer) }
        kind == ItemKind.PLAIN -> null
        else -> front
    }

/** Without brackets, bars and words with a plus. */
private fun spoken(text: String) = formsOfWords(withoutOptional(normalized(text))).joinToString()

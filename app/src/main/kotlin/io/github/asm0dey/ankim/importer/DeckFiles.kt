package io.github.asm0dey.ankim.importer

import android.annotation.SuppressLint
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.file.Files

private const val MAX_TEXT_FILE = 1L shl 20
private const val MAX_NAME = 100

/** A file that the user opened. */
sealed interface DeckFile {
    /** The app's own copy. */
    val file: File

    class Anki(
        override val file: File,
        val pkg: AnkiPackage,
    ) : DeckFile

    /** Cards as [parseMarkdownCards] reads them. */
    class Text(
        override val file: File,
        /** Of the file, without its ending. */
        val name: String,
        val text: String,
        val cardCount: Int,
    ) : DeckFile
}

/**
 * Copies of the files that the user opens. They come from other apps, so nothing about them is trusted: neither what they
 * hold, nor their size, nor their name.
 */
class DeckFiles(
    private val apps: ContentResolver,
    private val directory: File,
) {
    /** What was being read when the app was killed. Only while nothing is read. */
    fun clear() {
        directory.listFiles { file -> file.name.startsWith(PREFIX) }?.forEach { it.deleteRecursively() }
    }

    /**
     * Throws [BadDeckFile] or [NotEnoughSpace]. Whoever gets the result has to [close] it, also when it comes after a
     * cancellation.
     *
     * The suggested StorageManager also counts other apps' caches, which nobody clears for this copy.
     */
    @SuppressLint("UsableSpace")
    suspend fun open(
        uri: Uri,
        onProgress: (Float) -> Unit,
    ): DeckFile {
        val caller = currentCoroutineContext()
        val check = { caller.ensureActive() }
        // Otherwise a result that comes too late would be lost, and stay open.
        return withContext(NonCancellable) {
            withContext(Dispatchers.IO) {
                directory.mkdirs()
                val own = Files.createTempDirectory(directory.toPath(), PREFIX).toFile()
                try {
                    val copy = File(own, "deck")
                    val source = source(uri)
                    val spare = directory.usableSpace - SPARE_BYTES
                    source.stream.use { copy(it, copy, spare, source.size, onProgress, check) }
                    read(copy, source.name, check)
                } catch (e: Throwable) {
                    own.deleteRecursively()
                    throw e
                }
            }
        }
    }

    fun close(opened: DeckFile) {
        try {
            (opened as? DeckFile.Anki)?.pkg?.close()
        } finally {
            opened.file.parentFile?.deleteRecursively()
        }
    }

    private class Source(
        val stream: InputStream,
        val name: String,
        /** Null when the other app doesn't say. */
        val size: Long?,
    )

    private fun source(uri: Uri): Source =
        try {
            var name: String? = null
            var size: Long? = null
            apps.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                val nameAt = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeAt = it.getColumnIndex(OpenableColumns.SIZE)
                if (it.moveToFirst()) {
                    if (nameAt >= 0) name = it.getString(nameAt)
                    if (sizeAt >= 0 && !it.isNull(sizeAt)) size = it.getLong(sizeAt)
                }
            }
            Source(apps.openInputStream(uri) ?: throw BadDeckFile(CANT_OPEN), name.orEmpty(), size)
        } catch (e: BadDeckFile) {
            throw e
        } catch (e: Exception) {
            // The other app can throw anything.
            throw BadDeckFile(CANT_OPEN).apply { initCause(e) }
        }
}

private const val PREFIX = "read"
private const val CANT_OPEN = "This file can't be opened. Save it on your phone and choose it from there."

private fun copy(
    source: InputStream,
    copy: File,
    free: Long,
    size: Long?,
    onProgress: (Float) -> Unit,
    check: () -> Unit,
) {
    var spare = free
    var copied = 0L
    // Reading is another app's doing, writing is this phone's.
    val careful =
        object : InputStream() {
            override fun read() = error("Not used")

            override fun read(
                buffer: ByteArray,
                offset: Int,
                length: Int,
            ) = try {
                source.read(buffer, offset, length)
            } catch (e: Exception) {
                throw BadDeckFile(CANT_OPEN).apply { initCause(e) }
            }
        }
    try {
        copy.outputStream().use { output ->
            careful.copyChecked(output) { count ->
                check()
                spare -= count
                if (spare < 0) throw NotEnoughSpace()
                copied += count
                if (size != null && size > 0) onProgress((copied.toFloat() / size).coerceAtMost(1f))
            }
        }
    } catch (e: IOException) {
        throw NotEnoughSpace(e)
    }
}

internal fun File.isZip() = inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }

private fun read(
    file: File,
    name: String,
    check: () -> Unit,
): DeckFile {
    if (file.isZip()) return DeckFile.Anki(file, AnkiPackage.open(file, file.parentFile!!, check))
    if (file.length() > MAX_TEXT_FILE) {
        throw BadDeckFile("This isn't an Anki deck file, and it's too large for a text file with cards.")
    }
    val text = decode(file.readBytes()).orEmpty()
    val cards = parseMarkdownCards(text).size
    if (cards ==
        0
    ) {
        throw BadDeckFile("There are no cards in this file. Ankim reads Anki decks and text files with lines like “Q:” and “A:”.")
    }
    return DeckFile.Text(
        file,
        name
            .substringAfterLast('/')
            .substringBeforeLast('.')
            .trim()
            .take(MAX_NAME),
        text,
        cards,
    )
}

/** Null when it isn't text. */
internal fun decode(bytes: ByteArray): String? =
    try {
        Charsets.UTF_8
            .newDecoder()
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

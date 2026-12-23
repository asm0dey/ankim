package io.github.asm0dey.ankim.importer

import android.annotation.SuppressLint
import io.github.asm0dey.ankim.data.Item
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/** Left free for the database and for the rest of the phone. */
internal const val SPARE_BYTES = 32L shl 20
private const val BUFFER_BYTES = 1 shl 16

internal val mediaName = Regex("[0-9a-f]{64}")

internal fun deleteUnusedMedia(
    directory: File,
    inUse: List<String>,
) {
    val names = inUse.toSet()
    directory.listFiles { file -> mediaName.matches(file.name) && file.name !in names }?.forEach(File::delete)
}

/** Copies media out of the deck file, first into a directory of their own. Until [isCommitted], [close] undoes everything. */
internal class MediaFiles(
    private val directory: File,
    private val pkg: AnkiPackage?,
    private val check: () -> Unit,
) {
    private val staging = File(directory, "staging")
    private val hashes = HashMap<String, String>()
    private val used = HashSet<String>()
    private val placed = mutableListOf<File>()
    private var spare = 0L
    var isCommitted = false

    /**
     * Removes what a killed import left behind, which nothing in the database can refer to.
     *
     * The suggested StorageManager also counts other apps' caches, which nobody clears for this import.
     */
    @SuppressLint("UsableSpace")
    fun clear(inUse: List<String>) {
        staging.deleteRecursively()
        deleteUnusedMedia(directory, inUse)
        staging.mkdirs()
        spare = directory.usableSpace - SPARE_BYTES
        if (spare <= 0) throw NotEnoughSpace()
    }

    fun exists(name: String) = pkg?.hasMedia(name) == true

    /** Copies the media of [item] and puts the names of the copies into it. */
    fun stage(item: Item) =
        item.copy(
            audio = item.audio?.let(::stage),
            image = item.image?.let(::stage),
            gap = item.gap?.let { gap -> gap.copy(audio = gap.audio?.let(::stage)) },
        )

    private fun stage(name: String): String? =
        hashes[name] ?: pkg?.openMedia(name)?.use { input ->
            val copy = File(staging, "copy")
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                copy.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_BYTES)
                    while (true) {
                        check()
                        val count = input.read(buffer)
                        if (count < 0) break
                        spare -= count
                        if (spare < 0) throw NotEnoughSpace()
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    // The database must never survive a power cut that its media don't.
                    output.fd.sync()
                }
            } catch (e: IOException) {
                // Reading only throws BadDeckFile, so this is the phone.
                throw if (hasSpace()) e else NotEnoughSpace(e)
            }
            val hash = digest.digest().toHexString()
            // One that a power cut left incomplete is replaced.
            val isThere = File(directory, hash).run { exists() && length() == copy.length() }
            if (isThere || File(staging, hash).exists()) {
                spare += copy.length()
                copy.delete()
            } else {
                copy.moveTo(File(staging, hash))
            }
            hash.also { hashes[name] = it }
        }

    @SuppressLint("UsableSpace")
    private fun hasSpace() = directory.usableSpace > BUFFER_BYTES

    /** Marks the media of [items] as needed. */
    fun use(items: List<Item>) {
        for (item in items) used += listOfNotNull(item.audio, item.image, item.gap?.audio)
    }

    fun putInPlace() {
        for (hash in used) {
            check()
            val staged = File(staging, hash)
            if (!staged.exists()) continue
            val file = File(directory, hash)
            if (!file.exists()) placed += file
            staged.moveTo(file)
        }
        syncNames()
    }

    /** Keeps the moves through a power cut. Not every file system can do this for a directory. */
    private fun syncNames() {
        try {
            FileChannel.open(directory.toPath(), StandardOpenOption.READ).use { it.force(true) }
        } catch (_: IOException) {
        }
    }

    fun close() {
        if (!isCommitted) placed.forEach(File::delete)
        staging.deleteRecursively()
    }
}

private fun File.moveTo(target: File) {
    Files.move(toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

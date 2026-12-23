package io.github.asm0dey.ankim.backup

import android.annotation.SuppressLint
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.SCHEMA
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.data.ankimDatabase
import io.github.asm0dey.ankim.fsrs.Fsrs
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.importer.NotEnoughSpace
import io.github.asm0dey.ankim.importer.SPARE_BYTES
import io.github.asm0dey.ankim.importer.copyChecked
import io.github.asm0dey.ankim.importer.importing
import io.github.asm0dey.ankim.importer.mediaName
import io.github.asm0dey.ankim.session.planFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** [reason] is a sentence to show to the user. */
class BadBackup(
    val reason: String,
) : Exception(reason)

internal const val DATABASE = "ankim.db"

/** The name of the DataStore, without its ending. */
internal const val SETTINGS = "settings"

/** Of the file: what is in the zip, and how. */
private const val FORMAT = 1

private const val VERSION = "version"
private const val SETTINGS_FILE = "$SETTINGS.preferences_pb"
private const val MEDIA = "media"

private const val MAX_VERSION = 1_000
private const val MAX_SETTINGS = 1L shl 20

private const val DAMAGED = "This backup is damaged, or it isn't one from Ankim."
private const val NEWER = "This backup was made by a newer version of Ankim. Update Ankim first, then try again."

/** Complete and checked, to be put in place when the app starts. Only a rename makes it. */
private fun ready(context: Context) = File(context.filesDir, "restore")

private fun unchecked(context: Context) = File(context.filesDir, "restore-unchecked")

/**
 * All of the user's data in one file: a zip with a version, the database, the settings and the media that cards use. Waits
 * for a running import.
 */
class Backup(
    private val context: Context,
    private val db: AnkimDatabase,
    private val mediaDir: File,
) {
    /** Where a backup is made. */
    private val making = File(context.cacheDir, "backup")

    /** What a killed [save] has left. Waits for one that is running. */
    suspend fun clear() =
        importing.withLock {
            withContext(Dispatchers.IO) { making.deleteRecursively() }
        }

    /**
     * Makes the whole backup and checks that it can be restored before it calls [open], so that nothing happens to an older file
     * there if that fails. Throws an [IOException] when the other side or the phone is full.
     *
     * Returns how many media are left out, because they are missing or damaged here.
     */
    suspend fun save(open: () -> OutputStream): Int =
        importing.withLock {
            withContext(Dispatchers.IO) {
                val caller = currentCoroutineContext()
                try {
                    making.deleteRecursively()
                    // Where it is restored to as a trial.
                    val trial = File(making, "trial").apply { mkdirs() }
                    val database = File(making, DATABASE)
                    copyDatabase(database)
                    val used = db.dao().usedMedia()
                    val media = used.map { File(mediaDir, it) }.filter { file -> file.isIntact { caller.ensureActive() } }
                    // Answers can't be saved on a phone that is full.
                    if (media.sumOf { it.length() } + 3 * database.length() > free()) throw NotEnoughSpace()
                    val backup = File(making, "backup")
                    val zip = ZipOutputStream(backup.outputStream().buffered())

                    fun put(
                        name: String,
                        file: File,
                    ) {
                        zip.putNextEntry(ZipEntry(name))
                        // The settings have no file until something is set.
                        if (file.exists()) file.inputStream().use { it.copyChecked(zip) { caller.ensureActive() } }
                    }

                    val version = JSONObject().put("format", FORMAT).put("schema", SCHEMA).put("media", media.size)
                    zip.putNextEntry(ZipEntry(VERSION))
                    zip.write(version.toString().toByteArray())
                    put(DATABASE, database)
                    put(SETTINGS_FILE, context.preferencesDataStoreFile(SETTINGS))
                    // Sounds and pictures are packed already.
                    zip.setLevel(0)
                    for (file in media) put("$MEDIA/${file.name}", file)
                    zip.close()
                    backup.inputStream().buffered().use { unpack(it, trial, keepsMedia = false) }
                    check(trial)
                    open().use { out -> backup.inputStream().use { it.copyChecked(out) { caller.ensureActive() } } }
                    used.size - media.size
                } finally {
                    making.deleteRecursively()
                }
            }
        }

    /** The copy holds every answer, also those that are only in the write-ahead log, while the app goes on. */
    private suspend fun copyDatabase(copy: File) {
        val source = context.getDatabasePath(DATABASE)
        val log = File("${source.path}-wal")
        // In a transaction nobody else writes, so the two files fit together.
        db.withTransaction {
            source.copyTo(copy)
            if (log.exists()) log.copyTo(File("${copy.path}-wal"))
        }
        // A checkpoint of the copy: now all is in one file.
        openQuietly(copy).use { it.rawQuery("PRAGMA journal_mode = DELETE", null).use { cursor -> cursor.moveToFirst() } }
    }

    /**
     * Checks the file and gets it ready. The app has to start again to use it, see [finishRestore]; until then all is as it
     * was. Throws [BadBackup], or [NotEnoughSpace], and then nothing has changed.
     */
    suspend fun restore(input: InputStream) =
        importing.withLock {
            val directory = unchecked(context)
            try {
                withContext(Dispatchers.IO) {
                    directory.deleteRecursively()
                    File(directory, MEDIA).mkdirs()
                    try {
                        unpack(input, directory, keepsMedia = true)
                        check(directory)
                    } catch (e: Exception) {
                        when (e) {
                            is CancellationException, is BadBackup, is NotEnoughSpace -> throw e
                        }
                        Log.w("Backup", "Can't be restored", e)
                        throw if (free() <= 0) NotEnoughSpace() else BadBackup(DAMAGED)
                    }
                }
            } catch (e: Throwable) {
                withContext(NonCancellable + Dispatchers.IO) { directory.deleteRecursively() }
                throw e
            }
            // Not after a cancellation. Nothing may suspend from here on, or a restore could be reported as cancelled and still
            // happen at the next start.
            move(directory, ready(context).also { it.deleteRecursively() })
        }

    // The suggested StorageManager also counts other apps' caches, which nobody clears for this.
    @SuppressLint("UsableSpace")
    private fun free() = context.filesDir.usableSpace - SPARE_BYTES

    /** Checks the media in any case, but only writes them if it [keepsMedia]. */
    private suspend fun unpack(
        input: InputStream,
        directory: File,
        keepsMedia: Boolean,
    ) {
        val caller = currentCoroutineContext()
        var spare = free()
        val zip = ZipInputStream(input)

        // The first entry, so that a newer app may change everything else.
        if (zip.nextEntry?.name != VERSION) throw BadBackup(DAMAGED)
        val head = ByteArray(MAX_VERSION)
        var length = 0
        while (length < MAX_VERSION) length += zip.read(head, length, MAX_VERSION - length).takeIf { it > 0 } ?: break
        val version = JSONObject(String(head, 0, length))
        if (version.getInt("format") > FORMAT || version.getInt("schema") > SCHEMA) throw BadBackup(NEWER)

        val names = HashSet<String>()
        while (true) {
            val name = zip.nextEntry?.name ?: break
            val hash = name.removePrefix("$MEDIA/").takeIf { it != name }
            // Only these names, so none can lead anywhere else.
            val isKnown = if (hash == null) name == DATABASE || name == SETTINGS_FILE else mediaName.matches(hash)
            val file = File(directory, name)
            if (!isKnown || !names.add(name)) throw BadBackup(DAMAGED)
            var size = 0L
            val digest = MessageDigest.getInstance("SHA-256")
            val output = if (hash == null || keepsMedia) file.outputStream() else null
            DigestOutputStream(output ?: Nowhere, digest).use { hashing ->
                zip.copyChecked(hashing) { count ->
                    caller.ensureActive()
                    size += count
                    if (output != null) spare -= count
                    if (name == SETTINGS_FILE && size > MAX_SETTINGS) throw BadBackup(DAMAGED)
                    if (spare < 0) throw NotEnoughSpace()
                }
                // What is moved into place later must be on the disk.
                output?.fd?.sync()
            }
            if (hash != null && digest.digest().toHexString() != hash) throw BadBackup(DAMAGED)
        }
        // Two besides the media.
        if (DATABASE !in names || SETTINGS_FILE !in names || names.size - 2 != version.getInt("media")) throw BadBackup(DAMAGED)
    }

    private suspend fun check(directory: File) {
        val database = File(directory, DATABASE)
        openQuietly(database).use(::checkTables)
        val caller = currentCoroutineContext()
        // Brings an older database up to date, too.
        val restored = ankimDatabase(context, database.path).setJournalMode(RoomDatabase.JournalMode.TRUNCATE).build()
        try {
            checkRows(restored) { caller.ensureActive() }
        } finally {
            restored.close()
        }
        // SQLite's own files are gone after the close. Anything else would be moved along.
        for (ending in listOf("-journal", "-wal", "-shm")) File("${database.path}$ending").delete()
        checkSettings(File(directory, SETTINGS_FILE))
    }
}

/** Whether it is there with the content that its name stands for. */
private fun File.isIntact(check: () -> Unit): Boolean =
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { it.copyChecked(DigestOutputStream(Nowhere, digest)) { check() } }
        digest.digest().toHexString() == name
    } catch (_: IOException) {
        false
    }

private object Nowhere : OutputStream() {
    override fun write(byte: Int) = Unit

    override fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) = Unit
}

/** Without the default handler for corrupt files, which deletes them. */
private fun openQuietly(file: File): SQLiteDatabase =
    SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS) {}

private fun checkTables(database: SQLiteDatabase) {
    if (database.version > SCHEMA) throw BadBackup(NEWER)
    if (database.version < 1) throw BadBackup(DAMAGED)

    fun count(query: String) = database.rawQuery(query, null).use { it.count }

    val ok = database.rawQuery("PRAGMA integrity_check", null).use { it.moveToFirst() && it.getString(0) == "ok" }
    val isStrange = count("SELECT 1 FROM sqlite_master WHERE type NOT IN ('table', 'index') OR sql LIKE '%VIRTUAL%'") > 0
    if (!ok || isStrange || count("PRAGMA foreign_key_check") > 0) throw BadBackup(DAMAGED)
    // Room trusts this table. Without it, Room compares every table with what the app needs.
    database.execSQL("DROP TABLE IF EXISTS room_master_table")
}

private const val PAGE = 500

/** Reads what the app reads, so that nothing in it can stop the app later. */
private suspend fun checkRows(
    db: AnkimDatabase,
    check: () -> Unit,
) {
    val dao = db.dao()
    dao.decks()
    dao.mappings()
    for (ids in dao.itemKeys().map { it.id }.chunked(PAGE)) {
        check()
        dao.items(ids)
        dao.tracksOf(ids)
    }

    fun <T : Enum<T>> hasOnly(
        table: String,
        column: String,
        values: List<T>,
    ) = db
        .query(
            "SELECT 1 FROM $table WHERE $column NOT IN (${values.joinToString { "'${it.name}'" }}) LIMIT 1",
            null,
        ).use { it.count == 0 }

    val isKnown =
        hasOnly("Item", "kind", ItemKind.entries) && hasOnly("Track", "kind", TrackKind.entries) &&
            hasOnly("Review", "rating", Rating.entries) && hasOnly("Session", "mode", Mode.entries)
    val hasGoodNames = dao.usedMedia().all(mediaName::matches)
    dao.lastSession()?.let { planFrom(it.plan) }
    val hasGoodKurt = dao.kurt()?.toKurt()?.run { minOf(length, streak, bestStreak, cubes) >= 0 } != false
    if (!isKnown || !hasGoodNames || !hasGoodKurt) throw BadBackup(DAMAGED)
}

private suspend fun checkSettings(file: File) {
    val job = Job()
    try {
        val settings = Settings(PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + job)) { file })
        val minutes = settings.dailyMinutes.first()
        settings.usualTime.first()
        settings.eveningTime.first()
        settings.remindersOn.first()
        settings.newItemsPaused.first()
        settings.welcomeSeen.first()
        settings.lastTunedAt.first()
        // Throws if they are none.
        Fsrs(settings.fsrsParameters.first()).next(null, 0f, Rating.GOOD)
        if (minutes !in 1..24 * 60) throw BadBackup(DAMAGED)
    } finally {
        withContext(NonCancellable) { job.cancelAndJoin() }
    }
}

/**
 * Puts restored data in place. For the start of the app, before anything is open. The app can be killed at any point: what is
 * still in [ready] is moved at the next start, and nothing is opened before all of it is. Returns whether there was anything.
 */
internal fun finishRestore(context: Context): Boolean {
    unchecked(context).deleteRecursively()
    val ready = ready(context)
    if (!ready.exists()) return false
    val media = File(ready, MEDIA)
    if (media.exists()) {
        val target = File(context.filesDir, MEDIA)
        target.deleteRecursively()
        move(media, target)
    }
    val database = File(ready, DATABASE)
    if (database.exists()) {
        val target = context.getDatabasePath(DATABASE)
        target.parentFile?.mkdirs()
        // First, because SQLite would put the old log into the new file.
        for (ending in listOf("-wal", "-shm", "-journal")) File("${target.path}$ending").delete()
        move(database, target)
    }
    val settings = File(ready, SETTINGS_FILE)
    if (settings.exists()) {
        val target = context.preferencesDataStoreFile(SETTINGS)
        target.parentFile?.mkdirs()
        move(settings, target)
    }
    ready.deleteRecursively()
    return true
}

private fun move(
    from: File,
    to: File,
) {
    Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

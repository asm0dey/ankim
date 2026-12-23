package io.github.asm0dey.ankim.data

import android.content.Context
import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private const val TAG = "DamagedDatabase"
private const val MAX_KEPT = 3

/**
 * Keeps the database [name] when SQLite calls it damaged. Android would delete it, although most of it can often still be read.
 *
 * To be made before the database is opened: what was found to be damaged is put aside then.
 */
class DamagedDatabase(
    context: Context,
    name: String,
) {
    private val database = context.getDatabasePath(name)

    // Android's own backup leaves this folder out. With a second database it could get too large, and then it saves nothing.
    private val directory = File(context.noBackupFilesDir, "damaged")

    /** There while the damaged files are still in their old place. */
    private val found = File(directory, "found")
    private val unseen = File(directory, "unseen")

    private val restart = MutableStateFlow(false)
    private val news = MutableStateFlow(false)

    /** Whether the database can't be used any more until the app has started again. */
    val needsRestart: StateFlow<Boolean> = restart.asStateFlow()

    /** Whether a damaged database was put aside, and the user hasn't heard of it. */
    val isNew: StateFlow<Boolean> = news.asStateFlow()

    init {
        if (found.exists()) putAside()
        news.value = unseen.exists()
    }

    fun seen() {
        unseen.delete()
        news.value = false
    }

    /** A backup was restored: there is nothing left to put aside, and the user has done already what the news asks for. */
    fun isReplaced() {
        found.delete()
        seen()
    }

    /** For the database. */
    val openHelpers =
        SupportSQLiteOpenHelper.Factory { room ->
            FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration(
                    room.context,
                    room.name,
                    Keeper(room.callback),
                    room.useNoBackupDirectory,
                    room.allowDataLossOnRecovery,
                ),
            )
        }

    private inner class Keeper(
        private val room: SupportSQLiteOpenHelper.Callback,
    ) : SupportSQLiteOpenHelper.Callback(room.version) {
        override fun onConfigure(db: SupportSQLiteDatabase) = room.onConfigure(db)

        override fun onCreate(db: SupportSQLiteDatabase) = room.onCreate(db)

        override fun onUpgrade(
            db: SupportSQLiteDatabase,
            oldVersion: Int,
            newVersion: Int,
        ) = room.onUpgrade(db, oldVersion, newVersion)

        override fun onDowngrade(
            db: SupportSQLiteDatabase,
            oldVersion: Int,
            newVersion: Int,
        ) = room.onDowngrade(db, oldVersion, newVersion)

        override fun onOpen(db: SupportSQLiteDatabase) = room.onOpen(db)

        override fun onCorruption(db: SupportSQLiteDatabase) {
            Log.e(TAG, "The database is damaged")
            try {
                directory.mkdirs()
                val isFirst = found.createNewFile()
                if (!db.isOpen) {
                    // It couldn't even be opened. Android tries again right after this, and makes a new one.
                    putAside()
                } else if (isFirst) {
                    // Others may be using it, so the files stay until the next start. If they couldn't be moved at the last one,
                    // another start is of no use.
                    restart.value = true
                }
            } catch (e: IOException) {
                Log.e(TAG, "It stays where it is", e)
            }
        }
    }

    /** If the app is killed meanwhile, the next start goes on with it. */
    private fun putAside() {
        try {
            // The database is the last to go: SQLite would throw a log away that has none.
            val files = listOf("-wal", "-shm", "-journal", "").map { File("${database.path}$it") }
            val moving = File(directory, "moving").apply { mkdirs() }
            unseen.createNewFile()
            for (file in files) {
                if (file.exists()) Files.move(file.toPath(), File(moving, file.name).toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            moving.renameTo(generateSequence(1) { it + 1 }.map { File(directory, "$it") }.first { !it.exists() })
            found.delete()
            // The smallest go, so that new and almost empty ones never push out the one with the progress.
            directory
                .listFiles { file -> file.isDirectory }
                .orEmpty()
                .sortedByDescending { kept -> kept.walk().sumOf { it.length() } }
                .drop(MAX_KEPT)
                .forEach { it.deleteRecursively() }
            news.value = true
        } catch (e: IOException) {
            Log.e(TAG, "It can't be put aside", e)
        }
    }
}

package io.github.asm0dey.ankim.data

import android.database.SQLException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.room.withTransaction
import java.io.IOException

/** Like [withTransaction]. When the phone is full, it throws [SQLiteFullException]. */
suspend fun <T> AnkimDatabase.write(block: suspend () -> T): T {
    var full: SQLiteFullException? = null
    try {
        return withTransaction {
            try {
                block()
            } catch (e: SQLiteFullException) {
                full = e
                throw e
            }
        }
    } catch (e: SQLiteException) {
        // SQLite has already rolled back then, so rolling back fails and hides the reason.
        throw full ?: e
    }
}

/** Something wasn't saved. */
data class NotSaved(
    /** Whether that is because the phone is full. */
    val isFull: Boolean,
)

/** Does what the user asked for. Gives [failed] what is wrong if the phone can't save it. */
suspend fun <T> saving(
    failed: (NotSaved) -> T,
    step: suspend () -> T,
): T =
    try {
        step()
    } catch (e: SQLException) {
        failed(notSaved(e))
    } catch (e: IOException) {
        failed(notSaved(e))
    }

private fun notSaved(e: Exception): NotSaved {
    Log.e("Saving", "It can't be saved", e)
    return NotSaved(
        generateSequence<Throwable>(e) { it.cause }.any {
            it is SQLiteFullException || (it is ErrnoException && it.errno == OsConstants.ENOSPC)
        },
    )
}

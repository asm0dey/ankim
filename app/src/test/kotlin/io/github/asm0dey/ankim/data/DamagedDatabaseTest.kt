package io.github.asm0dey.ankim.data

import android.app.Application
import android.database.sqlite.SQLiteDatabaseCorruptException
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

private const val NAME = "progress.db"
private const val PAGE = 4096

@RunWith(AndroidJUnit4::class)
class DamagedDatabaseTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val file = app.getDatabasePath(NAME)
    private val log = File("$file-wal")
    private val keptIn = File(app.noBackupFilesDir, "damaged")
    private val open = mutableListOf<AnkimDatabase>()

    @After
    fun close() = open.forEach { it.close() }

    /** What a start of the app makes. */
    private inner class Start {
        val damage = DamagedDatabase(app, NAME)
        val db = ankimDatabase(app, NAME).openHelperFactory(damage.openHelpers).build().also(open::add)
        val dao = db.dao()

        suspend fun fill(decks: Int) = repeat(decks) { dao.insertDeck(Deck(name = "$it".repeat(40), enabled = true, language = null)) }
    }

    /** A database file with this many decks, as after an app that closed it. */
    private fun write(decks: Int) = Start().run { runBlocking { fill(decks) }.also { db.close() } }

    /** Writes over one page, counted from 0, and returns all that is in the file then. */
    private fun damage(page: Long): ByteArray {
        RandomAccessFile(file, "rw").use {
            it.seek(page * PAGE)
            it.write(ByteArray(PAGE) { 0x55 })
        }
        return file.readBytes()
    }

    private val lastPage get() = file.length() / PAGE - 1

    private fun kept() = keptIn.listFiles { it.isDirectory }.orEmpty().toList()

    @Test
    fun `a page that can't be read doesn't cost the file, and the next start is a new one`() =
        runBlocking<Unit> {
            write(500)
            val bytes = damage(lastPage)
            val first = Start()

            shouldThrow<SQLiteDatabaseCorruptException> { first.dao.decks() }

            first.damage.needsRestart.value shouldBe true
            file.readBytes() shouldBe bytes
            // What can be read still can, for whoever is in the middle of something.
            first.dao.kurt() shouldBe null
            first.db.close()

            val second = Start()
            second.damage.isNew.value shouldBe true
            second.damage.needsRestart.value shouldBe false
            second.dao.decks().shouldBeEmpty()
            second.fill(1)
            second.dao.decks() shouldHaveSize 1
            File(kept().single(), NAME).readBytes() shouldBe bytes
        }

    @Test
    fun `what is only in the log is kept with the file`() =
        runBlocking<Unit> {
            write(500)
            damage(lastPage)
            val first = Start()
            // Goes to the log, and the page with the damage isn't needed for it.
            first.dao.saveKurt(KurtRow(length = 9, streak = 9, bestStreak = 9, cubes = 0, lastDay = 1))
            shouldThrow<SQLiteDatabaseCorruptException> { first.db.withTransaction { first.dao.decks() } }
            // A killed app doesn't tidy up as a closed one does.
            val bytes = file.readBytes()
            val logged = log.readBytes()
            first.db.close()
            file.writeBytes(bytes)
            log.writeBytes(logged)

            Start().dao.kurt() shouldBe null

            File(kept().single(), NAME).readBytes() shouldBe bytes
            File(kept().single(), log.name).readBytes() shouldBe logged
        }

    @Test
    fun `a file that can't even be opened is put aside at once`() =
        runBlocking<Unit> {
            write(500)
            val bytes = damage(0)

            val start = Start()
            start.damage.isNew.value shouldBe false
            start.dao.decks().shouldBeEmpty()

            start.damage.isNew.value shouldBe true
            start.damage.needsRestart.value shouldBe false
            File(kept().single(), NAME).readBytes() shouldBe bytes
        }

    @Test
    fun `the user hears of it until it was seen`() =
        runBlocking<Unit> {
            write(1)
            damage(0)
            Start().dao.decks()

            Start().damage.run {
                isNew.value shouldBe true
                seen()
                isNew.value shouldBe false
            }
            Start().damage.isNew.value shouldBe false
            kept() shouldHaveSize 1
        }

    @Test
    fun `another damage leaves the earlier files alone, but only three are kept, without the smallest`() =
        runBlocking<Unit> {
            fun fault(decks: Int): ByteArray {
                write(decks)
                val bytes = damage(0)
                Start().run { runBlocking { dao.decks() }.also { db.close() } }
                file.delete()
                return bytes
            }

            fun sizes() = kept().map { File(it, NAME).length().toInt() }
            val first = fault(800)
            val second = fault(0)
            kept().map { File(it, NAME).readBytes().toList() } shouldContainExactlyInAnyOrder listOf(first.toList(), second.toList())
            val third = fault(400)
            val fourth = fault(1200)
            sizes() shouldContainExactlyInAnyOrder listOf(first.size, third.size, fourth.size)
            fault(0)
            sizes() shouldContainExactlyInAnyOrder listOf(first.size, third.size, fourth.size)
        }

    @Test
    fun `putting aside goes on where the app was killed`() =
        runBlocking<Unit> {
            write(500)
            val bytes = damage(lastPage)
            Start().run {
                shouldThrow<SQLiteDatabaseCorruptException> { dao.decks() }
                db.close()
            }
            File(keptIn, "moving").mkdirs()
            File(keptIn, "moving/${log.name}").writeText("moved already")

            Start().dao.decks().shouldBeEmpty()

            File(kept().single(), NAME).readBytes() shouldBe bytes
            File(kept().single(), log.name).readText() shouldBe "moved already"
        }
}

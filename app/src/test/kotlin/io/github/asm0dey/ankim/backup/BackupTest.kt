package io.github.asm0dey.ankim.backup

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.asm0dey.ankim.AppContainer
import io.github.asm0dey.ankim.data.AnkimDatabase
import io.github.asm0dey.ankim.data.Deck
import io.github.asm0dey.ankim.data.Extra
import io.github.asm0dey.ankim.data.Item
import io.github.asm0dey.ankim.data.ItemKind
import io.github.asm0dey.ankim.data.KurtRow
import io.github.asm0dey.ankim.data.Mode
import io.github.asm0dey.ankim.data.NoteMapping
import io.github.asm0dey.ankim.data.Review
import io.github.asm0dey.ankim.data.Session
import io.github.asm0dey.ankim.data.Settings
import io.github.asm0dey.ankim.data.Track
import io.github.asm0dey.ankim.data.TrackKind
import io.github.asm0dey.ankim.data.ankimDatabase
import io.github.asm0dey.ankim.fsrs.Memory
import io.github.asm0dey.ankim.fsrs.Rating
import io.github.asm0dey.ankim.importer.NotEnoughSpace
import io.github.asm0dey.ankim.importer.importing
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.time.LocalTime
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

@RunWith(AndroidJUnit4::class)
class BackupTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** A phone of its own, on which the app can be started and killed. */
    private inner class Phone(
        name: String,
    ) : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
        val home = File(temp.root, name).apply { mkdirs() }
        var free: Long? = null

        override fun getApplicationContext(): Context = this

        override fun getFilesDir(): File =
            object : File(home, "files") {
                override fun getUsableSpace() = free ?: super.getUsableSpace()
            }.apply { mkdirs() }

        override fun getNoBackupFilesDir() = File(home, "no_backup").apply { mkdirs() }

        override fun getCacheDir() = File(home, "cache").apply { mkdirs() }

        override fun getDatabasePath(name: String) = if (name.startsWith("/")) File(name) else File(home, "databases/$name")

        val media = File(home, "files/media")
        private var running: Job? = null
        private var database: AnkimDatabase? = null

        fun start(): App {
            kill()
            finishRestore(this)
            val job = Job().also { running = it }
            val db = ankimDatabase(this, DATABASE).build().also { database = it }
            val store =
                PreferenceDataStoreFactory.create(
                    scope = CoroutineScope(Dispatchers.IO + job),
                ) { preferencesDataStoreFile(SETTINGS) }
            return App(db, Settings(store), Backup(this, db, media))
        }

        fun kill() {
            runBlocking { running?.cancelAndJoin() }
            database?.close()
        }

        /** All files, without what SQLite needs only while it runs. */
        fun files() =
            home
                .walk()
                .filter { it.isFile && !it.name.endsWith("-shm") && !it.name.endsWith("-wal") && !it.name.endsWith(".lck") }
                .associate { it.relativeTo(home).path to it.readBytes().sha() }
    }

    private class App(
        val db: AnkimDatabase,
        val settings: Settings,
        val backup: Backup,
    ) {
        /** Everything that the user could miss. */
        fun content() =
            runBlocking {
                val dao = db.dao()
                val items = dao.items(dao.itemKeys().map { it.id })
                val tracks = dao.tracksOf(items.map { it.id })
                listOf(
                    dao.decks(),
                    dao.mappings(),
                    items,
                    tracks,
                    tracks.flatMap { dao.reviews(it.id) },
                    dao.lastSession(),
                    dao.kurt(),
                    settings.dailyMinutes.first(),
                    settings.usualTime.first(),
                    settings.fsrsParameters.first().toList(),
                )
            }
    }

    private val phones = mutableListOf<Phone>()

    private fun phone(name: String) = Phone(name).also(phones::add)

    @After
    fun stop() = phones.forEach { it.kill() }

    private val sound = "a sound".toByteArray()

    /** As after some days of study. */
    private fun Phone.study(
        name: String,
        change: suspend (App) -> Unit = {},
    ): App {
        val app = start()
        media.mkdirs()
        File(media, sound.sha()).writeBytes(sound)
        runBlocking {
            val dao = app.db.dao()
            val deck = dao.insertDeck(Deck(name = name, enabled = false, language = "de"))
            val word =
                Item(
                    sourceKey = "a",
                    deckId = deck,
                    kind = ItemKind.WORD,
                    position = 0,
                    front = "Fluss",
                    back = "river",
                    audio = sound.sha(),
                    extras = listOf(Extra("Artikel", "der", listOf("der", "die"))),
                )
            val item = dao.insertItems(listOf(word)).single()
            dao.insertTracks(listOf(Track(itemId = item, kind = TrackKind.UNDERSTAND, memory = Memory(1f, 2f, 3f), dueAt = 9)))
            val track = dao.tracks(item).single()
            val session =
                dao.insertSession(
                    Session(
                        day = 5,
                        startedAt = 1,
                        finishedAt = null,
                        mode = Mode.FLIP,
                        plan = """{"left":[],"done":1,"answers":1,"known":0}""",
                    ),
                )
            dao.recordAnswer(Review(0, track.id, 7, Rating.HARD, 800, session), track)
            dao.saveKurt(KurtRow(length = 12, streak = 3, bestStreak = 8, cubes = 1, lastDay = 20_000))
            dao.saveMappings(listOf(NoteMapping("1", true, "A", "B", emptyList(), null, null, null, null)))
            app.settings.setDailyMinutes(25)
            app.settings.setUsualTime(LocalTime.of(7, 30), 0)
            change(app)
        }
        return app
    }

    private fun App.saved() = ByteArrayOutputStream().also { runBlocking { backup.save { it } } }.toByteArray()

    private fun App.restore(file: ByteArray) = runBlocking { backup.restore(ByteArrayInputStream(file)) }

    private fun ByteArray.sha() = MessageDigest.getInstance("SHA-256").digest(this).toHexString()

    private fun entries(file: ByteArray): Map<String, ByteArray> =
        ZipInputStream(ByteArrayInputStream(file)).use { zip ->
            generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() }
        }

    private fun zipped(entries: Iterable<Pair<String, ByteArray>>) =
        ByteArrayOutputStream()
            .also { out ->
                ZipOutputStream(out).use { zip ->
                    for ((name, content) in entries) {
                        zip.putNextEntry(ZipEntry(name))
                        zip.write(content)
                    }
                }
            }.toByteArray()

    /** The backup with another database. */
    private fun ByteArray.withDatabase(change: (SQLiteDatabase) -> Unit): ByteArray {
        val file = temp.newFile().apply { writeBytes(entries(this@withDatabase).getValue("ankim.db")) }
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use(change)
        return zipped((entries(this) + ("ankim.db" to file.readBytes())).toList())
    }

    @Test
    fun `an empty app gets everything back`() {
        val old = phone("old").study("Rivers")
        // The app runs on, so the newest rows may only be in the write-ahead log.
        val file = old.saved()
        val new = phone("new")
        new.start().restore(file)
        val restored = new.start()
        restored.content() shouldBe old.content()
        File(new.media, sound.sha()).readBytes() shouldBe sound
        // It can be used, and leaves nothing behind.
        runBlocking { restored.db.dao().insertDeck(Deck(name = "Another", enabled = true, language = null)) }
        new.filesDir.list()!!.toList() shouldContainExactlyInAnyOrder listOf("media", "datastore")
    }

    @Test
    fun `what was there before is replaced as a whole`() {
        val file = phone("old").study("Rivers").saved()
        val new = phone("new")
        val app = new.study("Trees") { File(new.media, "b".repeat(64)).writeText("another sound") }
        app.restore(file)
        // Until the app starts again, all is as it was.
        runBlocking {
            app.db
                .dao()
                .decks()
                .single()
                .name
        } shouldBe "Trees"
        runBlocking {
            new
                .start()
                .db
                .dao()
                .decks()
                .single()
                .name
        } shouldBe "Rivers"
        new.media.list()!!.toList() shouldContainExactly listOf(sound.sha())
    }

    @Test
    fun `the app itself starts with what was restored`() {
        val file = phone("old").study("Rivers").saved()
        val new = phone("new")
        new.start().restore(file)
        new.kill()
        val container = AppContainer(new)
        runBlocking {
            container.db
                .dao()
                .decks()
                .single()
                .name
        } shouldBe "Rivers"
        runBlocking { container.settings.dailyMinutes.first() } shouldBe 25
        container.db.close()
    }

    @Test
    fun `a restore takes the place of a damaged database, which is kept`() {
        val file = phone("old").study("Rivers").saved()
        val new = phone("new")
        new.start().restore(file)
        new.kill()
        val damaged = ByteArray(5_000) { 0x55 }
        new.getDatabasePath(DATABASE).apply { parentFile!!.mkdirs() }.writeBytes(damaged)
        val kept = File(new.noBackupFilesDir, "damaged").apply { mkdirs() }
        File(kept, "found").createNewFile()

        repeat(2) {
            val container = AppContainer(new)
            runBlocking {
                container.db
                    .dao()
                    .decks()
                    .single()
                    .name
            } shouldBe "Rivers"
            container.damaged.isNew.value shouldBe false
            container.db.close()
        }
        kept
            .walk()
            .single { it.name == DATABASE }
            .readBytes() shouldBe damaged
    }

    private fun refuses(
        file: ByteArray,
        what: String,
        reason: String = "This backup is damaged, or it isn't one from Ankim.",
    ) = withClue(what) {
        val phone = phone(what.replace(Regex("\\W"), "_"))
        phone.study("Trees")
        phone.kill()
        val before = phone.files()
        val app = phone.start()
        shouldThrow<BadBackup> { app.restore(file) }.reason shouldBe reason
        phone.kill()
        phone.files() shouldBe before
        runBlocking {
            phone
                .start()
                .db
                .dao()
                .decks()
                .single()
                .name
        } shouldBe "Trees"
        phone.kill()
    }

    @Test
    fun `a damaged file changes nothing`() {
        val file = phone("old").study("Rivers").saved()
        refuses(byteArrayOf(), "empty")
        refuses("Q: Is this a backup?".toByteArray(), "text")
        // Behind the last sound there is only a list of what came before.
        val end = file.toString(Charsets.ISO_8859_1).indexOf("PK\u0001\u0002")
        for (length in listOf(20, end / 3, end / 2, end - sound.size - 40, end - 20)) refuses(file.copyOf(length), "cut at $length")
        val all = entries(file)
        for (name in all.keys) refuses(zipped((all - name).toList()), "without $name")
        refuses(zipped(all.map { (name, content) -> name to if (name.startsWith("media/")) content + 1 else content }), "other sound")
        refuses(zipped(all.map { (name, content) -> name to if (name == "ankim.db") ByteArray(5000) { 7 } else content }), "no database")
        refuses(
            zipped(
                all.map { (name, content) ->
                    name to if (name.startsWith("settings")) byteArrayOf(9, 9, 9) else content
                },
            ),
            "settings",
        )
        refuses(zipped(all.toList().asReversed()), "version last")
    }

    @Test
    fun `no entry gets outside, or in twice`() {
        val all = entries(phone("old").study("Rivers").saved()).toList()
        for (name in listOf("../evil", "/evil", "media/../../evil", "media/evil", "ankim.db-wal", "media/", "MEDIA/${sound.sha()}")) {
            refuses(zipped(all + (name to sound)), "entry $name")
        }
        // ZipOutputStream won't write a name twice, so it is changed afterwards.
        val twice = zipped(all + ("anki2.db" to sound)).toString(Charsets.ISO_8859_1).replace("anki2.db", "ankim.db")
        refuses(twice.toByteArray(Charsets.ISO_8859_1), "database twice")
    }

    @Test
    fun `a database that the app couldn't live with changes nothing`() {
        val file = phone("old").study("Rivers").saved()
        val changes =
            listOf(
                "DROP TABLE Review",
                "ALTER TABLE Deck ADD COLUMN extra TEXT",
                "CREATE TRIGGER evil AFTER INSERT ON Review BEGIN DELETE FROM Deck; END",
                "CREATE VIEW evil AS SELECT * FROM Deck",
                "UPDATE Item SET audio = '../../databases/ankim.db'",
                "UPDATE Item SET kind = 'NOUN'",
                "UPDATE Item SET extras = 'no JSON'",
                "UPDATE Track SET kind = 'NOUN'",
                "UPDATE Review SET rating = 'BEST'",
                "UPDATE Session SET mode = 'SLEEP'",
                "UPDATE Session SET plan = '{}'",
                "UPDATE NoteMapping SET extraFields = '7'",
                "UPDATE KurtRow SET length = -4",
                "UPDATE KurtRow SET lastDay = 9223372036854775807",
                "PRAGMA user_version = 0",
            )
        for (sql in changes) {
            refuses(file.withDatabase { it.execSQL(sql) }, sql)
        }
        refuses(
            file.withDatabase {
                it.execSQL("PRAGMA foreign_keys = OFF")
                it.execSQL("UPDATE Item SET deckId = 99")
            },
            "item without deck",
        )
    }

    @Test
    fun `a backup from a newer app says so`() {
        val file = phone("old").study("Rivers").saved()
        val newer = "This backup was made by a newer version of Ankim. Update Ankim first, then try again."
        val all = entries(file)
        val version = all.getValue("version").decodeToString()
        refuses(
            zipped((all + ("version" to version.replace(Regex("\"format\":\\d+"), "\"format\":99").toByteArray())).toList()),
            "format",
            newer,
        )
        refuses(
            zipped((all + ("version" to version.replace(Regex("\"schema\":\\d+"), "\"schema\":99").toByteArray())).toList()),
            "schema",
            newer,
        )
        refuses(file.withDatabase { it.version = 99 }, "database version", newer)
    }

    @Test
    fun `a backup from an older version is brought up to date`() {
        val old = phone("old").study("Rivers")
        val file =
            old.saved().withDatabase {
                // All that the second version has added.
                it.execSQL("DROP TABLE DeckType")
                it.version = 1
            }
        val new = phone("new")
        new.start().restore(file)
        val restored = new.start()
        restored.content() shouldBe old.content()
        runBlocking { restored.db.dao().typesInUse() } shouldBe listOf("1")
    }

    @Test
    fun `a full phone keeps what it has`() {
        val file = phone("old").study("Rivers").saved()
        val new = phone("new")
        val app = new.study("Trees")
        new.free = (32L shl 20) + 1000
        shouldThrow<NotEnoughSpace> { app.restore(file) }
        new.free = null
        runBlocking {
            new
                .start()
                .db
                .dao()
                .decks()
                .single()
                .name
        } shouldBe "Trees"
    }

    /** Where the app can be killed while it swaps. */
    @Test
    fun `a restore that was interrupted is finished at the next start`() {
        val file = phone("old").study("Rivers").saved()
        for (moved in 0..4) {
            val new = phone("new$moved")
            new.study("Trees").restore(file)
            // A killed app doesn't tidy up its log as a closed one does.
            val log = File("${new.getDatabasePath(DATABASE)}-wal")
            val left = log.readBytes()
            new.kill()
            log.writeBytes(left)
            val ready = File(new.filesDir, "restore")
            if (moved > 0) new.media.deleteRecursively()
            if (moved > 1) File(ready, "media").renameTo(new.media)
            if (moved > 2) log.delete()
            if (moved > 3) File(ready, "ankim.db").renameTo(new.getDatabasePath(DATABASE))
            val app = new.start()
            withClue(moved) {
                runBlocking {
                    app.db
                        .dao()
                        .decks()
                        .single()
                        .name
                } shouldBe "Rivers"
                runBlocking { app.settings.dailyMinutes.first() } shouldBe 25
                new.media.list()!!.toList() shouldContainExactly listOf(sound.sha())
            }
            new.kill()
        }
    }

    @Test
    fun `a restore that was killed before it was checked is forgotten`() {
        val new = phone("new")
        new.study("Trees")
        new.kill()
        File(new.filesDir, "restore-unchecked").mkdirs()
        File(new.filesDir, "restore-unchecked/ankim.db").writeText("half")
        runBlocking {
            new
                .start()
                .db
                .dao()
                .decks()
                .single()
                .name
        } shouldBe "Trees"
        File(new.filesDir, "restore-unchecked").exists() shouldBe false
    }

    @Test
    fun `it waits for an import, and leaves out what isn't in use`() {
        val old = phone("old")
        val app =
            old.study("Rivers") {
                File(old.media, "staging").mkdirs()
                File(old.media, "staging/copy").writeText("half a sound")
                File(old.media, "c".repeat(64)).writeText("of no card")
            }
        val out = ByteArrayOutputStream()
        runBlocking {
            val saving =
                importing.withLock {
                    async(Dispatchers.IO) { app.backup.save { out } }.also { delay(300) }.also {
                        out.size() shouldBe
                            0
                    }
                }
            saving.await()
        }
        entries(out.toByteArray()).keys shouldContainExactlyInAnyOrder
            listOf("version", "ankim.db", "settings.preferences_pb", "media/${sound.sha()}")
    }

    @Test
    fun `media that are gone already don't stop a backup`() {
        val old = phone("old")
        val app = old.study("Rivers")
        old.media.deleteRecursively()
        val file = app.saved()
        val new = phone("new")
        new.start().restore(file)
        runBlocking {
            new
                .start()
                .db
                .dao()
                .decks()
                .single()
                .name
        } shouldBe "Rivers"
    }

    @Test
    fun `a damaged sound is left out, and the rest can be restored`() {
        val picture = "a picture".toByteArray()
        val old = phone("old")
        val app =
            old.study("Rivers") {
                val dao = it.db.dao()
                val item = dao.items(dao.itemKeys().map { key -> key.id }).single()
                dao.updateItems(listOf(item.copy(image = picture.sha())))
                File(old.media, picture.sha()).writeBytes(picture)
                File(old.media, sound.sha()).writeText("a sounD")
            }
        val file = app.saved()
        val new = phone("new")
        new.start().restore(file)
        new.start().content() shouldBe app.content()
        new.media.list()!!.toList() shouldContainExactly listOf(picture.sha())
    }

    @Test
    fun `a backup that is damaged while it is made never gets out`() {
        val old = phone("old")
        val large = ByteArray(60 shl 20) { (it * 31 shr 3).toByte() }
        val app =
            old.study("Rivers") {
                val dao = it.db.dao()
                val item = dao.items(dao.itemKeys().map { key -> key.id }).single()
                dao.updateItems(listOf(item.copy(image = large.sha())))
                File(old.media, large.sha()).writeBytes(large)
            }
        var isDamaged = false
        val damaging =
            thread {
                while (!isDamaged && !Thread.interrupted()) {
                    val zip = old.cacheDir.walk().find { it.isFile && it.name == "backup" && it.length() > 1_000_000 } ?: continue
                    RandomAccessFile(zip, "rw").use {
                        it.seek(500_000)
                        val byte = it.read()
                        it.seek(500_000)
                        it.write(byte xor 1)
                    }
                    isDamaged = true
                }
            }
        var isOpened = false
        val result = runCatching { runBlocking { app.backup.save { ByteArrayOutputStream().also { isOpened = true } } } }
        damaging.interrupt()
        damaging.join()
        isDamaged shouldBe true
        isOpened shouldBe false
        result.isFailure shouldBe true
    }

    private fun Phone.leftSave() =
        File(cacheDir, "backup/backup").apply {
            parentFile!!.mkdirs()
            writeText("half a backup")
        }

    @Test
    fun `what a killed save has left goes with the next one`() {
        val old = phone("old")
        val app = old.study("Rivers")
        val left = old.leftSave()
        app.saved()
        left.exists() shouldBe false
    }

    @Test
    fun `what a killed save has left goes when the app starts, but not while one is running`() {
        val old = phone("old")
        val left = old.leftSave()
        runBlocking {
            val container =
                importing.withLock {
                    AppContainer(old).also {
                        delay(300)
                        left.exists() shouldBe true
                    }
                }
            withTimeout(5_000) { while (left.exists()) delay(10) }
            container.db.close()
        }
    }

    @Test
    fun `an app without anything can be saved and restored, too`() {
        val file = phone("old").start().saved()
        val new = phone("new")
        new.study("Trees").restore(file)
        runBlocking {
            new
                .start()
                .db
                .dao()
                .hasDeck()
        } shouldBe false
    }
}

package io.github.asm0dey.ankim

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Files that the user opens in another app. */
@RunWith(AndroidJUnit4::class)
class OpenFileTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun isOffered(intent: Intent) =
        context.packageManager.queryIntentActivities(intent.setPackage(context.packageName), 0).isNotEmpty()

    private fun view(
        uri: String,
        type: String?,
    ) = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), type)

    private fun send(type: String) = Intent(Intent.ACTION_SEND).setType(type)

    @Test
    fun `other apps offer Ankim for decks and text files with cards`() {
        for (type in listOf(
            "application/octet-stream",
            "application/zip",
            "application/vnd.anki",
            "application/x-colpkg",
            "text/markdown",
        )) {
            // Many addresses say nothing about the name.
            withClue(type) { isOffered(view("content://downloads/document/42", type)) shouldBe true }
            withClue(type) { isOffered(send(type)) shouldBe true }
        }
        for (name in listOf("deck.apkg", "My.deck.apkg", "a.b.c.apkg", "all.colpkg", "rules.md")) {
            for (type in listOf("text/plain", "application/x-unknown", null)) {
                withClue("$name as $type") { isOffered(view("content://files/storage/$name", type)) shouldBe true }
            }
        }
    }

    @Test
    fun `Ankim isn't offered for everything`() {
        for (type in listOf("image/png", "text/plain", "application/pdf")) {
            withClue(type) { isOffered(view("content://files/storage/some.file", type)) shouldBe false }
            withClue(type) { isOffered(send(type)) shouldBe false }
        }
    }

    private fun shows(text: String) =
        compose.waitUntil("“$text” is shown", 10_000) {
            compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }

    private fun main(action: String) = Intent(action).setClass(context, MainActivity::class.java)

    @Test
    fun `a file goes straight to the import, also when the app is open`() {
        ActivityScenario.launch<MainActivity>(main(Intent.ACTION_VIEW).setData(Uri.parse("content://nobody/deck.apkg"))).use {
            shows("This file can't be opened.")
        }
        ActivityScenario.launch<MainActivity>(main(Intent.ACTION_MAIN)).use { app ->
            shows("When do you usually study?")
            app.onActivity { activity ->
                val shared = main(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse("content://nobody/deck.apkg"))
                InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(activity, shared)
            }
            shows("This file can't be opened.")
        }
    }

    @Test
    fun `a path is refused, because it could lead into the app itself`() {
        val own = context.getDatabasePath("ankim.db")
        ActivityScenario
            .launch<MainActivity>(
                main(Intent.ACTION_VIEW).setData(Uri.fromFile(own)),
            ).use { shows("When do you usually study?") }
    }
}

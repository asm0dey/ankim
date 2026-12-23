package io.github.asm0dey.ankim

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.IntentCompat
import io.github.asm0dey.ankim.session.scheduleTuning
import io.github.asm0dey.ankim.ui.AnkimNav
import io.github.asm0dey.ankim.ui.theme.AnkimTheme

class MainActivity : ComponentActivity() {
    /** A file from another app, until the import screen has it. */
    private var opened by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        scheduleTuning(this)
        // Not again when the phone is turned, or when the app comes back from the list of recent apps.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) opened = fileIn(intent)
        val container = (application as AnkimApp).container
        container.importJob.resume()
        setContent {
            AnkimTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AnkimNav(container, opened) { opened = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        fileIn(intent)?.let { opened = it }
    }
}

/** Only what another app offers: with a path, it could make the app read its own files. */
private fun fileIn(intent: Intent): Uri? =
    when (intent.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        else -> null
    }?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }

package io.github.asm0dey.ankim

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import io.github.asm0dey.ankim.session.scheduleTuning
import io.github.asm0dey.ankim.ui.AnkimNav
import io.github.asm0dey.ankim.ui.theme.AnkimTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        scheduleTuning(this)
        val container = (application as AnkimApp).container
        setContent {
            AnkimTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) { AnkimNav(container) }
            }
        }
    }
}

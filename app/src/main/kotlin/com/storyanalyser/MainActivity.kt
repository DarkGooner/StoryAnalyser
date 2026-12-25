package com.storyanalyser

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.storyanalyser.ui.AppRoot
import com.storyanalyser.ui.theme.StoryTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        (application as? StoryApp)?.watchFreezes
        enableEdgeToEdge()
        val app = application as StoryApp
        handle(intent)
        setContent {
            val theme by app.prefs.theme.collectAsState()
            StoryTheme(theme) { AppRoot(app) }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    /** Tapping an "AI reply ready" notification opens that game's chat. */
    private fun handle(intent: android.content.Intent?) {
        val game = intent?.getLongExtra(com.storyanalyser.ai.AiService.EXTRA_GAME, -1L) ?: -1L
        if (game > 0) {
            (application as StoryApp).openAiChat.value = game
            intent?.removeExtra(com.storyanalyser.ai.AiService.EXTRA_GAME)
        }
    }
}

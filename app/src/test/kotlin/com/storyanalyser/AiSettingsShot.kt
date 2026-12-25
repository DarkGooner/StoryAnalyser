package com.storyanalyser

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.data.ai.AiConfig
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.ui.settings.AiSettingsSection
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Screenshots of the AI settings: answer length and the system prompt editor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h880dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AiSettingsShot {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private fun shot(name: String) {
        compose.waitForIdle()
        val v = compose.activity.window.decorView.rootView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(System.getProperty("user.dir"), "build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun settings() {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        app.prefs.setAi(AiConfig(enabled = true, endpoints = listOf(AiEndpoint("e1", AiProvider.NVIDIA_NIM, "NVIDIA NIM", AiProvider.NVIDIA_NIM.defaultUrl, model = "openai/gpt-oss-120b"))))
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { Column(Modifier.verticalScroll(rememberScrollState())) { AiSettingsSection(app) } } }
        compose.onNodeWithText("System prompt").performScrollTo()
        shot("ai-settings")
        compose.onNodeWithText("System prompt").performClick()
        compose.waitUntil(5000) { compose.onAllNodes(androidx.compose.ui.test.hasText("Reset to built-in")).fetchSemanticsNodes().isNotEmpty() }
        shot("ai-prompt")
    }
}

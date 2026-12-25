package com.storyanalyser

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.data.ai.KeyRing
import com.storyanalyser.ui.settings.KeyFields
import com.storyanalyser.ui.theme.Story
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeyFieldsTest {
    @get:Rule val compose = androidx.compose.ui.test.junit4.createAndroidComposeRule<androidx.activity.ComponentActivity>()

    @Test fun keysCanBeAddedPastedAndRemoved() {
        var ep by mutableStateOf(AiEndpoint("e", AiProvider.FREEPI, "Freepi", AiProvider.FREEPI.defaultUrl, model = "ds"))
        compose.setContent { StoryTheme(ThemeChoice.NOCTURNE) { Column(Modifier.fillMaxSize().background(Story.colors.bg)) { KeyFields(ep, emptyMap()) { ep = it } } } }
        compose.onNode(hasSetTextAction()).performTextReplacement("first-1111")
        compose.onNodeWithText("Add another key").performClick()
        compose.onNode(hasSetTextAction() and hasText("API key 2")).performTextReplacement("second-2222, third-3333\nfourth-4444")
        compose.waitForIdle()
        assertEquals(listOf("first-1111", "second-2222", "third-3333", "fourth-4444"), ep.keys)
        val now = System.currentTimeMillis(); val e = ep.perKey()
        repeat(12) { KeyRing.shared.begin(e[0], now) }
        KeyRing.shared.begin(e[1], now); KeyRing.shared.rest(e[1], now + 40_000, KeyRing.Why.BUSY, "HTTP 429")
        KeyRing.shared.begin(e[2], now); KeyRing.shared.rest(e[2], now + 11 * 3_600_000, KeyRing.Why.DAY, "HTTP 429: daily cap")
        ep = ep.copy(name = "x"); compose.waitForIdle()
        System.getenv("SHOT_DIR")?.let { d ->
            val v = compose.activity.window.decorView; val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b))
            File(d).mkdirs(); File(d, "keys.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        compose.onNodeWithText("…3333 · 1 request · used up · back in 11 h").assertExists()
        compose.onNodeWithContentDescription("Remove key 2").performClick(); compose.waitForIdle()
        assertEquals(listOf("first-1111", "third-3333", "fourth-4444"), ep.keys)
    }
}

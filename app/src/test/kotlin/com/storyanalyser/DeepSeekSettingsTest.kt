package com.storyanalyser

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.ai.AiMessage
import com.storyanalyser.ai.ChatStore
import com.storyanalyser.data.ai.*
import com.storyanalyser.ui.settings.AiSettingsSection
import com.storyanalyser.ui.theme.StoryTheme
import com.storyanalyser.ui.theme.ThemeChoice
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w380dp-h810dp-xhdpi")
class DeepSeekSettingsTest {
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()
    private fun setup(): StoryApp {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        app.prefs.setAi(AiConfig(enabled = true))
        compose.setContent {
            StoryTheme(ThemeChoice.NOCTURNE) {
                Column(Modifier.verticalScroll(rememberScrollState())) { AiSettingsSection(app) }
            }
        }
        compose.onNodeWithText("Add a model connection").performScrollTo().performClick()
        compose.onNodeWithText("DeepSeek Web").performScrollTo().performClick()
        return app
    }
    @Test fun pcConnection() {
        val app = setup()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Pair with PC").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("8-digit pairing code").performScrollTo().performTextInput("12345678")
        compose.onNodeWithText("Pair with PC").assertIsEnabled()
        compose.onNodeWithText("Use a bridge key instead").performScrollTo().performClick()
        compose.onNodeWithText("Bridge key from show-key.cmd").performScrollTo().performTextInput("ds-local-a-test-value")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        compose.onNodeWithText("Saved replies").performScrollTo().assertExists()
        assertEquals(DeepSeek.PC,app.prefs.ai.value.active?.baseUrl)
        assertEquals(1,app.reading.pool().width)
    }

    @Test fun oldWebViewRequiresNewPairing() {
        val old = AiEndpoint("old", AiProvider.DEEPSEEK_WEB, "DeepSeek on phone", "https://chat.deepseek.com", "should-not-be-transferred", DeepSeek.MODEL)
        val moved = AiEndpoint.fromJson(old.toJson())
        assertEquals(DeepSeek.PC,moved.baseUrl)
        assertTrue(moved.apiKey.isEmpty())
        assertFalse(moved.configured)
        setup()
        compose.onNodeWithText("This phone").assertDoesNotExist()
        compose.onNodeWithText("Open DeepSeek sign-in").assertDoesNotExist()
    }

    @Test fun interruptionRecovery() {
        val app = ApplicationProvider.getApplicationContext<StoryApp>()
        val store = ChatStore(File(app.cacheDir,"archive-test"))
        val id = "chatcmpl-20261225T115935001Z-0123456789abcdef"
        val m = AiMessage(false,"prefix").apply {
            bridgeId="ep"; archiveId=id; archiveState="recording"; streaming=true
        }
        store.save(1L, ChatStore.Saved("sample","Example",1,2,listOf(AiMessage(true,"Question"),m)))
        val loaded = store.load(1L,"sample")!!.messages.last()
        assertEquals("interrupted",loaded.archiveState)
        val full = DeepSeek.Record(id,"filtered",10,11,"prefix more")
        loaded.mergeSaved(full)
        assertEquals("filtered",loaded.archiveState)
        assertTrue(runCatching { loaded.mergeSaved(full.copy(text="different")) }.isFailure)
        assertTrue(runCatching { loaded.mergeSaved(full.copy(id="other")) }.isFailure)
        assertTrue(runCatching { loaded.mergeSaved(full.copy(text="prefix")) }.isFailure)
        assertEquals("prefix more",loaded.text)
    }
}

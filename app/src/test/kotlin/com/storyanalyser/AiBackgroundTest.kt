package com.storyanalyser

import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.ai.AiMessage
import com.storyanalyser.ai.AiService
import com.storyanalyser.ai.AiTask
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AiBackgroundTest {
    private val app = ApplicationProvider.getApplicationContext<StoryApp>()

    @Test fun serviceRunsInForegroundWhileAnAnswerIsWritten() {
        val answer = AiMessage(false).apply { streaming = true; status = "Waiting for gemma" }
        app.ai.running[7L] = AiTask(7L, "Who is Evelyn?", answer)
        val service = Robolectric.buildService(AiService::class.java).create().startCommand(0, 1).get()
        val n = shadowOf(service).lastForegroundNotification
        assertNotNull("foreground notification", n)
        assertEquals("Who is Evelyn?", n.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertTrue(n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT).toString().startsWith("Waiting for gemma"))
        assertEquals("Stop", n.actions.single().title.toString())
        app.ai.running.clear()
    }

    @Test fun finishedReplyNotificationOpensTheChat() {
        AiService.finished(app, 7L, "AI reply ready · Game", "No line says Evelyn is Fiona's mother.")
        val nm = app.getSystemService(NotificationManager::class.java)
        val posted = shadowOf(nm).allNotifications.single { it.extras.getString(NotificationCompat.EXTRA_TITLE) == "AI reply ready · Game" }
        val intent = shadowOf(posted.contentIntent).savedIntent
        assertEquals(7L, intent.getLongExtra(AiService.EXTRA_GAME, -1))
        AiService.clearFinished(app, 7L)
        assertTrue(shadowOf(nm).allNotifications.none { it.extras.getString(NotificationCompat.EXTRA_TITLE) == "AI reply ready · Game" })
    }

    @Test fun settingsKeepPromptAndTokens() {
        val c = com.storyanalyser.data.ai.AiConfig(enabled = true, maxTokens = 2048, systemPrompt = "Be brief about {game}.")
        val back = com.storyanalyser.data.ai.AiConfig.fromJson(c.toJson())
        assertEquals(2048, back.maxTokens)
        assertEquals("Be brief about {game}.", back.systemPrompt)
        assertEquals(null, com.storyanalyser.data.ai.AiConfig.fromJson(c.copy(systemPrompt = null).toJson()).systemPrompt)
        assertEquals(8192, com.storyanalyser.data.ai.AiConfig.fromJson("""{"enabled":true}""").maxTokens)
    }
}

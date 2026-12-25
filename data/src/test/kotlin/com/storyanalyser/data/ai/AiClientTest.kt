package com.storyanalyser.data.ai

import com.storyanalyser.data.db.CharacterEntity
import com.storyanalyser.data.db.RelationshipEntity
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The client against a tiny OpenAI-compatible server (LM Studio-like: SSE stream with <think>). */
@RunWith(RobolectricTestRunner::class)
class AiClientTest {
    private lateinit var server: MockAiServer
    private val ep get() = AiEndpoint("t", AiProvider.LM_STUDIO, "Local", "http://127.0.0.1:${server.port}", model = "qwen3-8b")

    @Before fun start() {
        server = MockAiServer(listOf("qwen3-8b", "gemma-3-12b")) { listOf("<thi", "nk>planning</th", "ink>Lisa is ", "Mark's **sister**.") }
    }

    @After fun stop() = server.close()

    @Test fun listsModelsAddingV1() = runBlocking {
        assertEquals(listOf("gemma-3-12b", "qwen3-8b"), AiClient.models(ep))
    }

    @Test fun streamsAndSeparatesThinking() = runBlocking {
        val chunks = AiClient.chat(ep, listOf(ChatMessage("user", "hi")), 0.5f).toList()
        assertEquals("Lisa is Mark's **sister**.", chunks.filterIsInstance<AiChunk.Text>().joinToString("") { it.text })
        assertEquals("planning", chunks.filterIsInstance<AiChunk.Thinking>().joinToString("") { it.text })
        assertTrue(server.lastBody.contains("\"model\":\"qwen3-8b\"") && server.lastBody.contains("\"stream\":true"))
    }

    @Test fun unreachableServerSaysWhatToCheck() = runBlocking {
        val dead = AiEndpoint("d", AiProvider.LM_STUDIO, "Dead", "http://127.0.0.1:1", model = "x")
        val e = runCatching { AiClient.models(dead) }.exceptionOrNull()
        assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("same Wi-Fi"))
    }

    @Test fun parsesLenientRelationshipJson() {
        val cast = listOf(CharacterEntity(1, "l", "Lisa"), CharacterEntity(1, "m", "Mark Stone"), CharacterEntity(1, "a", "Anna"))
        val existing = listOf(RelationshipEntity(1, 1, "a", "m", "friend", "friend", true))
        val answer = """Sure! ```json
            [{"from":"Lisa","to":"Mark","label":"Sister","type":"family","evidence":"Hey bro"},
             {"from":"Anna","to":"Mark Stone","label":"girlfriend","type":"romance"},
             {"from":"Anna","to":"Mark Stone","label":"friend","type":"friend"},
             {"from":"Ghost","to":"Lisa","label":"aunt","type":"family"}]```"""
        val out = RelationshipSuggester.parse(answer, cast, existing)
        assertEquals(listOf("l>m sister family", "a>m girlfriend romance"), out.map { "${it.fromKey}>${it.toKey} ${it.label} ${it.type}" })
        assertEquals(1L, out[1].replaces?.id)
    }

    private fun ep(m: MockAiServer) = AiEndpoint("t", AiProvider.LM_STUDIO, "Local", "http://127.0.0.1:${m.port}/v1", model = "m")
    private fun sse(vararg events: String) = "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n" + events.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"

    @Test fun reasoningFieldThenContent() = runBlocking {
        MockAiServer(raw = { sse("""{"choices":[{"delta":{"reasoning_content":"hmm"}}]}""", """{"choices":[{"delta":{"content":null,"reasoning_content":" ok"}}]}""", """{"choices":[{"delta":{"content":"Answer"},"finish_reason":"stop"}]}""") }) { emptyList() }.use { m ->
            val c = AiClient.chat(ep(m), listOf(ChatMessage("user", "q")), 0f).toList()
            assertEquals("Answer", c.filterIsInstance<AiChunk.Text>().joinToString("") { it.text })
            assertEquals("hmm ok", c.filterIsInstance<AiChunk.Thinking>().joinToString("") { it.text })
        }
    }

    @Test fun errorAsStringInsideTheStream() = runBlocking {
        MockAiServer(raw = { sse("""{"error":"Model unloaded"}""") }) { emptyList() }.use { m ->
            val e = runCatching { AiClient.chat(ep(m), listOf(ChatMessage("user", "q")), 0f).toList() }.exceptionOrNull()
            assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("Model unloaded"))
        }
    }

    @Test fun emptyStreamExplainsInsteadOfStayingBlank() = runBlocking {
        MockAiServer(raw = { sse("""{"choices":[{"delta":{"reasoning_content":"long thought"},"finish_reason":"length"}]}""") }) { emptyList() }.use { m ->
            val e = runCatching { AiClient.chat(ep(m), listOf(ChatMessage("user", "q")), 0f).toList() }.exceptionOrNull()
            assertTrue(e?.message.orEmpty(), e?.message.orEmpty().contains("output limit"))
        }
    }

    @Test fun systemRoleRejectedIsRetriedFolded() = runBlocking {
        MockAiServer(raw = { body ->
            if (body.contains("\"role\":\"system\"")) "HTTP/1.1 400 Bad Request\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n{\"error\":\"Error rendering prompt with jinja template: System role not supported\"}"
            else null
        }) { listOf("fine") }.use { m ->
            val c = AiClient.chat(ep(m), listOf(ChatMessage("system", "S"), ChatMessage("user", "q")), 0f).toList()
            assertEquals("fine", c.filterIsInstance<AiChunk.Text>().joinToString("") { it.text })
            assertEquals(2, m.requests)
            assertTrue(m.lastBody.contains("S\\n\\n---\\n\\nq"))
        }
    }

    @Test fun plainJsonAnswerWithoutStreaming() = runBlocking {
        MockAiServer(raw = { "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n" + """{"choices":[{"message":{"content":"<think>x</think>Plain"}}]}""" }) { emptyList() }.use { m ->
            assertEquals("Plain", AiClient.complete(ep(m), listOf(ChatMessage("user", "q"))))
        }
    }

    @Test fun eventSplitOverSeveralDataLines() = runBlocking {
        MockAiServer(raw = { "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n: ping\n\ndata: {\"choices\":[{\"delta\":\ndata: {\"content\":\"Split\"}}]}\n\ndata: [DONE]\n\n" }) { emptyList() }.use { m ->
            assertEquals("Split", AiClient.complete(ep(m), listOf(ChatMessage("user", "q"))))
        }
    }

    /** The exact packets LM Studio 0.4.28 streamed for Gemma 4 E4B (reasoning first, then the answer). */
    @Test fun realLmStudioGemmaStream() = runBlocking {
        val sse = javaClass.getResource("/ai/lmstudio-gemma4-stream.sse")!!.readText()
        MockAiServer(raw = { "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n$sse" }) { emptyList() }.use { m ->
            val c = AiClient.chat(ep(m), listOf(ChatMessage("system", "S"), ChatMessage("user", "who is she")), 0.6f).toList()
            val text = c.filterIsInstance<AiChunk.Text>().joinToString("") { it.text }
            val thinking = c.filterIsInstance<AiChunk.Thinking>().joinToString("") { it.text }
            assertTrue(text, text.startsWith("The pronoun \"she\" is ambiguous"))
            assertEquals(614, text.length)
            assertTrue(thinking.startsWith("Thinking Process:"))
        }
    }

    @Test fun truncatedTreeAnswerStillYieldsCompleteItemsAndDropsContradictions() {
        val cast = listOf(CharacterEntity(1, "e", "Evelyn"), CharacterEntity(1, "d", "Dick"), CharacterEntity(1, "r", "Rachel"))
        val cut = """[
  {"person":"Evelyn","role":"mother","of":"Dick","type":"family","evidence":"Mom?"},
  {"person":"Rachel","role":"sister","of":"Dick","type":"family"},
  {"person":"Evelyn","role":"mother","of":"Rachel","type":"family"},
  {"person":"Evelyn","role":"father","of":"Rachel","type":"family"},
  {"person":"Dick","role":"son","of":"Eve"""
        val out = RelationshipSuggester.parse(cut, cast, emptyList())
        assertEquals(listOf("e>d mother", "r>d sister", "e>r mother"), out.map { "${it.fromKey}>${it.toKey} ${it.label}" })
    }
}

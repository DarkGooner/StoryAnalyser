package com.storyanalyser.data.ai

import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class ChatMessage(val role: String, val content: String)

/** What a streamed answer produces: visible text, and "thinking" from reasoning models (kept apart). */
sealed interface AiChunk {
    data class Archive(val id: String, val state: String): AiChunk
    data class Text(val text: String) : AiChunk
    data class Thinking(val text: String) : AiChunk
}

/** [retryAfterMs]: when the server says it may be asked again. */
class AiException(message: String, val retryAfterMs: Long? = null) : IOException(message)

/**
 * Minimal client for the OpenAI chat-completions protocol, which LM Studio, Ollama, Groq, OpenAI,
 * OpenRouter, Gemini and most local servers implement. Streams with server-sent events.
 */
object AiClient {
    private fun url(ep: AiEndpoint, path: String) = ep.baseUrl.trim().trimEnd('/').let { b ->
        // people paste the server root ("http://pc:1234"): add the /v1 the API lives under
        if (Regex("""^https?://[^/]+$""").matches(b) && ep.provider != AiProvider.GEMINI) "$b/v1$path" else "$b$path"
    }

    private fun open(ep: AiEndpoint, path: String, post: Boolean, timeoutMs: Int): HttpURLConnection {
        val c = URL(url(ep, path)).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = timeoutMs
        c.requestMethod = if (post) "POST" else "GET"
        c.setRequestProperty("Accept", "application/json, text/event-stream")
        if (ep.apiKey.isNotBlank()) c.setRequestProperty("Authorization", "Bearer ${ep.apiKey.trim()}")
        if (ep.provider == AiProvider.OPENROUTER) { c.setRequestProperty("HTTP-Referer", "https://github.com/storyanalyser"); c.setRequestProperty("X-Title", "Story Analyser") }
        if (post) { c.doOutput = true; c.setRequestProperty("Content-Type", "application/json") }
        return c
    }

    private fun errorOf(c: HttpURLConnection): AiException {
        val body = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
        val msg = runCatching { JSONObject(body).let { o -> o.optJSONObject("error")?.optString("message") ?: o.optString("error") ?: o.optString("message") } }.getOrNull()
        return AiException("HTTP ${c.responseCode}: ${msg?.takeIf { it.isNotBlank() } ?: body.take(300).ifBlank { c.responseMessage ?: "error" }}",
            c.getHeaderField("Retry-After")?.trim()?.toDoubleOrNull()?.takeIf { it > 0 }?.let { (it * 1000).toLong() })
    }

    private fun friendly(e: Throwable, ep: AiEndpoint): Throwable = when (e) {
        is java.net.ConnectException, is java.net.SocketTimeoutException, is java.net.NoRouteToHostException ->
            AiException("Can't reach ${ep.baseUrl}. " + if (ep.provider == AiProvider.LM_STUDIO || ep.provider == AiProvider.OLLAMA)
                "Check the server is running, allows the local network, and that the phone is on the same Wi-Fi." else "Check the address and your connection.")
        is java.net.UnknownHostException -> AiException("Unknown host in ${ep.baseUrl}.")
        is javax.net.ssl.SSLException -> AiException("Secure connection failed (${e.message}). For a server on your network use http://, not https://.")
        else -> e
    }

    /** Model ids the server offers. */
    suspend fun models(ep: AiEndpoint): List<String> {
        if (ep.deepSeekWeb) return listOf(DeepSeek.MODEL)
        var failed: Throwable? = null
        for (e in KeyRing.shared.order(ep, System.currentTimeMillis())) {
            try { return listModels(e) } catch (x: AiException) { if (KeyRing.verdict(x, 0) == null) throw x; failed = failed ?: x }
        }
        throw failed!!
    }

    private suspend fun listModels(ep: AiEndpoint): List<String> = withContext(Dispatchers.IO) {
        try {
            val c = open(ep, "/models", post = false, timeoutMs = 15_000)
            if (c.responseCode !in 200..299) throw errorOf(c)
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            val data = o.optJSONArray("data") ?: o.optJSONArray("models") ?: JSONArray()
            (0 until data.length()).mapNotNull { i -> data.optJSONObject(i)?.let { it.optString("id").ifEmpty { it.optString("name") } }?.removePrefix("models/")?.ifEmpty { null } }.sorted()
        } catch (e: Throwable) { throw friendly(e, ep) }
    }

    /** One complete answer (no streaming); used for structured tasks. */
    suspend fun complete(ep: AiEndpoint, messages: List<ChatMessage>, temperature: Float = 0.2f, maxTokens: Int = 8192, idleTimeoutMs: Int = 600_000): String {
        val sb = StringBuilder()
        var state = "interrupted"
        chat(ep, messages, temperature, maxTokens, idleTimeoutMs = idleTimeoutMs).collect {
            if (it is AiChunk.Text) sb.append(it.text)
            if (it is AiChunk.Archive) state = it.state
        }
        if (ep.deepSeekWeb && state != "complete") throw AiException(DeepSeek.description(state, sb.isNotEmpty()) +
            " Open Saved replies in Settings › AI. Incomplete results are excluded from automatic edits.")
        return if (ep.deepSeekWeb) sb.toString() else stripThinking(sb.toString())
    }

    /** Streams an answer, with the least busy of [ep]'s keys; one that is turned away hands over to the next. */
    fun chat(ep: AiEndpoint, messages: List<ChatMessage>, temperature: Float, maxTokens: Int = 8192, idleTimeoutMs: Int = 600_000, onRetry: (String) -> Unit = {}): Flow<AiChunk> {
        if (ep.deepSeekWeb) return flow<AiChunk> {
            DeepSeek.send(ep, messages, onRetry) { emit(it) }
        }.flowOn(Dispatchers.IO)
        val each = ep.perKey()
        if (each.size == 1) return chatWith(each[0], messages, temperature, maxTokens, idleTimeoutMs, onRetry)
        return flow {
            val ring = KeyRing.shared
            var failed: AiException? = null
            val remaining = each.toMutableList()
            while (remaining.isNotEmpty()) {
                // Reserve the least-busy ready key atomically, even across simultaneous chat collectors.
                val e = synchronized(ring) {
                    val now = System.currentTimeMillis()
                    ring.best(remaining.filter { ring.resting(it,now) == null }) { it }?.also { ring.begin(it,now) }
                } ?: break
                remaining.remove(e)
                var said = false
                try {
                    chatWith(e, messages, temperature, maxTokens, idleTimeoutMs, onRetry).collect { said = true; emit(it) }
                    ring.worked(e)
                    return@flow
                } catch (x: AiException) {
                    val now = System.currentTimeMillis()
                    val v = KeyRing.verdict(x, now)
                    if (v == null || said) throw x
                    ring.rest(e, now + (v.restMs ?: 20_000), v.why, x.message.orEmpty(), v.whole)
                    failed = x
                    onRetry("Key ${each.indexOf(e) + 1} can't answer now; trying another")
                } finally { ring.end(e) }
            }
            throw AiException("None of the ${each.size} keys can answer now. ${failed?.message.orEmpty()}")
        }
    }

    /**
     * Streams an answer. Tolerant of what different servers send: SSE or a single JSON body,
     * `delta` / `message` / `text` fields, reasoning in its own field or in `<think>` tags, errors as
     * objects or strings. Chat templates without a system role (Gemma, some Mistral builds) get the
     * system text folded into the first user message and the request is retried once.
     */
    private fun chatWith(ep: AiEndpoint, messages: List<ChatMessage>, temperature: Float, maxTokens: Int, idleTimeoutMs: Int, onRetry: (String) -> Unit): Flow<AiChunk> = flow {
        var sent = messages
        var reasoning = ep.reasoning
        var extrasOk = true
        var folded = false
        var tokens = maxTokens
        repeat(4) {
            try {
                stream(ep, sent, temperature, tokens, if (extrasOk) reasoning else "full", idleTimeoutMs) { emit(it) }
                return@flow
            } catch (e: OutOfRoom) {
                // a reasoning model spent its whole budget thinking: once more, with reasoning turned down
                if (reasoning != "auto" && reasoning != "full") throw AiException(e.message!!)
                reasoning = "off"; tokens = maxOf(tokens, 8192)
                onRetry("The model ran out of room while thinking; asking again with short reasoning")
                emit(AiChunk.Thinking("\n\n— ran out of room; retrying with reasoning turned down —\n\n"))
            } catch (e: AiException) {
                val m = e.message.orEmpty().lowercase()
                val roleProblem = !folded && sent.firstOrNull()?.role == "system" &&
                    (("system" in m && ("role" in m || "support" in m)) || "template" in m || "conversation roles" in m || "only user and assistant" in m)
                val extrasProblem = extrasOk && reasoning != "auto" && reasoning != "full" &&
                    ("chat_template_kwargs" in m || "reasoning_effort" in m || "unrecognized" in m || "extra" in m || "unknown" in m || "not permitted" in m)
                when {
                    extrasProblem -> extrasOk = false
                    roleProblem -> { folded = true; sent = foldSystem(sent) }
                    else -> throw e
                }
            }
        }
        throw AiException("The server kept rejecting the request.")
    }.flowOn(Dispatchers.IO)

    /** Thinking used up the output limit before any answer. */
    private class OutOfRoom(message: String) : Exception(message)

    /**
     * How long [ep]'s server takes to give a short answer with each of [models] (ms; -1 when the
     * model doesn't answer). Runs a few at a time; [onResult] reports each as it finishes.
     */
    suspend fun measure(ep: AiEndpoint, models: List<String>, parallel: Int = 4, onResult: (String, Long) -> Unit) = kotlinx.coroutines.coroutineScope {
        val gate = kotlinx.coroutines.sync.Semaphore(parallel)
        val each = ep.perKey()
        models.mapIndexed { i, m ->
            async(Dispatchers.IO) {
                gate.acquire()
                try {
                    val t = System.currentTimeMillis()
                    val ok = runCatching {
                        kotlinx.coroutines.withTimeout(45_000) {
                            stream(each[i % each.size].copy(model = m), listOf(ChatMessage("user", "Reply with one short sentence: who is Sherlock Holmes?")), 0.2f, 1024, "off", 600_000) { }
                        }
                    }.isSuccess
                    onResult(m, if (ok) System.currentTimeMillis() - t else -1)
                } finally { gate.release() }
            }
        }.forEach { it.await() }
    }

    /** Model ids that are for chat (not embeddings, rerankers, guards, speech, images...). */
    fun chatModels(ids: List<String>): List<String> = ids.filterNot {
        Regex("""(?i)embed|rerank|retriev|guard|safety|moderat|clip|whisper|tts|speech|transcri|detector|gliner|translate|calibration|vision-only|image-gen|flux|stable-diffusion|sdxl|starcoder|parakeet|canary|riva""").containsMatchIn(it)
    }

    /** Puts the system text at the start of the first user message. */
    fun foldSystem(messages: List<ChatMessage>): List<ChatMessage> {
        val sys = messages.filter { it.role == "system" }.joinToString("\n\n") { it.content }
        val rest = messages.filter { it.role != "system" }.toMutableList()
        val i = rest.indexOfFirst { it.role == "user" }
        if (i >= 0) rest[i] = ChatMessage("user", sys + "\n\n---\n\n" + rest[i].content) else rest.add(0, ChatMessage("user", sys))
        return rest
    }

    private suspend fun stream(ep: AiEndpoint, messages: List<ChatMessage>, temperature: Float, maxTokens: Int, reasoning: String, idleTimeoutMs: Int, emit: suspend (AiChunk) -> Unit) {
        val body = JSONObject().put("model", ep.model).put("stream", true).put("temperature", temperature.toDouble()).put("max_tokens", maxTokens)
            .put("messages", JSONArray().apply { messages.forEach { put(JSONObject().put("role", it.role).put("content", it.content)) } })
        // reasoning switches: the OpenAI-style effort, and the chat-template flag vLLM / NIM / LM Studio models read
        when (reasoning) {
            "off" -> body.put("reasoning_effort", "low").put("chat_template_kwargs", JSONObject().put("enable_thinking", false).put("thinking", false))
            "low" -> body.put("reasoning_effort", "low")
        }
        val conn0 = open(ep, "/chat/completions", post = true, timeoutMs = idleTimeoutMs)
        // a blocked read doesn't notice cancellation: closing the connection ends it
        val closer = kotlinx.coroutines.CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Default) {
            try { kotlinx.coroutines.awaitCancellation() } finally { runCatching { conn0.disconnect() } }
        }
        try {
        val c = try {
            // local models can take minutes to read a long prompt before the first word
            conn0.also { conn ->
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
                if (conn.responseCode !in 200..299) throw errorOf(conn)
            }
        } catch (e: AiException) { throw e } catch (e: Throwable) { throw friendly(e, ep) }
        val split = ThinkSplitter()
        var gotText = false
        var gotAny = false
        var finish: String? = null
        var lastRaw = ""
        suspend fun handle(o: JSONObject) {
            errorText(o)?.let { throw AiException(it) }
            val choice = o.optJSONArray("choices")?.optJSONObject(0) ?: return
            choice.optString("finish_reason").takeIf { it.isNotEmpty() && it != "null" }?.let { finish = it }
            val d = choice.optJSONObject("delta") ?: choice.optJSONObject("message")
            for (k in listOf("reasoning_content", "reasoning", "thinking")) {
                val r = d?.opt(k) as? String ?: continue
                if (r.isNotEmpty()) { gotAny = true; emit(AiChunk.Thinking(r)) }
            }
            val text = (d?.opt("content") as? String) ?: (choice.opt("text") as? String) ?: ""
            if (text.isNotEmpty()) {
                gotAny = true
                for (ch in split.feed(text)) { if (ch is AiChunk.Text && ch.text.isNotBlank()) gotText = true; emit(ch) }
            }
        }
        try {
            val reader: BufferedReader = c.inputStream.bufferedReader()
            val isSse = c.contentType.orEmpty().contains("event-stream")
            if (!isSse) {
                val all = reader.readText()
                lastRaw = all.take(400)
                if (all.trimStart().startsWith("data:")) {
                    for (line in all.lines()) parseSse(line)?.let { handle(it) }
                } else runCatching { JSONObject(all) }.getOrNull()?.let { handle(it) } ?: throw AiException("The server's answer wasn't understood: ${all.take(200)}")
            } else {
                var data = StringBuilder()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    if (line.isBlank()) {
                        // end of an event: some servers split JSON over several data: lines
                        if (data.isNotEmpty()) { val d = data.toString(); data = StringBuilder(); if (d.trim() == "[DONE]") break; lastRaw = d.take(400); runCatching { JSONObject(d) }.getOrNull()?.let { handle(it) } }
                        continue
                    }
                    if (line.startsWith(":")) continue // keep-alive comment
                    if (line.startsWith("event:") && line.contains("error")) { data.append("{\"error\":"); continue }
                    if (!line.startsWith("data:")) continue
                    val payload = line.removePrefix("data:").trimStart()
                    if (payload.trim() == "[DONE]") break
                    // one-line events (the usual case) are handled right away
                    val o = if (data.isEmpty()) runCatching { JSONObject(payload) }.getOrNull() else null
                    if (o != null) { lastRaw = payload.take(400); handle(o) } else data.append(payload)
                }
                if (data.isNotEmpty() && data.toString().trim() != "[DONE]") runCatching { JSONObject(data.toString()) }.getOrNull()?.let { handle(it) }
            }
            split.flush()?.let { if (it is AiChunk.Text && it.text.isNotBlank()) gotText = true; emit(it) }
        } catch (e: AiException) { throw e } catch (e: java.net.SocketTimeoutException) {
            throw AiException("The model sent nothing for ${idleTimeoutMs / 60_000} minutes. Try a smaller context (Settings › AI) or a faster model.")
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
            throw AiException("The connection broke while the answer was coming in (${e.message ?: e.javaClass.simpleName}).")
        } finally { runCatching { c.disconnect() } }
        if (!gotText) {
            throw AiException(when {
                finish == "length" && gotAny -> throw OutOfRoom("The model used up its output limit while thinking, even with reasoning turned down. Try another model, or raise the response limit on the server.")
                finish == "length" -> "The model used up its output limit before answering. Raise the response limit on the server, or ask a shorter question."
                gotAny -> "The model only produced reasoning, no answer."
                else -> "The server finished without an answer${finish?.let { " (finish: $it)" } ?: ""}." + if (lastRaw.isNotBlank()) " Last data: ${lastRaw.take(160)}" else ""
            })
        }
        } finally { closer.cancel() }
    }

    private fun parseSse(line: String): JSONObject? {
        if (!line.startsWith("data:")) return null
        val p = line.removePrefix("data:").trim()
        if (p == "[DONE]") return null
        return runCatching { JSONObject(p) }.getOrNull()
    }

    /** `{"error":{"message":..}}`, `{"error":"..."}` or `{"message":..,"type":"error"}`. */
    private fun errorText(o: JSONObject): String? {
        val e = o.opt("error") ?: return if (o.optString("type") == "error") o.optString("message", "error") else null
        return when (e) {
            is JSONObject -> e.optString("message").ifEmpty { e.toString() }
            is String -> e.ifEmpty { null }
            else -> null
        }
    }

    /** Removes `<think>…</think>` blocks some local models put in their answer. */
    fun stripThinking(s: String): String = s.replace(Regex("""(?s)<think>.*?</think>"""), "").replace(Regex("""(?s)^.*?</think>"""), "").trim()

    /** Splits streamed text into thinking (inside `<think>` tags) and answer. */
    private class ThinkSplitter {
        private var inThink = false
        private val pending = StringBuilder()
        fun feed(t: String): List<AiChunk> {
            pending.append(t)
            val out = ArrayList<AiChunk>()
            while (pending.isNotEmpty()) {
                val tag = if (inThink) "</think>" else "<think>"
                val i = pending.indexOf(tag)
                if (i >= 0) {
                    if (i > 0) out += chunk(pending.substring(0, i))
                    pending.delete(0, i + tag.length); inThink = !inThink
                    continue
                }
                // keep a possible partial tag for the next piece
                val keep = (1 until tag.length).lastOrNull { k -> pending.length >= k && tag.startsWith(pending.substring(pending.length - k)) } ?: 0
                val emit = pending.substring(0, pending.length - keep)
                if (emit.isNotEmpty()) out += chunk(emit)
                pending.delete(0, pending.length - keep)
                break
            }
            return out
        }
        private fun chunk(s: String): AiChunk = if (inThink) AiChunk.Thinking(s) else AiChunk.Text(s)
        /** Whatever is held back waiting for a tag that never came. */
        fun flush(): AiChunk? = if (pending.isEmpty()) null else chunk(pending.toString()).also { pending.clear() }
    }
}

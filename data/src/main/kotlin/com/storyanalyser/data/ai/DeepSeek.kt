package com.storyanalyser.data.ai

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.*
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
/** One FIFO queue shared by chat, connection tests, speaker checks and story readers. */
object DeepSeek {
    const val PC = "http://127.0.0.1:8787/v1"
    const val MODEL = "deepseek-web"
    val keyPattern = Regex("[!-~]{16,256}")
    private val ids = Regex("chatcmpl-[0-9]{8}T[0-9]{9}Z-[0-9a-f]{16}")
    private val states = setOf("complete","interrupted","replaced","truncated","filtered")
    private val queue = Mutex()
    data class Record(val id: String, val state: String, val time: Long, val bytes: Long, val text: String = "")
    fun description(state: String, text: Boolean) = when (state) {
        "complete" -> "Complete"
        "recording" -> "Saving reply…"
        "filtered" -> if (text) "DeepSeek flagged the reply. Earlier text is saved." else "DeepSeek flagged this before any answer arrived."
        "replaced" -> "The page changed its reply. The original text is saved."
        "truncated" -> "Length limit reached. The available text is saved."
        else -> if (text) "Interrupted. The available text is saved." else "Interrupted before any answer arrived."
    }

    suspend fun send(ep: AiEndpoint, messages: List<ChatMessage>, status: (String) -> Unit, emit: suspend (AiChunk) -> Unit) {
        if (!ep.configured) throw AiException("Finish setting up DeepSeek Web first.")
        if (queue.isLocked) status("Queued behind another DeepSeek request")
        queue.withLock {
            currentCoroutineContext().ensureActive()
            status("Waiting for DeepSeek Web")
            pc(ep,messages,emit)
        }
    }

    // The phone never sends the bridge credential to a configurable host or follows redirects.
    private suspend fun <T> http(key: String?, path: String, body: JSONObject?, read: suspend (HttpURLConnection) -> T): T = coroutineScope {
        if (key != null && !keyPattern.matches(key)) throw AiException("Pair the PC bridge again.")
        val c = URL(PC + path).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        val closer = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { runCatching { c.disconnect() } }
        }
        try {
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.connectTimeout = 9000
            c.readTimeout = if (path == "/chat/completions") 610000 else 15000
            if (key != null) c.setRequestProperty("Authorization", "Bearer $key")
            if (body != null) {
                val bytes = body.toString().toByteArray()
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type","application/json")
                c.setFixedLengthStreamingMode(bytes.size)
                c.outputStream.use { it.write(bytes) }
            }
            if (c.responseCode !in 200..299) {
                val why = runCatching { JSONObject(c.errorStream.bufferedReader().use { it.readText() }).getJSONObject("error").getString("message") }.getOrNull()
                throw AiException("HTTP ${c.responseCode} · " + (why ?: "Check the PC connection."))
            }
            read(c)
        } catch (_: java.net.ConnectException) {
            throw AiException("Run start.cmd and connect-android.cmd on your PC, then check USB debugging.")
        } finally {
            closer.cancel()
            c.disconnect()
        }
    }

    private fun json(c: HttpURLConnection) = JSONObject(c.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
    suspend fun pair(code: String): String = withContext(Dispatchers.IO) {
        if (!code.matches(Regex("[0-9]{8}"))) throw AiException("Enter the eight digits on the PC.")
        http(null, "/pair/redeem", JSONObject().put("code",code)) {
            json(it).getString("key").takeIf(keyPattern::matches) ?: throw AiException("Invalid bridge key.")
        }
    }

    private suspend fun pc(ep: AiEndpoint, messages: List<ChatMessage>, emit: suspend (AiChunk) -> Unit) {
        val request = JSONObject().put("model", MODEL).put("stream",true).put("messages", JSONArray().apply {
            messages.forEach { put(JSONObject().put("role",it.role).put("content",it.content)) }
        })
        http(ep.apiKey, "/chat/completions",request) { c ->
            val id = c.getHeaderField("X-Archive-Id").orEmpty()
            if (!ids.matches(id)) throw AiException("Expected the DeepSeek Web bridge. Check the PC version.")
            emit(AiChunk.Archive(id,"recording"))
            var final = "interrupted"
            var nonempty = false
            c.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = input.readLine() ?: break
                    if (!line.startsWith("data:")) continue
                    val payload = line.substring(5).trim()
                    if (payload == "[DONE]") break
                    val o = JSONObject(payload)
                    o.optJSONObject("error")?.let { throw AiException(it.optString("message","Bridge error")) }
                    if (o.optString("id",id) != id) throw AiException("The reply ID changed.")
                    val choice = o.optJSONArray("choices")?.optJSONObject(0) ?: continue
                    val text = choice.optJSONObject("delta")?.opt("content") as? String
                    if (!text.isNullOrEmpty()) {
                        nonempty = true
                        emit(AiChunk.Text(text))
                    }
                    val archive = o.optJSONObject("archive")
                    if (archive != null) {
                        if (archive.optString("id") != id) throw AiException("The archive ID changed.")
                        final = archive.optString("status").takeIf { it in states } ?: "interrupted"
                    }
                    if (choice.optString("finish_reason") == "content_filter") final = "filtered"
                }
            }
            emit(AiChunk.Archive(id, if (!nonempty && final == "complete") "interrupted" else final))
        }
    }

    private fun parse(o: JSONObject): Record {
        val id = o.getString("id")
        require(ids.matches(id))
        return Record(id,o.optString("status"),o.optLong("created") * 1000L,o.optLong("bytes"),o.optString("content"))
    }
    suspend fun list(ep: AiEndpoint): List<Record> = withContext(Dispatchers.IO) {
        require(ep.deepSeekWeb)
        http(ep.apiKey, "/archive?limit=50",null) { c ->
            val data = json(c).getJSONArray("data")
            List(data.length()) { parse(data.getJSONObject(it)) }
        }
    }
    suspend fun read(ep: AiEndpoint, id: String): Record = withContext(Dispatchers.IO) {
        require(ep.deepSeekWeb && ids.matches(id))
        http(ep.apiKey, "/archive/$id",null) {
            parse(json(it)).also { r -> require(r.id == id) }
        }
    }
}

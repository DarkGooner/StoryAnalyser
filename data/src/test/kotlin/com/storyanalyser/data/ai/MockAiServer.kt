package com.storyanalyser.data.ai

import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * A minimal OpenAI-compatible server for tests (plain sockets: android.jar has no HttpServer).
 * [answer] gets the request body and returns the pieces to stream.
 */
class MockAiServer(
    private val models: List<String> = listOf("qwen3-8b"),
    /** Full raw HTTP response for a chat request, instead of the standard stream (null: stream [answer]). */
    private val raw: (String) -> String? = { null },
    private val answer: (String) -> List<String>,
) : AutoCloseable {
    private val socket = ServerSocket(0)
    val port: Int get() = socket.localPort
    var lastBody = ""
        private set
    var requests = 0
        private set

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { handle(s) }; runCatching { s.close() } }
            }
        }
    }

    private fun handle(s: Socket) {
        val inp = s.getInputStream().buffered()
        fun readLine(): String { val sb = StringBuilder(); while (true) { val c = inp.read(); if (c < 0 || c == '\n'.code) break; if (c != '\r'.code) sb.append(c.toChar()) }; return sb.toString() }
        val request = readLine()
        var length = 0
        while (true) { val h = readLine(); if (h.isEmpty()) break; if (h.lowercase().startsWith("content-length:")) length = h.substringAfter(':').trim().toInt() }
        val body = ByteArray(length).also { var n = 0; while (n < length) { val r = inp.read(it, n, length - n); if (r < 0) break; n += r } }.decodeToString()
        val out = s.getOutputStream()
        val path = request.split(' ').getOrNull(1).orEmpty()
        if (path.endsWith("/models")) {
            val b = """{"data":[${models.joinToString(",") { "{\"id\":\"$it\"}" }}]}""".toByteArray()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); out.write(b)
        } else {
            lastBody = body
            requests++
            raw(body)?.let { out.write(it.toByteArray()); out.flush(); return }
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
            for (piece in answer(body)) {
                out.write("data: {\"choices\":[{\"delta\":{\"content\":${org.json.JSONObject.quote(piece)}}}]}\n\n".toByteArray()); out.flush()
            }
            out.write("data: [DONE]\n\n".toByteArray())
        }
        out.flush()
    }

    override fun close() = socket.close()
}

package com.storyanalyser.data.ai

import com.storyanalyser.data.reading.ModelPool
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class KeyRingTest {
    private val msgs = listOf(ChatMessage("user", "x"))
    private fun freepi(vararg k: String) = AiEndpoint("f", AiProvider.FREEPI, "F", "https://f/v1", model = "ds").withKeys(k.toList())

    @Test fun keysAreKeptAndOldSettingsStillRead() {
        val e = freepi("a", "", " b ", "a")
        assertEquals(listOf("a", "b"), AiEndpoint.fromJson(e.toJson()).keys)
        assertEquals(listOf("k"), AiEndpoint.fromJson(org.json.JSONObject("""{"id":"1","provider":"GROQ","url":"https://g","key":"k","model":"m"}""")).keys)
        // the same service connected twice: reading uses the keys of both
        val two = AiConfig(true, listOf(freepi("a", "b"), freepi("b", "c").copy(id = "g")))
        assertEquals(listOf("a", "b", "c"), ModelPool.of(two, "FREEPI ds").readers.single().keys)
    }

    @Test fun requestsAreSpreadEvenly() = runTest {
        val used = ArrayList<String>()
        val pool = ModelPool(listOf(freepi("a", "b", "c")), clock = { testScheduler.currentTime }) { e, _, _ -> used += e.apiKey; delay(2_000); "ok" }
        assertEquals(24, pool.width)
        (1..30).map { async { pool.ask(msgs, 10, {}, spill = true) { true } } }.awaitAll()
        assertEquals(mapOf("a" to 10, "b" to 10, "c" to 10), used.groupingBy { it }.eachCount())
    }

    /** One key hits its daily cap, one is wrong, one is asked too fast: the work goes on, and dead keys aren't asked again and again. */
    @Test fun keysThatFailStepAside() = runTest {
        val used = ArrayList<String>()
        val pool = ModelPool(listOf(freepi("cap", "wrong", "fast", "good")), clock = { testScheduler.currentTime }) { e, _, _ ->
            used += e.apiKey; delay(1_000)
            when (e.apiKey) {
                "cap" -> if (used.count { it == "cap" } > 5) throw AiException("HTTP 429: Per-user daily cap of \$5.00 reached; resets at UTC midnight") else "ok"
                "wrong" -> throw AiException("HTTP 401: Unauthorized")
                "fast" -> if (used.count { it == "fast" } % 3 == 0) throw AiException("HTTP 429: slow down", 20_000) else "ok"
                else -> "ok"
            }
        }
        repeat(60) { assertEquals("ok", pool.ask(msgs, 10, {}, spill = true) { true }.text) }
        val n = used.groupingBy { it }.eachCount()
        assertEquals(6, n["cap"]); assertEquals(1, n["wrong"]); assertTrue("$n", n.getValue("good") > 20 && n.getValue("fast") > 5)
    }

    @Test fun whenEveryKeyIsUsedUpItSaysSoAtOnce() = runTest {
        var calls = 0
        val pool = ModelPool(listOf(freepi("a", "b")), clock = { testScheduler.currentTime }) { _, _, _ -> calls++; throw AiException("HTTP 429: daily cap reached; resets at UTC midnight") }
        repeat(3) {
            try { pool.ask(msgs, 10, {}, spill = true) { true }; fail() } catch (e: ModelPool.NoAnswer) { assertTrue("${e.message}", "daily cap" in e.message!!) }
        }
        assertEquals(2, calls); assertTrue("${testScheduler.currentTime}", testScheduler.currentTime < 60_000)
        // the next model down is still used
        val nim = AiEndpoint("n", AiProvider.NVIDIA_NIM, "N", "https://n", "k", "q")
        val both = ModelPool(listOf(freepi("a", "b"), nim), clock = { testScheduler.currentTime }) { e, _, _ -> if (e.provider == AiProvider.FREEPI) throw AiException("HTTP 429: daily cap") else "ok" }
        assertEquals("q", both.ask(msgs, 10, {}, spill = true) { true }.model)
    }

    @Test fun restsEndWhenTheyShould() {
        val noon = 1_798_200_000_000L.let { it - Math.floorMod(it, 86_400_000L) + 43_200_000L }
        assertEquals(43_260_000L, KeyRing.verdict(AiException("HTTP 429: daily cap; resets at UTC midnight"), noon)!!.restMs)
        assertEquals(5_000L, KeyRing.verdict(AiException("HTTP 429: tokens per day", 5_000), noon)!!.restMs)
        assertEquals(null, KeyRing.verdict(AiException("HTTP 400: context too long"), noon))
        val ring = KeyRing(); val e = freepi("a", "b"); val (a, b) = e.perKey()
        ring.rest(a, 100, KeyRing.Why.DAY, "x"); assertEquals("b", ring.order(e, 0).first().apiKey)
        ring.hurry(a); assertTrue(ring.resting(a, 0) != null); assertEquals(null, ring.resting(a, 100)); assertEquals(null, ring.resting(b, 0))
        ring.wake(); assertEquals(null, ring.resting(a, 0))
    }

    /** Over a real connection: chat moves on to a key that works and stays off the others. */
    @Test fun chatMovesToAWorkingKey() = runBlocking {
        val seen = Collections.synchronizedList(ArrayList<String>())
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                while (!server.isClosed) runCatching {
                    server.accept().use { s ->
                        val r = s.getInputStream().bufferedReader(); var len = 0; var key = ""
                        while (true) { val h = r.readLine().orEmpty(); if (h.isEmpty()) break; if (h.startsWith("Authorization", true)) key = h.substringAfter("Bearer ").trim(); if (h.startsWith("Content-Length", true)) len = h.substringAfter(':').trim().toInt() }
                        repeat(len) { r.read() }
                        seen += key
                        val (code, body, extra) = when (key) {
                            "good" -> Triple("200 OK", """{"choices":[{"message":{"content":"hello"},"finish_reason":"stop"}]}""", "")
                            "slow" -> Triple("429 Too Many Requests", """{"error":{"message":"slow down"}}""", "Retry-After: 120\r\n")
                            else -> Triple("401 Unauthorized", """{"error":{"message":"bad key"}}""", "")
                        }
                        s.getOutputStream().write("HTTP/1.1 $code\r\nContent-Type: application/json\r\n${extra}Content-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()); s.getOutputStream().flush()
                    }
                }
            }
            val ep = AiEndpoint("x", AiProvider.CUSTOM, "X", "http://127.0.0.1:${server.localPort}/v1", model = "m").withKeys(listOf("slow", "bad", "good"))
            assertEquals(listOf(AiChunk.Text("hello")), AiClient.chat(ep, msgs, 0f).toList())
            assertEquals(listOf("slow", "bad", "good"), seen.toList())
            assertEquals("hello", AiClient.complete(ep, msgs)); assertEquals("good", seen.last()); assertEquals(4, seen.size)
            val left = KeyRing.shared.resting(ep.perKey()[0], System.currentTimeMillis())!!.until - System.currentTimeMillis()
            assertTrue("$left", left in 100_000..120_000)
            val e = runCatching { AiClient.complete(ep.withKeys(listOf("bad", "worse")), msgs) }.exceptionOrNull()
            assertTrue("$e", "None of the 2 keys" in e!!.message!!)
        }
    }
}

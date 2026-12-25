package com.storyanalyser.data.ai

/**
 * What is known about each API key: how busy it is, and until when it rests. Several keys of one
 * service share the work: each request takes the key with the least under way, then the one used
 * longest ago; a key that is turned away rests while the others go on. Kept in memory only, and
 * shared by chat, story reading and scenes ([shared]).
 */
class KeyRing {
    enum class Why {
        /** Asked too fast, or the server is full: over in seconds. */ BUSY,
        /** The day's requests are used up. */ DAY,
        /** The key, or its access to the model, isn't accepted. */ REFUSED,
    }

    class Rest(val until: Long, val why: Why, val message: String)
    /** Why a request failed, when that says something about the key. [whole]: for every model, not only the one asked. */
    class Verdict(val why: Why, val restMs: Long?, val whole: Boolean = false)
    class Status(val sent: Int, val rest: Rest?)

    private class Key {
        var sent = 0; var active = 0; var last = 0L; var nextAt = 0L; var whole: Rest? = null
        val rests = HashMap<String, Rest>(); val strikes = HashMap<String, Int>(); val busy = HashMap<String, Int>()
    }

    private val keys = HashMap<String, Key>()
    private var turn = 0L
    private fun key(e: AiEndpoint) = keys.getOrPut(e.baseUrl.trim().trimEnd('/') + "|" + e.apiKey.trim()) { Key() }

    /** The rest that keeps [e]'s key from its model at [now], if any. */
    @Synchronized fun resting(e: AiEndpoint, now: Long): Rest? = key(e).let { k -> listOfNotNull(k.whole, k.rests[e.model]).filter { it.until > now }.maxByOrNull { it.until } }
    @Synchronized fun active(e: AiEndpoint): Int = key(e).busy[e.model] ?: 0
    @Synchronized fun nextAt(e: AiEndpoint): Long = key(e).nextAt

    /** The least busy key first, of those the one used longest ago. */
    @Synchronized fun <T> best(list: List<T>, of: (T) -> AiEndpoint): T? = list.minWithOrNull(compareBy({ key(of(it)).active }, { key(of(it)).last }))

    @Synchronized fun begin(e: AiEndpoint, now: Long, gapMs: Long = 0) {
        val k = key(e); k.active++; k.busy.merge(e.model, 1, Int::plus); k.sent++; k.last = ++turn; k.nextAt = now + gapMs
    }
    @Synchronized fun end(e: AiEndpoint) { val k = key(e); k.active--; k.busy.merge(e.model, -1, Int::plus) }
    @Synchronized fun worked(e: AiEndpoint) { val k = key(e); k.strikes.remove(e.model); k.rests.remove(e.model); k.whole = null }

    @Synchronized fun rest(e: AiEndpoint, until: Long, why: Why, message: String, whole: Boolean = false) {
        val r = Rest(until, why, message); if (whole) key(e).whole = r else key(e).rests[e.model] = r
    }
    /** How often [e] was turned away in a row, this time included. */
    @Synchronized fun strike(e: AiEndpoint): Int = key(e).strikes.merge(e.model, 1, Int::plus)!!
    /** Ends a short rest; a used up or refused key stays out. */
    @Synchronized fun hurry(e: AiEndpoint) { val k = key(e); if (k.rests[e.model]?.why == Why.BUSY) k.rests.remove(e.model) }

    /** Every key may be tried again: the user starts something, and may have topped up or fixed a key meanwhile. */
    @Synchronized fun wake() = keys.values.forEach { it.whole = null; it.rests.clear(); it.strikes.clear() }

    @Synchronized fun status(e: AiEndpoint, now: Long): Status = key(e).let { k -> Status(k.sent, (k.rests.values + listOfNotNull(k.whole)).filter { it.until > now }.maxByOrNull { it.until }) }

    /** [ep] once per key, in the order to try them: ready ones first, then the one whose rest ends soonest. */
    @Synchronized fun order(ep: AiEndpoint, now: Long): List<AiEndpoint> =
        ep.perKey().sortedWith(compareBy({ resting(it, now)?.until ?: 0L }, { key(it).active }, { key(it).last }))

    companion object {
        val shared = KeyRing()
        private const val HOUR = 60 * 60_000L

        fun verdict(e: Throwable, now: Long): Verdict? {
            val low = e.message.orEmpty().lowercase()
            val after = (e as? AiException)?.retryAfterMs
            return when {
                "per-day" in low || "per day" in low || "daily" in low -> Verdict(Why.DAY, after ?: if ("midnight" in low && "utc" in low) toMidnightUtc(now) else HOUR)
                "http 429" in low || "rate" in low && "limit" in low || "overloaded" in low || "http 503" in low || "http 502" in low || "capacity" in low -> Verdict(Why.BUSY, after)
                "http 401" in low || "api key not valid" in low || "invalid api key" in low || "incorrect api key" in low -> Verdict(Why.REFUSED, HOUR, whole = true)
                "http 403" in low || "http 404" in low || "http 402" in low -> Verdict(Why.REFUSED, HOUR)
                else -> null
            }
        }

        /** Until a minute after the next midnight UTC. */
        fun toMidnightUtc(now: Long): Long { val day = 24 * HOUR; return day - Math.floorMod(now, day) + 60_000L }
    }
}

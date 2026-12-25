package com.storyanalyser.data.reading

import com.storyanalyser.data.ai.AiClient
import com.storyanalyser.data.ai.AiConfig
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.data.ai.ChatMessage
import com.storyanalyser.data.ai.KeyRing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withTimeout

/**
 * The models that read a story, best first. A request goes to the first one that isn't busy; when
 * the free servers turn it away it is tried again for a while, then handed to the next model down,
 * and the request after that starts from the top again. A service with several keys shares the
 * requests out over them ([KeyRing]); it only counts as busy when all its keys are.
 */
class ModelPool(val readers: List<AiEndpoint>, private val clock: () -> Long = System::currentTimeMillis, private val sleep: suspend (Long) -> Unit = { delay(it) }, private val paced: Boolean = true, private val ring: KeyRing = KeyRing(), private val call: suspend (AiEndpoint, List<ChatMessage>, Int) -> String = ::ask) {
    class Answer(val text: String, val model: String)
    /** No model gave a usable answer. [refused]: at least one answered, but not with what was asked. */
    /** [usedUp]: no key can be used for a long while, so there was nothing to wait for. */
    class NoAnswer(message: String, val refused: Boolean, val usedUp: Boolean = false) : Exception(message)

    /** A model with one of its service's keys. */
    private inner class Lane(val reader: AiEndpoint, val e: AiEndpoint, val n: Int, val of: Int) {
        val id = id(reader) + "|" + e.apiKey
        val name get() = short(e.model) + if (of > 1) " key $n" else ""
        fun openAt(now: Long) = ring.resting(e, now)?.until ?: 0L
        fun free(now: Long) = openAt(now) <= now && ring.nextAt(e) <= now && ring.active(e) < slots(e)
    }
    private val lanes: Map<String, List<Lane>> = readers.associate { r -> val all = r.perKey(); id(r) to all.mapIndexed { i, e -> Lane(r, e, i + 1, all.size) } }
    private fun lanes(r: AiEndpoint, t: Try) = lanes.getValue(id(r)).filter { it.id !in t.dead }

    /** The pause between requests with one key: free accounts are limited to so many a minute, refused ones included. */
    private fun gap(p: AiProvider) = if (!paced) 0L else when (p) { AiProvider.OPENROUTER -> 3_200L; AiProvider.NVIDIA_NIM -> 1_600L; AiProvider.FREEPI -> 300L; else -> 0L }
    private fun id(e: AiEndpoint) = e.baseUrl + "|" + e.model

    /** How many requests a model gets at once with one key. */
    private fun slots(e: AiEndpoint) = when (e.provider) {
        AiProvider.FREEPI -> 8
        AiProvider.OPENROUTER -> 6
        AiProvider.NVIDIA_NIM -> 5
        AiProvider.LM_STUDIO, AiProvider.OLLAMA, AiProvider.CUSTOM, AiProvider.DEEPSEEK_WEB -> 1
        else -> 3
    }
    /** Requests worth having under way together. */
    val width: Int get() = readers.sumOf { slots(it) * lanes.getValue(id(it)).size }.coerceIn(1, if (lanes.values.any { it.size > 1 }) 24 else 14)

    private sealed interface Got { class Ok(val answer: Answer) : Got; object Busy : Got; object Bad : Got }

    /** What one question went through. */
    private class Try {
        val bad = HashMap<String, Int>(); @Volatile var refused = false
        /** Keys out for good: no access, or the day's requests are used up. */
        val dead = HashSet<String>()
        var again = 0
        private val errors = java.util.Collections.synchronizedMap(LinkedHashMap<String, String>())
        var error: String
            get() = synchronized(errors) { errors.values.joinToString(" · ") }.ifEmpty { "No model is connected" }
            set(v) { errors[v.substringBefore(':').substringBefore(' ')] = v }
    }

    /**
     * [usable] says whether an answer can be used (a refusal or half an answer can't): then another
     * model gets the question. [prefer] starts from another model than the first when there is one.
     * With [spill] any model with room takes it, best first, so many questions can be answered side
     * by side, and one that takes too long is asked elsewhere too; without it the second service is
     * only used when the first has been busy for a while.
     */
    suspend fun ask(messages: List<ChatMessage>, maxTokens: Int, status: (String) -> Unit, prefer: Int = 0, spill: Boolean = false, usable: (String) -> Boolean): Answer {
        readers.firstOrNull { it.deepSeekWeb }?.let { web ->
            status("Waiting for DeepSeek Web")
            val answer = call(web, messages, maxTokens)
            if (!usable(answer)) throw NoAnswer("Unexpected DeepSeek reply. Check Saved replies.", false)
            return Answer(answer, web.model)
        }
        val order = readers.drop(prefer) + readers.take(prefer)
        val t = Try()
        val began = clock()
        while (true) {
            val left = synchronized(ring) { order.filter { (t.bad[id(it)] ?: 0) < MAX_BAD && lanes(it, t).isNotEmpty() } }
            if (left.isEmpty()) throw NoAnswer(t.error, t.refused)
            // the others have been busy for a while: a model that failed before is worth another try
            if (spill && left.size < order.size && t.again < 3 && clock() - began > SECOND_CHANCE_MS * (t.again + 1)) {
                t.again++
                synchronized(ring) { for (r in order) { val l = lanes(r, t); if (l.isNotEmpty()) t.bad.remove(id(r)); l.forEach { if (ring.active(it.e) == 0) ring.hurry(it.e) } } }
                continue
            }
            val pick = take(left, began, spill, null, t)
            if (pick == null) {
                val now = clock()
                if (now - began > if (spill) GIVE_UP_MS / 3 else GIVE_UP_MS) throw NoAnswer("Every model is busy: ${t.error}", t.refused)
                val main = left.first().provider
                val open = left.associateWith { r -> lanes(r, t).minOf { it.openAt(now) } }
                // used up or refused for long: waiting here wouldn't help (a model that only stumbled gets its other try first)
                if (open.values.min() - now > GIVE_UP_MS && !(spill && t.again < 3 && order.any { it !in left && lanes(it, t).any { l -> l.openAt(now) - now <= GIVE_UP_MS } })) {
                    val n = left.sumOf { lanes.getValue(id(it)).size }
                    val said = left.firstNotNullOfOrNull { r -> lanes(r, t).firstNotNullOfOrNull { ring.resting(it.e, now)?.message } }.orEmpty()
                    throw NoAnswer((if (n > 1) "None of the $n keys can be used now. " else "") + said, t.refused, usedUp = true)
                }
                val next = left.minOf { maxOf(open.getValue(it), if (spill || it.provider == main) 0 else began + PATIENCE_MS) }
                val wait = (next - now).coerceIn(700, 30_000)
                status(if (spill) "Waiting for a free model" else "The free models are busy · trying again in ${(wait + 999) / 1000} s")
                sleep(wait)
                continue
            }
            status("Asking ${short(pick.e.model)}" + if (pick.of > 1) " · key ${pick.n} of ${pick.of}" else "")
            val got = if (!spill) attempt(pick, messages, maxTokens, t, usable) else race(pick, left, began, messages, maxTokens, t, usable)
            if (got is Got.Ok) return got.answer
        }
    }

    /** The first model of [left] with room that isn't resting, with its least busy key; its place is taken. */
    private fun take(left: List<AiEndpoint>, began: Long, spill: Boolean, not: Lane?, t: Try): Lane? = synchronized(ring) take@{
        val now = clock()
        val main = left.first().provider
        // a service that answers in seconds is worth waiting for: its places come free sooner than a slow one answers
        val quick = left.first().takeIf { not == null && it.provider == AiProvider.FREEPI }?.let { r -> lanes(r, t).filter { it.openAt(now) <= now } }.orEmpty()
        if (quick.isNotEmpty() && quick.none { it.free(now) }) return@take null
        left.firstNotNullOfOrNull { r ->
            if (spill || r.provider == main || now - began >= PATIENCE_MS || left.none { o -> o.provider == main && lanes(o, t).any { it.openAt(now) - now < PATIENCE_MS } })
                ring.best(lanes(r, t).filter { it.id != not?.id && it.free(now) }) { it.e }
            else null
        }?.also { ring.begin(it.e, now, gap(it.e.provider)) }
    }

    /**
     * Asks [first]. When it takes long and another model has room, that one gets the question too;
     * the first usable answer wins and the other request is closed.
     */
    private suspend fun race(first: Lane, left: List<AiEndpoint>, began: Long, messages: List<ChatMessage>, maxTokens: Int, t: Try, usable: (String) -> Boolean): Got = coroutineScope {
        val runs = ArrayList<Pair<Lane, Deferred<Got>>>()
        fun start(e: Lane) { runs += e to async { attempt(e, messages, maxTokens, t, usable) } }
        start(first)
        var patience = HEDGE_MS
        while (true) {
            val got = withTimeoutOrNull(patience) { select<Pair<Lane, Got>> { runs.toList().forEach { (e, d) -> d.onAwait { e to it } } } }
            if (got != null) {
                runs.removeAll { it.first == got.first }
                if (got.second is Got.Ok) { runs.forEach { it.second.cancel() }; return@coroutineScope got.second }
                if (runs.isEmpty()) return@coroutineScope got.second
                continue // the other one is still at it
            }
            patience = 1_500
            if (runs.size < 2) synchronized(ring) { left.filter { (t.bad[id(it)] ?: 0) < MAX_BAD && lanes(it, t).isNotEmpty() } }.takeIf { it.isNotEmpty() }?.let { take(it, began, true, runs.single().first, t) }?.let { start(it) }
        }
        @Suppress("UNREACHABLE_CODE") Got.Bad
    }

    private suspend fun attempt(lane: Lane, messages: List<ChatMessage>, maxTokens: Int, t: Try, usable: (String) -> Boolean): Got {
        val e = lane.e
        fun bad() = synchronized(ring) { t.bad.merge(id(lane.reader), 1, Int::plus); Unit }
        fun rest(ms: Long, why: KeyRing.Why, m: String, whole: Boolean = false) = ring.rest(e, clock() + ms, why, "${short(e.model)}: ${m.take(160)}", whole)
        try {
            val text = call(e, messages, maxTokens)
            ring.worked(e)
            if (usable(text)) return Got.Ok(Answer(text, e.model))
            t.refused = true; bad()
            note(lane, "Didn't answer in the form asked for", "The answer began: " + text.trim().take(300))
            t.error = "${short(e.model)} didn't answer in the form asked for"
            return Got.Bad
        } catch (x: TimeoutCancellationException) {
            bad(); rest(60_000, KeyRing.Why.BUSY, "took too long")
            note(lane, "Took too long to answer", null)
            t.error = "${short(e.model)} took too long"
            return Got.Bad
        } catch (x: CancellationException) { throw x } catch (x: Exception) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive() // closed because another model was quicker
            val m = x.message.orEmpty()
            note(lane, m.take(300).ifEmpty { x.javaClass.simpleName }, null)
            t.error = "${lane.name}: ${m.take(160)}"
            val v = KeyRing.verdict(x, clock())
            return when (v?.why) {
                null -> { bad(); rest(10_000, KeyRing.Why.BUSY, m); Got.Bad }
                // openings are short: look often, one question at a time
                KeyRing.Why.BUSY -> { rest(maxOf(if (ring.strike(e) <= 40) 6_000 else 25_000, v.restMs ?: 0), v.why, m); Got.Busy }
                else -> {
                    rest(v.restMs ?: 3_600_000, v.why, m, v.whole)
                    synchronized(ring) { t.dead += lane.id }
                    if (lanes(lane.reader, t).isEmpty()) Got.Bad else Got.Busy // another key takes over
                }
            }
        } finally { ring.end(e) }
    }

    /** Models are swapped when one fails; the log keeps which and why. */
    private fun note(l: Lane, reason: String, detail: String?) = com.storyanalyser.core.io.Problems.report("AI model", "${l.e.provider.name} ${l.e.model}" + if (l.of > 1) " key ${l.n}" else "", com.storyanalyser.core.io.Problems.Kind.NOTE, reason, detail = detail)

    companion object {
        private const val MAX_BAD = 2
        /** How long the preferred server may be busy before the fallback is used. */
        const val PATIENCE_MS = 100_000L
        private const val SECOND_CHANCE_MS = 30_000L
        private const val GIVE_UP_MS = 15 * 60_000L
        /** A question still unanswered after this is asked elsewhere as well. */
        private const val HEDGE_MS = 70_000L

        fun short(model: String) = model.substringAfterLast('/')

        /** Free models that read long stories well, in the order to try them. */
        val DEFAULTS = listOf(
            AiProvider.FREEPI to "deepseek-v4.1-flash",
            AiProvider.OPENROUTER to "particle-ai/particle-1:free",
            AiProvider.OPENROUTER to "z-ai/glm-5.3:free",
            AiProvider.NVIDIA_NIM to "qwen/qwen4-35b-a3b",
        )

        /**
         * The models to read with: the user's list ([custom]: "OPENROUTER vendor/model" per line) or
         * the defaults, for the services that are connected; with none of those, the active model.
         */
        fun of(cfg: AiConfig, custom: String = ""): ModelPool {
            val active = cfg.active
            if (active?.deepSeekWeb == true) return ModelPool(listOfNotNull(active.takeIf { it.configured }))
            val want = parse(custom).ifEmpty { DEFAULTS }.filterNot { it.first == AiProvider.DEEPSEEK_WEB }
            val list = want.mapNotNull { (p, m) ->
                val all = cfg.endpoints.filter { it.provider == p && (!p.needsKey || it.keys.isNotEmpty()) }
                // a service connected more than once: the keys of all its connections are used
                all.firstOrNull()?.let { f -> f.withKeys(all.filter { it.baseUrl.trimEnd('/') == f.baseUrl.trimEnd('/') }.flatMap { it.keys }.distinct()).copy(model = m, reasoning = "low") }
            }
            return ModelPool(list.ifEmpty { listOfNotNull(cfg.active?.takeIf { it.model.isNotBlank() }) }, ring = KeyRing.shared)
        }

        fun parse(custom: String): List<Pair<AiProvider, String>> = custom.lines().mapNotNull { l ->
            val t = l.trim(); val sp = t.indexOf(' ')
            if (sp <= 0) null else AiProvider.entries.firstOrNull { it.name.equals(t.substring(0, sp), true) }?.let { it to t.substring(sp + 1).trim() }?.takeIf { it.second.isNotEmpty() }
        }

        fun format(list: List<Pair<AiProvider, String>>): String = list.joinToString("\n") { "${it.first.name} ${it.second}" }

        private suspend fun ask(e: AiEndpoint, m: List<ChatMessage>, maxTokens: Int): String =
            if (e.deepSeekWeb) AiClient.complete(e,m) else withTimeout(9 * 60_000L) { AiClient.complete(e, m, temperature = 0.2f, maxTokens = maxTokens, idleTimeoutMs = 240_000) }
    }
}

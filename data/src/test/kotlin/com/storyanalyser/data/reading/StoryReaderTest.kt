package com.storyanalyser.data.reading

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.ai.AiConfig
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiException
import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.data.ai.ChatMessage
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoryReaderTest {
    private val or = AiEndpoint("o", AiProvider.OPENROUTER, "OR", "https://or", "k")
    private val nim = AiEndpoint("n", AiProvider.NVIDIA_NIM, "NIM", "https://nim", "k")

    private fun game(root: File) = File(root, "game/script.rpy").apply { parentFile!!.mkdirs() }.writeText(
        """
        define m = Character("Mia")
        define c = Character("Candy")
        define p = Character("Matt")
        label start:
            m "Candy took me in when I was five."
            c "Good morning, sweetie."
            p "Thanks, mom... just kidding, Candy."
            menu:
                "Hug her":
                    c "Aww."
                "Leave":
                    "You leave."
            m "I love you, Matt."
            return
        """.trimIndent() + "\n",
    )

    private class World(val db: StoryDatabase, val ir: IrStore, val scanner: GameScanner, val repo: GameRepository, val id: Long)

    private fun world(): World = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val root = kotlin.io.path.createTempDirectory("read").toFile()
        game(root)
        val db = StoryDatabase.create(ctx, name = null)
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser())), ir, File(root, "tmp")) { DirectoryFileSystem(File(it.uri)) }
        World(db, ir, scanner, GameRepository(db, ir), scanner.scan(GameSource(root.path, "path", "T")) {}.gameId)
    }

    private fun seq(w: World, text: String) = runBlocking { w.repo.searchStory(w.id, text).second.first().seq }

    @Test
    fun readsEverythingChecksItAndFillsTheTree() = runBlocking {
        val w = world()
        // the word "mom" in a joke makes no relationship: nothing is there before the story is read
        assertTrue(w.repo.allRelationships(w.id).isEmpty())
        val took = seq(w, "took me in"); val love = seq(w, "I love you"); val joke = seq(w, "just kidding")
        val asked = ArrayList<String>()
        // two models on your own computer: read one part after the other
        val pool = ModelPool(listOf(or.copy(provider = AiProvider.LM_STUDIO, model = "a:free"), or.copy(provider = AiProvider.LM_STUDIO, model = "b:free"))) { e, msgs, _ ->
            val q = msgs.last().content; asked += e.model + "|" + q
            when {
                "For each R number decide" in q -> """{"checks":[{"id":"R1","verdict":"yes"},{"id":"R2","verdict":"fix","a_is":"love interest","b_is":"love interest","kind":"romance","state":"one-sided"},{"id":"R3","verdict":"no","because":"a joke"}]}"""
                "Write the summary of the whole story" in q -> """{"overview":"${"Mia grew up with Candy and loves Matt. ".repeat(4)}","people":[{"name":"Mia","who":"Candy's foster daughter"}]}"""
                else -> """<think>hm</think>```json
                    {"title":"Home","summary":"Mia, whom Candy took in as a child, tells Matt that she loves him after a morning at home.",
                     "events":[{"line":$love,"text":"Mia confesses"},{"line":999999,"text":"invented"}],
                     "people":[{"name":"Mia","facts":[{"text":"Taken in by Candy at five","line":$took}]},{"name":"???","facts":[{"text":"x","line":$took}]},{"name":"Mia's real mother","facts":[{"text":"never seen","line":$took}]}],
                     "relationships":[
                       {"a":"Candy","b":"Mia","a_is":"foster mother","b_is":"foster daughter","kind":"family","state":"","why":"She took her in","lines":[$took]},
                       {"a":"Mia","b":"Matt","a_is":"in love","b_is":"loved","kind":"romance","state":"one-sided","why":"She says so","lines":[$love]},
                       {"a":"Candy","b":"Matt","a_is":"mother","b_is":"son","kind":"family","state":"","why":"He says mom","lines":[$joke]},
                       {"a":"Mia","b":"Candy","a_is":"enemy","b_is":"enemy","kind":"rival","state":"","why":"no line","lines":[424242]}]}
                    ```"""
            }
        }
        val seen = ArrayList<StoryNotes.Stage>()
        val n = StoryReader(w.db, w.ir, pool, 400_000).run(w.id, {}) { w.scanner.applyStoryNotes(w.id); seen += it.stage }
        val prompt = asked.first()
        // every line goes to the model, the choice and its options too, with who the player is
        for (t in listOf("Candy: Good morning, sweetie.", "[option] Hug her", "[option] Leave", "You leave.", "[end of choice]", "Mia: I love you, Matt.")) assertTrue(t, t in prompt)
        assertTrue(n.complete); assertEquals(StoryNotes.Stage.DONE, seen.last())
        assertEquals(listOf("Mia confesses"), n.events.map { it.text })
        assertEquals(setOf("m", "~Mia's real mother"), n.people.keys)
        // the second reading was done by the other model
        assertTrue(asked.first { "For each R number decide" in it }.startsWith("b:free|"))
        val rows = w.repo.allRelationships(w.id)
        assertEquals(setOf("c Foster mother m", "p Love interest m"), rows.map { "${it.fromKey} ${it.label} ${it.toKey}" }.toSet())
        val ev = StoryNotes.evidence(rows.first { it.fromKey == "c" }.evidence)
        assertEquals("checked", ev.checked); assertEquals("She took her in", ev.why)
        assertEquals(listOf(took to "Mia: Candy took me in when I was five."), ev.lines)
        assertTrue(n.dropped.single().contains("a joke"))
        // your own relationship wins, and analysing again keeps the notes
        w.repo.saveRelationship(RelationshipEntity(0, w.id, "c", "m", "Aunt", "family", isAuto = false))
        w.scanner.applyStoryNotes(w.id)
        assertEquals(setOf("Aunt", "Love interest"), w.repo.allRelationships(w.id).map { it.label }.toSet())
        assertNotNull(w.repo.storyNotes(w.id))
        // what was read goes into the AI chat
        val ctx = com.storyanalyser.data.ai.StoryContext(w.repo, w.db.storyDao()).build(w.db.scanDao().game(w.id)!!, "Who is Mia?", emptyList(), 24_000)
        assertTrue("Taken in by Candy at five" in ctx.text && "Mia grew up with Candy" in ctx.text)
    }

    @Test
    fun stoppedReadingGoesOnAndUnreadablePartsAreShown() = runBlocking {
        val w = world()
        // nobody answers usefully: the part is marked, not made up
        val refuses = ModelPool(listOf(or.copy(model = "a"), nim.copy(model = "b")), sleep = {}) { _, _, _ -> "I can't help with that." }
        runCatching { StoryReader(w.db, w.ir, refuses).run(w.id, {}) {} }
        val n = w.repo.storyNotes(w.id)!!
        assertEquals(listOf("unread"), n.parts.map { it.status })
        assertTrue(n.links.isEmpty() && n.overview.isEmpty())
        // later a model does
        val ok = ModelPool(listOf(or.copy(model = "a"))) { _, m, _ -> if ("Write the summary" in m.last().content) """{"overview":"${"x".repeat(90)}"}""" else """{"title":"T","summary":"${"A long enough summary of the part. ".repeat(2)}"}""" }
        assertTrue(StoryReader(w.db, w.ir, ok).run(w.id, {}) {}.complete)
    }

    @Test
    fun partsCoverTheWholeStoryInOrder() {
        val w = world()
        val r = StoryReader(w.db, w.ir, ModelPool(listOf(or)))
        val lines = (0 until 9000).map { StoryReader.Line(it.toLong(), if (it % 97 == 0) "=== scene $it" else "$it Mia: some words to fill the line up", it % 97 == 0) }
        val parts = r.split(lines)
        assertEquals(lines.indices.toList(), parts.flatMap { it.toList() })
        assertTrue(parts.size > 3)
        assertTrue(parts.drop(1).all { lines[it.first].scene })
        assertTrue(parts.all { p -> p.sumOf { lines[it].text.length + 1 } in 5_000..60_000 })
    }

    @Test
    fun aRomanceKeepsTheFriendship() {
        val cast = Cast(listOf("a" to "Ann", "b" to "Bob"))
        val n = StoryNotes().apply { parts += StoryNotes.Part(0, 0, 9); parts += StoryNotes.Part(1, 10, 19) }
        val sum = "Something happens that is long enough to count."
        fun take(i: Int, json: String) = assertTrue(ReaderPrompts.takePart(n, n.parts[i], ReaderPrompts.json("""{"summary":"$sum",$json}""")!!, cast) { true })
        take(0, """"relationships":[{"a":"Ann","b":"Bob","a_is":"best friend","b_is":"best friend","kind":"friend","lines":[1]}]""")
        take(1, """"changed":[{"id":"R1","a_is":"girlfriend","b_is":"boyfriend","kind":"romance","lines":["#12"]}]""")
        assertEquals(listOf("Best friend/friend", "Girlfriend/romance"), n.links.map { "${it.aIs}/${it.kind}" })
        // the answer lists them the other way round: each keeps their own side
        take(1, """"changed":[{"id":"R2","a":"Bob","b":"Ann","a_is":"husband","b_is":"wife","kind":"romance","lines":[14]}]""")
        assertEquals("Wife/Husband", n.links[1].let { "${it.aIs}/${it.bIs}" }); n.links[1].history.clear(); n.links[1].aIs = "Girlfriend"
        take(1, """"changed":[{"id":"R2","a_is":"ex-girlfriend","b_is":"ex-boyfriend","kind":"romance","state":"past","lines":[15]}]""")
        assertEquals("Ex-girlfriend", n.links[1].aIs); assertEquals(listOf("Part 2: Girlfriend → Ex-girlfriend (past)"), n.links[1].history)
        val back = StoryNotes.fromJson(n.toJson())!!
        assertEquals(n.toJson(), back.toJson())
    }

    @Test
    fun busyModelsAreWaitedForThenTheOtherServiceTakesOver() = runBlocking {
        var now = 0L
        val calls = ArrayList<String>()
        val pool = ModelPool(listOf(or.copy(model = "p:free"), or.copy(model = "g:free"), nim.copy(model = "q")), clock = { now }, sleep = { now += it }) { e, _, _ ->
            calls += e.model; now += 500
            if (e.provider == AiProvider.OPENROUTER && now < 200_000) throw AiException("HTTP 429: p is temporarily rate-limited upstream") else "ok ${e.model}"
        }
        val msgs = listOf(ChatMessage("user", "x"))
        assertEquals("q", pool.ask(msgs, 10, {}) { true }.model)
        assertTrue(now in ModelPool.PATIENCE_MS..200_000 && calls.count { it != "q" } >= 4)
        // back to the first choice once it answers again
        now = 400_000
        assertEquals("p:free", pool.ask(msgs, 10, {}) { true }.model)
        // a refusal goes to the next one
        assertEquals("g:free", pool.ask(msgs, 10, {}) { "g:free" in it }.model)
        try { pool.ask(msgs, 10, {}) { false }; fail() } catch (e: ModelPool.NoAnswer) { assertTrue(e.refused) }
    }

    @Test
    fun modelsComeFromTheConnectedServices() {
        val cfg = AiConfig(true, listOf(nim.copy(model = "mine"), or))
        assertEquals(listOf("particle-ai/particle-1:free", "z-ai/glm-5.3:free", "qwen/qwen4-35b-a3b"), ModelPool.of(cfg).readers.map { it.model })
        assertEquals(listOf("a/b"), ModelPool.of(cfg, "nvidia_nim a/b\n").readers.map { it.model })
        val groq = AiEndpoint("g", AiProvider.GROQ, "G", "https://g", "k", "m1")
        assertEquals(listOf("m1"), ModelPool.of(AiConfig(true, listOf(groq))).readers.map { it.model })
        // out of the box every model on OpenRouter is a free one
        assertFalse(ModelPool.DEFAULTS.any { it.first == AiProvider.OPENROUTER && !it.second.endsWith(":free") })
    }

    @Test
    fun partsAreReadSideBySideThenJoined() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val root = kotlin.io.path.createTempDirectory("fast").toFile()
        val body = StringBuilder("define m = Character(\"Mia\")\ndefine p = Character(\"Matt\")\ndefine c = Character(\"Candy\")\nlabel start:\n")
        for (k in 0 until 6) { body.append("    jump s$k\nlabel s$k:\n"); for (i in 0 until 700) body.append("    m \"Scene $k line $i, with enough words in it to make a part of the story long.\"\n    p \"Yes, $k $i.\"\n") }
        File(root, "game/script.rpy").apply { parentFile!!.mkdirs() }.writeText(body.toString() + "    c \"Hi.\"\n    return\n")
        val db = StoryDatabase.create(ctx, name = null); val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser())), ir, File(root, "tmp")) { DirectoryFileSystem(File(it.uri)) }
        val id = scanner.scan(GameSource(root.path, "path", "T")) {}.gameId
        val now = java.util.concurrent.atomic.AtomicInteger(); val most = java.util.concurrent.atomic.AtomicInteger()
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val lineNo = Regex("(?m)^(\\d+) Mia:")
        var refuse = 3; var settled = 0
        val pool = ModelPool(listOf(or.copy(model = "a:free"), or.copy(model = "b:free"), nim.copy(model = "q")), paced = false) { _, msgs, _ ->
            val q = msgs.last().content; asked += q
            most.accumulateAndGet(now.incrementAndGet(), ::maxOf); kotlinx.coroutines.delay(60); now.decrementAndGet()
            when {
                "For every pair decide" in q -> {
                    settled++
                    val refs = Regex("(?m)^(\\d+\\.1):").findAll(q).map { it.groupValues[1] }.toList()
                    assertTrue("Part 1 (t):" in q && "Lines:" in q && refs.size >= 6)
                    // first it sees nothing, which several parts contradict: it is asked again, and answers with an extra tie to someone else
                    if (settled == 1) """{"pairs":[{"id":"P1","ties":[],"because":"nothing"}]}"""
                    else """{"pairs":[{"id":"P1","ties":[{"who":{"Matt":"boyfriend","Mia":"Matt's girlfriend"},"kind":"romance","why":"grew over time","from":[${refs.joinToString(",") { "\"$it\"" }}]},{"who":{"Matt":"son","Candy":"mother"},"kind":"family","why":"made up","from":["1.1"]}]}]}"""
                }
                "For each R number decide" in q -> """{"checks":[${Regex("### R(\\d+)").findAll(q).joinToString(",") { "{\"id\":\"R${it.groupValues[1]}\",\"verdict\":\"yes\"}" }}]}"""
                "Write the summary of the whole story" in q -> """{"overview":"${"All of it. ".repeat(12)}","people":[]}"""
                "add nothing to an earlier one" in q -> """{"drop":[2]}"""
                "part 2 of" in q && refuse-- > 0 -> "I'd rather not."
                else -> {
                    val own = q.substringAfter("YOUR PART."); val l = lineNo.find(own)!!.groupValues[1]
                    """{"title":"t","summary":"Mia and Matt talk for a long while about the scene.","events":[{"line":$l,"text":"talk $l"}],"people":[{"name":"Mia","facts":[{"text":"Talks a lot in $l","line":$l}]}],
                       "relationships":[{"a":"Mia","b":"Matt","a_is":"friend","b_is":"friend","kind":"romance","why":"w","lines":[$l]},{"a":"Mia","b":"Matt","a_is":"rival","b_is":"rival","kind":"rival","why":"w","lines":[$l]}]}"""
                }
            }
        }
        val n = StoryReader(db, ir, pool).run(id, {}) {}
        assertTrue(n.complete && n.sideBySide)
        assertTrue("${n.parts.size}", n.parts.size >= 6)
        assertEquals(n.parts.size, n.parts.count { it.status == "read" })
        assertTrue("at once: ${most.get()}", most.get() >= 5)
        // every line is in exactly one reader's part, and each part knows how the one before ended
        val own = asked.filter { "YOUR PART." in it }.map { it.substringAfter("YOUR PART.") }.distinct()
        assertEquals(4200, own.sumOf { lineNo.findAll(it).count() })
        assertTrue(asked.filter { "YOUR PART." in it && "part 1 of" !in it }.all { "JUST BEFORE THIS PART" in it })
        // one tie from all the parts, with the lines each gave, seen as it stands at the end
        assertEquals(1, n.links.size)
        val l = n.links.single()
        assertEquals("Mia Girlfriend, Matt Boyfriend", if (l.a == "m") "Mia ${l.aIs}, Matt ${l.bIs}" else "Mia ${l.bIs}, Matt ${l.aIs}"); assertEquals(n.parts.size, l.lines.size)
        assertEquals(n.events.map { it.seq }.sorted(), n.events.map { it.seq })
        assertEquals(n.parts.size - 1, n.people.getValue("m").size)
        assertEquals(n.toJson(), StoryNotes.fromJson(n.toJson())!!.toJson())
    }

    @Test
    fun aSlowAnswerIsAskedForElsewhere() = runBlocking {
        val calls = java.util.Collections.synchronizedList(ArrayList<String>())
        kotlinx.coroutines.test.runTest {
            val pool = ModelPool(listOf(or.copy(model = "slow"), or.copy(model = "quick")), clock = { testScheduler.currentTime }) { e, _, _ -> calls += e.model; kotlinx.coroutines.delay(if (e.model == "slow") 500_000 else 5_000); e.model }
            assertEquals("quick", pool.ask(listOf(ChatMessage("user", "x")), 10, {}, spill = true) { true }.model)
            assertTrue(testScheduler.currentTime < 100_000)
        }
        assertEquals(listOf("slow", "quick"), calls)
    }

    /** The quick service stumbles twice on a part while everyone else is busy: it is asked again instead of waiting for them. */
    @Test
    fun aStumbleDoesNotShutTheQuickServiceOut() = runBlocking {
        kotlinx.coroutines.test.runTest {
            var n = 0
            val quick = AiEndpoint("f", AiProvider.FREEPI, "F", "https://f", "k", "ds")
            val pool = ModelPool(listOf(quick, or.copy(model = "a:free"), nim.copy(model = "q")), clock = { testScheduler.currentTime }) { e, _, _ ->
                kotlinx.coroutines.delay(1_000)
                if (e.provider != AiProvider.FREEPI) error("HTTP 429: busy") else if (++n <= 2) "half an ans" else "good"
            }
            assertEquals("ds", pool.ask(listOf(ChatMessage("user", "x")), 10, {}, spill = true) { it == "good" }.model)
            assertTrue("${testScheduler.currentTime}", testScheduler.currentTime < 60_000)
        }
    }

    @Test
    fun freepiIsKnownByItsAddress() {
        val o = AiEndpoint("x", AiProvider.CUSTOM, "Mine", "https://inference.freepi.ai", "k", "deepseek-v4.1-flash")
        val e = AiEndpoint.fromJson(o.toJson())
        assertEquals(AiProvider.FREEPI, e.provider); assertEquals("https://inference.freepi.ai/v1", e.baseUrl); assertEquals("k", e.apiKey)
        assertEquals(AiProvider.CUSTOM, AiEndpoint.fromJson(o.copy(baseUrl = "http://notfreepi.ai.example.com/v1").toJson()).provider)
        assertEquals(listOf("deepseek-v4.1-flash"), ModelPool.of(com.storyanalyser.data.ai.AiConfig(true, listOf(e))).readers.map { it.model })
    }

    @Test
    fun swappedSidesAndSentencesAreCaught() {
        val cast = Cast(listOf("r" to "Ruth", "p" to "Matt"))
        fun tie(ref: String, a: String, b: String, x: String, y: String) = StoryNotes.Tie(ref, a, b, x, y, "romance", "", "w", listOf(1))
        val pair = ReaderPrompts.Pair2("P1", "r", "p", listOf(tie("1.1", "r", "p", "Ex-girlfriend", "Ex-boyfriend"), tie("2.1", "p", "r", "Ex-boyfriend", "Ex-girlfriend")), "")
        fun settled(who: String): String {
            val n = StoryNotes()
            ReaderPrompts.takeSettled(n, ReaderPrompts.json("""{"pairs":[{"id":"P1","ties":[{"who":{$who},"kind":"romance","why":"w","from":["1.1"]}]}]}""")!!, listOf(pair), cast)
            return n.links.single().let { "${it.aIs}/${it.bIs}" }
        }
        assertEquals("Ex-girlfriend/Ex-boyfriend", settled(""""Matt":"ex-girlfriend","Ruth":"ex-boyfriend""""))
        assertEquals("Ex-girlfriend/Ex-boyfriend", settled(""""Matt":"ex-boyfriend","Ruth":"ex-girlfriend""""))
        assertEquals("Fiancée/Ex-boyfriend", settled(""""Matt":"the man she wants to marry again","Ruth":"fiancée""""))
    }
}

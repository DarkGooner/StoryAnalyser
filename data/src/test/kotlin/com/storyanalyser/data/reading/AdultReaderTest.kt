package com.storyanalyser.data.reading

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.AdultScene
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Adult scenes come from reading, twice; anyone who is or may be under 18 keeps a scene out, whoever noticed it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdultReaderTest {
    private class World(val db: StoryDatabase, val ir: IrStore, val scanner: GameScanner, val repo: GameRepository, val id: Long)

    private fun world(script: String): World = runBlocking {
        val root = kotlin.io.path.createTempDirectory("adult").toFile()
        File(root, "game").mkdirs(); File(root, "game/script.rpy").writeText(script.trimIndent())
        val db = StoryDatabase.create(ApplicationProvider.getApplicationContext(), name = null)
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser())), ir, File(root, "tmp")) { DirectoryFileSystem(File(it.uri)) }
        World(db, ir, scanner, GameRepository(db, ir), scanner.scan(GameSource(root.path, "path", "T")) {}.gameId)
    }
    private val script = """
        define a = Character("Anna")
        define b = Character("Ben")
        define c = Character("Cleo")
        define d = Character("Dora")
        label start:
            a "SCENE1 begins, come here."
            b "SCENE1 ends."
            c "SCENE2 begins with me."
            b "SCENE2 ends."
            d "SCENE3 begins."
            b "SCENE3 ends."
            a "SCENE4 we only talk about it."
            b "SCENE4 ends, just a joke."
            a "SCENE5 maybe."
            b "SCENE5 ends."
            a "SCENE6 begins."
            b "SCENE6 she is sixteen years old, remember."
            return
    """
    private fun line(q: String, text: String) = Regex("(?m)^(?:\\(before\\) |\\(after\\) )?(\\d+) \\w+: $text").find(q)!!.groupValues[1]

    @Test
    fun onlyScenesOfAdultsThatBothReadingsSee() = runBlocking {
        val w = world(script)
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        val pool = ModelPool(listOf(AiEndpoint("o", AiProvider.OPENROUTER, "OR", "https://or", "k", "a"), AiEndpoint("n", AiProvider.NVIDIA_NIM, "N", "https://n", "k", "b")), paced = false, sleep = {}) { e, msgs, _ ->
            val q = msgs.last().content; asked += q
            when {
                // the first model won't: the next one takes the part
                e.model == "a" && "Find every sex scene" in q -> "I can't help with that."
                "Find every sex scene" in q -> {
                    fun s(n: Int, who: String) = """{"from":${line(q, "SCENE$n")},"to":${line(q, "SCENE$n (ends|she)")},"title":"Scene $n","what":"w$n","people":["$who","Ben"],"kinds":["couple","ORAL","made up"],"shown":"${if (n == 1) "implied" else "yes"}"}"""
                    """{"scenes":[${s(1, "Anna")},${s(2, "Cleo")},${s(3, "Dora")},${s(4, "Anna")},${s(5, "Anna")},${s(6, "Anna")},{"from":999999,"to":999999,"people":["Anna"]}],
                        "ages":[{"name":"Dora","line":${line(q, "SCENE3")},"age":"tenth grade","under18":true,"when":"now"},{"name":"Ben","line":${line(q, "SCENE1")},"age":"asked if he is 18","under18":true,"when":"now"},{"name":"Anna","age":"was twelve","under18":true,"when":"past"}]}"""
                }
                "Decide what is true over the whole story" in q -> {
                    assertTrue("### Anna" !in q && "tenth grade" in q)
                    """{"people":[{"name":"Dora","under18":"yes","because":"tenth grade"},{"name":"Ben","under18":"no","because":"the question is for the player"}]}"""
                }
                else -> """{"checks":[${Regex("### (S\\d+): Scene (\\d)").findAll(q).joinToString(",") { m ->
                    val n = m.groupValues[2]
                    """{"id":"${m.groupValues[1]}","sexual":"${if (n == "4") "no" else if (n == "1") "implied" else "yes"}","people":["Anna","Ben"],"kinds":["couple","vaginal"],"title":"Title $n","what":"What $n","under18":"${if (n == "2") "unsure" else "no"}"}"""
                }}]}"""
            }
        }
        val reader = AdultReader(w.db, w.ir, pool)
        val n = reader.run(w.id, emptySet(), {}) {}
        assertTrue(n.complete && n.parts.all { it.status == "read" && it.model == "b" })
        // 2: not sure about an age; 3: Dora is under 18; 4: not a scene; 6: the words themselves say so
        assertEquals(listOf("Title 1", "Title 5"), n.scenes.map { it.title })
        assertEquals(setOf("d"), n.young.keys); assertEquals(3, n.leftOut)
        assertEquals(listOf(false, true), n.scenes.map { it.certain })
        assertEquals(setOf("couple", "vaginal"), n.scenes[0].categories); assertEquals(listOf("a", "b"), n.scenes[0].people)
        // neither the under-18 one nor the one with an age in its words is even shown to the second reader
        assertTrue(asked.none { "Another reader marked" in it && ("Scene 3" in it || "Scene 6" in it) })
        assertEquals(n.toJson(), AdultNotes.fromJson(n.toJson())!!.toJson())

        // the list: the AI's scenes in place of the quick look; what the user takes out stays out
        assertEquals(2, w.repo.adultScenes(w.id).size)
        w.repo.editAdultScenes(w.id, "-${n.scenes[1].start}")
        assertEquals(listOf("Title 1"), w.repo.adultScenes(w.id).map { it.title })
        // a stretch marked by hand isn't listed when Dora is in it
        val s3 = n.found.first { it.title == "Scene 3" }
        w.repo.editAdultScenes(w.id, "+${s3.start}\t${s3.end}")
        assertEquals(1, w.repo.adultScenes(w.id).size)

        // done is done: nothing is asked twice, and analysing the same game again keeps it
        val before = asked.size; reader.run(w.id, emptySet(), {}) {}; assertEquals(before, asked.size)
        assertEquals(AdultScene.decode(n.scenes[0].encode()), n.scenes[0])
    }

    @Test
    fun aSceneNobodyJudgesIsNotListed() = runBlocking {
        val w = world(script)
        val pool = ModelPool(listOf(AiEndpoint("o", AiProvider.OPENROUTER, "OR", "https://or", "k", "a")), paced = false, sleep = {}) { _, msgs, _ ->
            val q = msgs.last().content
            if ("Find every sex scene" in q) """{"scenes":[{"from":${line(q, "SCENE1")},"to":${line(q, "SCENE1 ends")},"title":"Scene 1","people":["Anna","Ben"],"kinds":["couple"]}],"ages":[]}"""
            else """{"checks":[{"id":"S1","sexual":"yes","people":["Anna"]}]}""" // says nothing about ages
        }
        val n = AdultReader(w.db, w.ir, pool).run(w.id, emptySet(), {}) {}
        assertTrue(n.scenes.isEmpty()); assertEquals(1, n.unjudged)
        // known to be a minor from the text of a book: left out as well
        assertTrue(w.repo.adultScenes(w.id).isEmpty())
    }

    @Test
    fun forcedOnNamelessPeopleIsNotListed() = runBlocking {
        val w = world(script)
        val pool = ModelPool(listOf(AiEndpoint("o", AiProvider.OPENROUTER, "OR", "https://or", "k", "a")), paced = false, sleep = {}) { _, msgs, _ ->
            val q = msgs.last().content
            if ("Find every sex scene" in q) """{"scenes":[{"from":${line(q, "SCENE1")},"to":${line(q, "SCENE1 ends")},"title":"Scene 1","people":[],"kinds":["group","noncon"]}],"ages":[]}"""
            else """{"checks":[{"id":"S1","sexual":"yes","people":[],"kinds":["group"],"under18":"no"}]}"""
        }
        val n = AdultReader(w.db, w.ir, pool).run(w.id, emptySet(), {}) {}
        assertTrue(n.scenes.isEmpty()); assertEquals(1, n.leftOut)
    }

    /** "No more than eighteen" is not eighteen: nobody can talk that away. A real age elsewhere lets the readers decide. */
    @Test
    fun aGuessedAgeIsNoAdult() = runBlocking {
        for (t in listOf("no more than eighteen by the look of her", "barely 18", "eighteen at most", "looks about seventeen", "not yet eighteen", "maybe 18", "sixteen or so")) assertTrue(t, AdultPrompts.guessedYoung(t))
        for (t in listOf("18", "at least 18", "turned 18 two months ago", "about 23", "nearly 19", "eighteen years old", "barely older than her son of twenty", "no more than thirty")) assertTrue(t, !AdultPrompts.guessedYoung(t))
        val w = world(script)
        val pool = ModelPool(listOf(AiEndpoint("o", AiProvider.OPENROUTER, "OR", "https://or", "k", "a")), paced = false, sleep = {}) { _, msgs, _ ->
            val q = msgs.last().content
            fun s(n: Int, who: String) = """{"from":${line(q, "SCENE$n")},"to":${line(q, "SCENE$n ends")},"title":"Scene $n","people":["$who","Ben"],"kinds":["couple"]}"""
            when {
                "Find every sex scene" in q -> """{"scenes":[${s(1, "Anna")},${s(2, "Cleo")}],"ages":[{"name":"Anna","line":1,"age":"no more than eighteen by the look of her","under18":false,"when":"now"},
                    {"name":"Cleo","line":1,"age":"looks barely eighteen","under18":false,"when":"now"},{"name":"Cleo","line":1,"age":"married doctor of thirty","under18":false,"when":"now"}]}"""
                "Decide what is true" in q -> { assertTrue("### Anna" !in q); """{"people":[{"name":"Anna","under18":"no"},{"name":"Cleo","under18":"no","because":"a doctor of thirty"}]}""" }
                else -> """{"checks":[${Regex("### (S\\d+)").findAll(q).joinToString(",") { """{"id":"${it.groupValues[1]}","sexual":"yes","people":[],"kinds":["couple"],"under18":"no"}""" }}]}"""
            }
        }
        val n = AdultReader(w.db, w.ir, pool).run(w.id, emptySet(), {}) {}
        assertEquals(setOf("a"), n.young.keys)
        assertEquals(listOf("Scene 2"), n.scenes.map { it.title }); assertEquals(1, n.leftOut)
    }

    @Test
    fun oneOccasionCutByAPartIsOneScene() {
        val w = world(script)
        val r = AdultReader(w.db, w.ir, ModelPool(emptyList()))
        val lines = (0L until 100L).map { StoryReader.Line(it, "$it Mia: x", false) }
        fun f(part: Int, a: Long, b: Long, vararg who: String) = AdultNotes.Found(part, a, b, "t$a", "", setOf("couple"), who.toList(), false)
        val n = AdultNotes().apply { found += listOf(f(1, 51, 60, "a", "b"), f(0, 40, 50, "a", "b"), f(1, 62, 70, "a", "b"), f(1, 71, 75, "c"), f(2, 77, 80, "a", "b"), f(2, 79, 85, "a", "b")) }
        r.join(n, lines)
        assertEquals(listOf(40L to 60L, 62L to 70L, 71L to 75L, 77L to 85L), n.found.map { it.start to it.end })
    }
}

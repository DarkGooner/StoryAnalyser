package com.storyanalyser.data.reading

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.data.GameRepository
import com.storyanalyser.data.ai.AiEndpoint
import com.storyanalyser.data.ai.AiProvider
import com.storyanalyser.data.db.RelationshipEntity
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Games that let the player choose who people are: found, asked, and read the player's way. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorySetupTest {
    @Test
    fun theReadingSticksToWhatThePlayerSet() = runBlocking {
        val root = kotlin.io.path.createTempDirectory("setup").toFile()
        File(root, "game").mkdirs()
        File(root, "game/script.rpy").writeText(
            """
            define m = Character("Mia")
            define c = Character("[mom_name]")
            define mc = Character("Matt")
            default mom_name = "Candy"
            default mia_rel = "roommate"
            default house = "villa"
            default weekday = "Monday"
            default pic = "images/a.png"
            label start:
                ${'$'} candy_rel = renpy.input("Who is \"Candy\" to you?", default="landlady").strip()
                menu:
                    "How do you know Tess?"
                    "From school":
                        ${'$'} tess_rel = "classmate"
                    "From work":
                        ${'$'} tess_rel = "coworker"
                ${'$'} weekday = "Tuesday"
                mc "Mia is my [mia_rel]. It is [weekday]. We live in a [house]."
                m "And Candy is your [candy_rel!t], so be nice to her, and to your [tess_rel] Tess."
                c "Good morning, says [mom_name]. Did you sleep well in this heat?"
                scene [pic]
                return
            """.trimIndent(),
        )
        val db = StoryDatabase.create(ApplicationProvider.getApplicationContext(), name = null)
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser())), ir, File(root, "tmp")) { DirectoryFileSystem(File(it.uri)) }
        val repo = GameRepository(db, ir)
        val id = scanner.scan(com.storyanalyser.data.scan.GameSource(root.path, "path", "T")) {}.gameId

        val blanks = scanner.blanks(id).associateBy { it.name }
        // typed, picked from a menu, and kept in a setting; not the weekday the story changes itself, nor a file
        assertEquals(setOf("candy_rel", "tess_rel", "mia_rel", "house", "mom_name"), blanks.keys)
        assertEquals(listOf("mom_name"), blanks.values.filter { it.isName }.map { it.name })
        assertEquals("Who is \"Candy\" to you?" to "landlady", blanks.getValue("candy_rel").let { it.question to it.default })
        assertEquals(listOf("classmate", "coworker"), blanks.getValue("tess_rel").options)
        assertEquals("How do you know Tess?", blanks.getValue("tess_rel").question)
        assertEquals("roommate", blanks.getValue("mia_rel").default)

        val asked = java.util.Collections.synchronizedList(ArrayList<String>()) // questions are asked side by side
        val pool = ModelPool(listOf(AiEndpoint("o", AiProvider.OPENROUTER, "OR", "https://or", "k", "a:free")), paced = false) { _, msgs, _ ->
            val q = msgs.last().content; asked += q
            val line = Regex("(?m)^(\\d+) Mia:").find(q)?.groupValues?.get(1)
            when {
                "For every pair decide" in q -> """{"pairs":[{"id":"P1","ties":[{"who":{"Mia":"cousin","Matt":"cousin"},"kind":"family","why":"w","from":["1.1"]},{"who":{"Mia":"rival","Matt":"rival"},"kind":"rival","why":"w","from":["1.2"]}]}]}"""
                "Write the summary" in q -> """{"overview":"${"x".repeat(90)}"}"""
                else -> """{"title":"T","summary":"${"A long enough summary of the part. ".repeat(2)}","relationships":[{"a":"Mia","b":"Matt","a_is":"cousin","b_is":"cousin","kind":"family","why":"w","lines":[$line]},{"a":"Mia","b":"Matt","a_is":"rival","b_is":"rival","kind":"rival","why":"w","lines":[$line]}]}"""
            }
        }
        suspend fun read() = StoryReader(db, ir, pool).run(id, {}) { scanner.applyStoryNotes(id) }
        read()
        assertTrue("Mia is my roommate. It is Tuesday." in asked.first { "YOUR PART." in it } && "SET BY THE PERSON" !in asked.first())
        val n = asked.size; read(); assertEquals("read already", n, asked.size)

        // the player's own version
        repo.saveSetup(id, mapOf("mia_rel" to "stepsister", "candy_rel" to "aunt", "mom_name" to "Carol"), scanner)
        repo.saveRelationship(RelationshipEntity(0, id, "m", "mc", "Stepsister", "family", isAuto = false, evidence = StorySetup.MARK))
        assertEquals("Carol", db.scanDao().charactersOf(id).first { it.charKey == "c" }.displayName)
        asked.clear(); read()
        val part = asked.first { "YOUR PART." in it }
        assertTrue(part, "Mia is my stepsister." in part && "Candy is your aunt" in part && "- Mia is the Stepsister of Matt" in part && "Carol: Good morning, says Carol" in part)
        assertTrue(asked.filter { "For every pair" in it || "Write the summary" in it }.let { l -> l.size == 2 && l.all { "Stepsister of Matt" in it } })
        // what was set stands, the same kind of tie isn't doubled, another kind is still found
        val rows = repo.allRelationships(id).map { it.label.lowercase() to it.isAuto }.toSet()
        assertEquals(setOf("stepsister" to false, "rival" to true), rows)

        // scanning the game again keeps it all
        scanner.scan(com.storyanalyser.data.scan.GameSource(root.path, "path", "T")) {}
        assertEquals("stepsister", ir.readVars(id)["mia_rel"]); assertEquals("Carol", db.scanDao().charactersOf(id).first { it.charKey == "c" }.displayName)
        assertEquals(rows, repo.allRelationships(id).map { it.label.lowercase() to it.isAuto }.toSet())
        assertFalse(StorySetup.fromJson("junk").seen)
    }

    /** Fields on a naming screen, straight and from a list, with names that are said in capitals. */
    @Test
    fun namingScreensAreFound() = runBlocking {
        val root = kotlin.io.path.createTempDirectory("naming").toFile(); File(root, "game").mkdirs()
        File(root, "game/script.rpy").writeText(
            """
            define o = Character("[olivia_name!c]")
            default persistent.olivia_name = "Olivia"
            default kyle_rel = "tenant"
            define cards = [
                {"title": "Laura", "fields": [("Kyle is my ", "kyle_rel"), ("We are a ", "household")]},
            ]
            screen naming():
                vbox:
                    text "[olivia_name] is my " style "x"
                    if active == 1:
                        input value VariableInputValue("olivia_rel") length 20 style "input_text" underline True
                    else:
                        textbutton "{i}[olivia_rel]{/i}" action SetScreenVariable("active", 1)
                    input value ScreenVariableInputValue("search")
            screen intro():
                for label, var in cards[0]["fields"]:
                    text "[label]"
                    input value VariableInputValue(var) length 20
            label start:
                call screen naming
                o "I am your [olivia_rel], and he is a [kyle_rel] in our [household]. [search]"
                return
            """.trimIndent(),
        )
        val db = StoryDatabase.create(ApplicationProvider.getApplicationContext(), name = null)
        val ir = IrStore(File(root, "ir"))
        val scanner = GameScanner(db, ParserRegistry(listOf(RenPyParser())), ir, File(root, "tmp")) { DirectoryFileSystem(File(it.uri)) }
        val id = scanner.scan(com.storyanalyser.data.scan.GameSource(root.path, "path", "T")) {}.gameId
        assertEquals("Olivia", db.scanDao().charactersOf(id).first { it.charKey == "o" }.displayName)
        val b = scanner.blanks(id).associate { it.name to (it.question to it.default) }
        assertEquals(mapOf("olivia_rel" to ("Olivia is my" to ""), "kyle_rel" to ("Kyle is my" to "tenant"), "household" to ("We are a" to "")), b)
        // the answer goes to the AI as the sentence it completes
        GameRepository(db, ir).saveSetup(id, mapOf("olivia_rel" to "landlady"), scanner, mapOf("olivia_rel" to "Olivia is my"))
        val (cast, _) = StoryReader(db, ir, ModelPool(emptyList())).cast(id)
        assertTrue(cast.given, "\"Olivia is my\" → \"landlady\"" in cast.given)
    }
}

package com.storyanalyser.parser.renpy

import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.StoryNodes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TranslationTest {
    private val original = """
        define m = Character("Marta")

        label start:
            m "Hola, mundo."
            "Hace frío."
            m "Esta línea no tiene traducción."
            menu:
                "¿Vamos?"
                "Sí":
                    m "Bien."
                "No":
                    pass
            m "Adiós."
    """.trimIndent() + "\n"

    // laid out like Ren'Py's "Generate Translations" output
    private val english = """
        # TODO: Translation updated at 2024-01-01 10:00

        # game/script.rpy:4
        translate english start_1a2b3c4d:

            # m "Hola, mundo."
            m "Hello, world."

        # game/script.rpy:5
        translate english start_5e6f7a8b:

            # "Hace frío."
            "It's cold."

        # game/script.rpy:6
        translate english start_9c0d1e2f:

            # m "Esta línea no tiene traducción."
            m ""

        # game/script.rpy:10
        translate english start_33333333:

            # m "Bien."
            m "Good."

        # game/script.rpy:999
        translate english start_44444444:

            # m "Adiós."
            m "Goodbye."

        translate english strings:

            # game/script.rpy:1
            old "Marta"
            new "Martha"

            # game/script.rpy:8
            old "Sí"
            new "Yes"

            old "¿Vamos?"
            new "Shall we?"
    """.trimIndent() + "\n"

    private fun game(vararg files: Pair<String, Any>): File {
        val root = Fixtures.tempDir()
        for ((p, c) in files) File(root, p).apply {
            parentFile.mkdirs()
            if (c is ByteArray) writeBytes(c) else writeText(c.toString())
        }
        return root
    }

    private fun parse(root: File, language: String = RenPyParser.ENGLISH): CollectingSink = runBlocking {
        val sink = CollectingSink()
        RenPyParser(RenPyParser.Options(language = { language })).parse(DirectoryFileSystem(root), TestContext(), sink)
        sink
    }

    @Test
    fun sourceTranslationReplacesTheOriginalLines() {
        val root = game("game/script.rpy" to original, "game/tl/english/script.rpy" to english, "game/tl/french/script.rpy" to "translate french start_1a2b3c4d:\n    m \"Bonjour\"\n")
        val sink = parse(root)
        assertEquals(listOf("game/script.rpy"), sink.scripts.map { it.path })
        val s = sink.scripts.single()
        val lines = s.sayNodes().map { it.text }
        assertEquals(
            listOf("Hello, world.", "It's cold.", "Esta línea no tiene traducción.", "Shall we?", "Good.", "Goodbye."),
            lines,
        )
        // line numbers still point at the original script
        assertEquals(4, s.sayNodes().first().line)
        assertEquals("m", s.sayNodes().first().speakerId)
        var menu: MenuNode? = null
        StoryNodes.walk(s.nodes) { if (it is MenuNode) menu = it }
        assertEquals(listOf("Yes", "No"), menu!!.choices.map { it.text })
        assertEquals("Martha", s.characters.single { it.id == "m" }.name)
    }

    @Test
    fun originalWhenTranslationsAreOff() {
        val root = game("game/script.rpy" to original, "game/tl/english/script.rpy" to english)
        val s = parse(root, language = "").scripts.single()
        assertEquals("Hola, mundo.", s.sayNodes().first().text)
        assertEquals("Marta", s.characters.single().name)
    }

    @Test
    fun otherLanguagesAndFolderNames() {
        val fr = "# game/script.rpy:4\ntranslate french start_1a2b3c4d:\n\n    # m \"Hola, mundo.\"\n    m \"Bonjour, le monde.\"\n"
        val root = game("game/script.rpy" to original, "game/tl/French/script.rpy" to fr, "game/tl/en_US/script.rpy" to english.replace("translate english", "translate en_US"))
        assertEquals("Hello, world.", parse(root).scripts.single().sayNodes().first().text)
        assertEquals("Bonjour, le monde.", parse(root, "french").scripts.single().sayNodes().first().text)
        assertEquals("Hola, mundo.", parse(root, "german").scripts.single().sayNodes().first().text)
    }

    @Test
    fun editedScriptFallsBackToTheOriginalText() {
        // two lines added at the top since the translation was made: the line numbers no longer match
        val shifted = original.replace("label start:\n", "label start:\n    \"Nuevo.\"\n    \"Otro.\"\n")
        val s = parse(game("game/script.rpy" to shifted, "game/tl/english/script.rpy" to english)).scripts.single()
        val lines = s.sayNodes().map { it.text }
        assertEquals(listOf("Nuevo.", "Otro.", "Hello, world.", "It's cold."), lines.take(4))
        assertTrue("Goodbye." in lines)
    }

    @Test
    fun translationChangesTheFingerprint() {
        val root = game("game/script.rpy" to original, "game/tl/english/script.rpy" to english)
        val on = parse(root).fingerprints.single()
        val off = parse(root, "").fingerprints.single()
        assertNotEquals(on, off)
        // without a translation the fingerprint is the file's own, so existing analyses stay valid
        assertEquals(File(root, "game/script.rpy").lastModified(), off.modified)
    }

    @Test
    fun compiledTranslationMatchesById() {
        val root = game(
            "game/script.rpyc" to Fixtures.bytes("tl_orig.rpyc"),
            "game/tl/english/script.rpyc" to Fixtures.bytes("tl_english.rpyc"),
        )
        val s = parse(root).scripts.single()
        assertEquals(listOf("Hello, world.", "Sin traducir.", "Bien."), s.sayNodes().map { it.text })
        var menu: MenuNode? = null
        StoryNodes.walk(s.nodes) { if (it is MenuNode) menu = it }
        assertEquals("Yes", menu!!.choices.single().text)
    }

    @Test
    fun newerRenPyTranslateSayAndAlternateIds() {
        val root = game(
            "game/ep5.rpyc" to Fixtures.bytes("tl_orig2.rpyc"),
            "game/tl/english/ep5.rpyc" to Fixtures.bytes("tl_english2.rpyc"),
        )
        val s = parse(root).scripts.single()
        assertEquals(listOf("Hi.", "It's cold."), s.sayNodes().map { it.text })
        assertEquals("m", s.sayNodes().first().speakerId)
    }

    /** Compiled games usually keep plain Say nodes: the ids Ren'Py gives them at load time are worked out. */
    @Test
    fun compiledLinesWithoutStoredIds() {
        val root = game(
            "game/ch1.rpyc" to Fixtures.bytes("tl_orig3.rpyc"),
            "game/tl/english/ch1.rpyc" to Fixtures.bytes("tl_english3.rpyc"),
        )
        val s = parse(root).scripts.single()
        assertEquals(listOf("Yes.", "Yes, again.", "Quiet quiet."), s.sayNodes().map { it.text.replace(Regex(" +"), " ") })
    }
}

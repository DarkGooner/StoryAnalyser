package com.storyanalyser.parser.rpgmaker

import com.storyanalyser.core.io.ByteArraySource
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.core.model.AssetLocation
import com.storyanalyser.core.model.CallNode
import com.storyanalyser.core.model.Engine
import com.storyanalyser.core.model.IfNode
import com.storyanalyser.core.model.JumpNode
import com.storyanalyser.core.model.LabelNode
import com.storyanalyser.core.model.MenuNode
import com.storyanalyser.core.model.ParsedScript
import com.storyanalyser.core.model.PythonNode
import com.storyanalyser.core.model.SayNode
import com.storyanalyser.core.model.SceneNode
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import com.storyanalyser.parser.rpgmaker.json.JsonException
import com.storyanalyser.parser.rpgmaker.json.JsonReader
import com.storyanalyser.parser.rpgmaker.marshal.MarshalReader
import com.storyanalyser.parser.rpgmaker.rgss.RgssArchive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class RpgMakerTest {
    private val registry = ParserRegistry(listOf(RenPyParser(), RpgMakerParser()))

    private fun parseDir(dir: File): Pair<CollectingSink, com.storyanalyser.parser.api.ParseSummary> = runBlocking {
        val fs = DirectoryFileSystem(dir)
        val (parser, _) = registry.detect(fs)!!
        assertEquals("rpgmaker", parser.id)
        val sink = CollectingSink()
        sink to parser.parse(fs, TestContext(), sink)
    }

    /** Checks the event shared by every fixture flavour (see tools/make_rpgmaker_fixtures.rb). */
    private fun checkIntroEvent(map: ParsedScript, xp: Boolean) {
        val labels = map.labels().associateBy { it.name }
        assertEquals("Quiet Village", (labels["map:1"]!!.body.single() as SceneNode).image)
        assertTrue("empty event page is skipped", "map:1/ev:2/p:1" !in labels)
        val intro = labels["map:1/ev:1/p:1"]!!
        assertEquals("Village › Intro (page 1)", intro.title)
        val says = intro.body.filterIsInstance<SayNode>()
        if (xp) {
            assertTrue(says[0].isNarration)
            assertEquals("Hello from XP.\nSecond line.", says[0].text)
            assertEquals("actor:2", says[1].speakerId)
        } else {
            assertEquals("actor:1", says[0].speakerId) // face Actor1 #0 belongs to Eric only
            assertEquals("Hello there!", says[0].text)
            assertEquals("Mysterious Man", says[1].speakerName)
            assertEquals("Who are you?", says[1].text)
            assertEquals("actor:2", says[2].speakerId) // "Alice:" name line
            assertEquals("I'm Alice.", says[2].text)
        }
        val menu = intro.body.filterIsInstance<MenuNode>().single()
        assertEquals(listOf("Yes", "No"), menu.choices.map { it.text })
        assertEquals("Great!", (menu.choices[0].body.single() as SayNode).text)
        assertTrue(menu.choices[1].body.isEmpty())

        val cond = intro.body.filterIsInstance<IfNode>().single()
        assertEquals("[Alice Affection] >= 3", cond.branches[0].condition)
        assertEquals("Alice smiles.", (cond.branches[0].body.single() as SayNode).text)
        assertNull(cond.branches[1].condition)
        assertEquals("[Alice Affection] += 1", intro.body.filterIsInstance<PythonNode>().single().source)
        assertEquals("common:1", intro.body.filterIsInstance<CallNode>().single().target)
        assertEquals("map:2", intro.body.filterIsInstance<JumpNode>().single().target)
    }

    @Test
    fun vxAceEncryptedArchive() {
        val dir = Fixtures.tempDir()
        File(dir, "Game.rgss3a").writeBytes(Fixtures.bytes("Game.rgss3a"))
        File(dir, "Audio/BGM").mkdirs(); File(dir, "Audio/BGM/Theme.ogg").writeBytes(ByteArray(10))
        val (sink, summary) = parseDir(dir)
        assertEquals(Engine.RPGMAKER_VXACE, summary.engine)
        assertTrue(sink.failed.toString(), sink.failed.isEmpty())

        val actors = sink.script("Actors.rvdata2").characters.associateBy { it.id }
        assertEquals("Eric", actors["actor:1"]!!.name)
        assertEquals("Graphics/Faces/Actor1.png", actors["actor:2"]!!.avatarAsset)
        assertEquals(1, actors["actor:2"]!!.avatarFaceIndex)
        assertEquals("Mage — Eric's sister.", actors["actor:2"]!!.profile)

        checkIntroEvent(sink.script("Map001.rvdata2"), xp = false)
        assertEquals("Shared talk", sink.script("CommonEvents.rvdata2").labels().single().title)
        assertEquals("Battle start!", sink.script("Troops.rvdata2").sayNodes().single().text)

        val face = sink.assets.single()
        val loc = face.location as AssetLocation.ArchiveSlice
        assertEquals("Game.rgss3a", loc.container)
        // decode the face image straight from the archive slice
        val raw = Fixtures.bytes("Game.rgss3a").copyOfRange(loc.offset.toInt(), (loc.offset + loc.length).toInt())
        val png = RpgAssetDecoders.open(face.decoder, raw.inputStream()).readBytes()
        assertEquals(0x89.toByte(), png[0]); assertEquals('P'.code.toByte(), png[1])
    }

    @Test
    fun xpArchiveV1WithByteStrings() {
        val dir = Fixtures.tempDir()
        File(dir, "Game.rgssad").writeBytes(Fixtures.bytes("Game.rgssad"))
        val (sink, summary) = parseDir(dir)
        assertEquals(Engine.RPGMAKER_XP, summary.engine)
        val actors = sink.script("Actors.rxdata").characters.associateBy { it.id }
        assertEquals("Alice", actors["actor:2"]!!.name)
        assertEquals("Graphics/Battlers/Eric_battler.png", actors["actor:1"]!!.avatarAsset)
        checkIntroEvent(sink.script("Map001.rxdata"), xp = true)
    }

    @Test
    fun looseAceDataFiles() {
        val dir = Fixtures.tempDir()
        File(dir, "Data").mkdirs()
        for (n in listOf("Actors", "System", "MapInfos", "Map001", "CommonEvents", "Troops")) {
            File(dir, "Data/$n.rvdata2").writeBytes(Fixtures.bytes("ace_loose/$n.rvdata2"))
        }
        File(dir, "Data/Map002.rvdata2").writeBytes(byteArrayOf(4, 8, 'x'.code.toByte())) // corrupt
        val (sink, summary) = parseDir(dir)
        checkIntroEvent(sink.script("Map001.rvdata2"), xp = false)
        assertEquals(listOf("Data/Map002.rvdata2"), sink.failed)
        assertEquals(1, summary.scriptsFailed)
    }

    private fun mvProject(root: File, mz: Boolean) {
        val data = File(root, if (mz) "data" else "www/data").apply { mkdirs() }
        if (mz) File(root, "js").apply { mkdirs() }.resolve("rmmz_core.js").writeText("//")
        data.resolve("System.json").writeText(
            """{"gameTitle":"MV","encryptionKey":"d41d8cd98f00b204e9800998ecf8427e","switches":["","Met Bob"],"variables":["","Bob Love"]}""",
        )
        data.resolve("Actors.json").writeText(
            """[null,{"id":1,"name":"Harold","nickname":"","profile":"The hero.","faceName":"Actor1","faceIndex":0},
              {"id":2,"name":"Bob","faceName":"Actor1","faceIndex":1,"nickname":"Pal","profile":""}]""",
        )
        data.resolve("MapInfos.json").writeText("""[null,{"id":1,"name":"Town","parentId":0}]""")
        val speaker = if (mz) ""","Bob"""" else ""
        data.resolve("Map001.json").writeText(
            """{"displayName":"Town Square","width":2,"height":2,"data":[${(1..5000).joinToString(",")}],
               "events":[null,{"id":1,"name":"Bob","pages":[{"list":[
                 {"code":101,"indent":0,"parameters":["",0,0,2$speaker]},
                 {"code":401,"indent":0,"parameters":["Hey \\N[1]! \\C[4]Nice\\C[0] day.\\|"]},
                 {"code":101,"indent":0,"parameters":["Actor1",0,0,2]},
                 {"code":401,"indent":0,"parameters":["Hi."]},
                 {"code":105,"indent":0,"parameters":[2,false]},
                 {"code":405,"indent":0,"parameters":["Years later..."]},
                 {"code":118,"indent":0,"parameters":["loop"]},
                 {"code":121,"indent":0,"parameters":[1,1,0]},
                 {"code":112,"indent":0,"parameters":[]},
                 {"code":119,"indent":1,"parameters":["loop"]},
                 {"code":0,"indent":1,"parameters":[]},
                 {"code":413,"indent":0,"parameters":[]},
                 {"code":355,"indent":0,"parameters":["${'$'}gameVariables.setValue(1, 5);"]},
                 {"code":655,"indent":0,"parameters":["console.log('x');"]},
                 {"code":0,"indent":0,"parameters":[]}]}]},null]}""",
        )
        data.resolve("CommonEvents.json").writeText("""[null,{"id":1,"name":"","list":[{"code":0,"indent":0,"parameters":[]}]}]""")
        File(root, (if (mz) "" else "www/") + "img/faces").apply { mkdirs() }.resolve("Actor1.png_").writeBytes(ByteArray(48))
        File(root, (if (mz) "" else "www/") + "audio/bgm").apply { mkdirs() }.resolve("Town.ogg").writeBytes(ByteArray(8))
    }

    @Test
    fun mvAndMzJsonProjects() {
        for (mz in listOf(false, true)) {
            val dir = Fixtures.tempDir()
            mvProject(dir, mz)
            val (sink, summary) = parseDir(dir)
            assertEquals(Engine.RPGMAKER_MV_MZ, summary.engine)
            val map = sink.script("Map001.json")
            val body = map.labels().single { it.name == "map:1/ev:1/p:1" }.body
            val says = body.filterIsInstance<SayNode>()
            if (mz) assertEquals("actor:2", says[0].speakerId) // MZ speaker name "Bob" = actor 2
            else assertTrue(says[0].isNarration)
            assertEquals("Hey Harold! Nice day.", says[0].text)
            assertEquals("actor:1", says[1].speakerId)
            assertEquals("Years later...", says[2].text)
            assertTrue(says[2].isNarration)
            assertEquals("map:1/ev:1/p:1#loop", body.filterIsInstance<LabelNode>().single().name)
            assertEquals("[Met Bob] = ON", (body.filterIsInstance<PythonNode>()[0]).source)
            assertTrue(body.filterIsInstance<PythonNode>()[1].source.contains("console.log"))
            assertTrue(sink.scripts.none { it.path.endsWith("CommonEvents.json") && it.nodes.isNotEmpty() })

            val face = sink.assets.single()
            assertTrue(face.logicalPath.endsWith("img/faces/Actor1.png"))
            assertEquals("rpgmv:d41d8cd98f00b204e9800998ecf8427e", face.decoder)
            assertEquals(face.logicalPath, sink.script("Actors.json").characters.first().avatarAsset)
        }
    }

    @Test
    fun jsonReaderSkipsKeysAndRejectsGarbage() {
        val v = JsonReader.parse("""{"a":[1,2.5,-3e2,"xé\n"],"data":[1,2,3],"b":{"c":null,"d":true}}""", setOf("data")) as Map<*, *>
        assertEquals(listOf(1L, 2.5, -300.0, "xé\n"), v["a"])
        assertTrue(v.containsKey("data")); assertNull(v["data"])
        assertEquals(mapOf("c" to null, "d" to true), v["b"])
        for (bad in listOf("", "{", "[1,", "{\"a\" 1}", "tru", "\"abc", "[1] 2")) {
            try { JsonReader.parse(bad); fail("accepted: $bad") } catch (e: JsonException) {}
        }
    }

    @Test
    fun marshalPrimitives() {
        // Marshal.dump([nil, true, 300, -129, "hé", :sym, :sym, 1.5, 2**70, {1=>2}]) from Ruby 3.3
        val hex = "04085b0f305469022c0169ff7f49220868c3a9063a0645543a0873796d3b066608312e356c2b0a000000000000000040007b0669066907"
            .replace(" ", "")
        val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val v = MarshalReader(bytes.inputStream()).read() as List<*>
        assertEquals(listOf(null, true, 300L, -129L, "hé", "sym", "sym", 1.5, java.math.BigInteger.TWO.pow(70), mapOf(1L to 2L)), v)
    }

    @Test
    fun rgssRejectsCorruptArchives() {
        for (bad in listOf("RGSSAD\u0000\u0002xxxx", "RGSSAD\u0000\u0001ÿÿÿÿ", "NOTRGSS")) {
            try {
                RgssArchive.open(ByteArraySource(bad.toByteArray(Charsets.ISO_8859_1)))
                fail("accepted $bad")
            } catch (e: java.io.IOException) {}
        }
    }

    @Test
    fun speakerHeuristics() {
        val ctx = RmContext(Engine.RPGMAKER_MV_MZ, actors = mapOf(1 to ActorInfo(1, "Harold", "Actor1", 0)))
        fun s(vararg lines: String) = RmText.speaker(lines.toList(), null, 0, null, ctx).first
        assertEquals(Speaker(actorId = 1), s("\\N[1]", "Hello"))
        assertEquals(Speaker(name = "Guard"), s("【Guard】", "Halt!"))
        assertEquals(Speaker(name = "Old Man"), s("\\nl<Old Man>Welcome."))
        assertEquals(Speaker(actorId = 1), s("Harold: Let's go."))
        assertEquals(Speaker.NONE, s("Note: this is narration."))
        assertEquals(Speaker.NONE, s("Just one line."))
    }
}

package com.storyanalyser.data

import androidx.test.core.app.ApplicationProvider
import com.storyanalyser.core.io.DirectoryFileSystem
import com.storyanalyser.core.io.Problems
import com.storyanalyser.core.io.Problems.Kind
import com.storyanalyser.data.db.StoryDatabase
import com.storyanalyser.data.scan.GameScanner
import com.storyanalyser.data.scan.GameSource
import com.storyanalyser.data.scan.IrStore
import com.storyanalyser.parser.api.ParserRegistry
import com.storyanalyser.parser.renpy.RenPyParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProblemLogTest {
    private val root = kotlin.io.path.createTempDirectory("log").toFile()
    private fun log() = ProblemLog { g -> File(root, "$g.json") }
    private fun rep(area: String, file: String?, why: String, kind: Kind = Kind.UNREAD, game: Long? = null, detail: String? = null) = Problems.Report(game, area, file, kind, why, detail)

    @After fun quiet() { Problems.listener = null }

    @Test fun countsRepeatsKeepsAcrossRunsAndHidesKeys() {
        val a = log()
        repeat(3) { a.add(rep("Picture", "a.png", "Can't be shown")) }
        // made up here, in the shape of real ones
        val fake = "nvapi-" + "x1".repeat(12)
        a.add(rep("AI model", "m", "HTTP 401: key $fake is wrong", Kind.NOTE, detail = "Authorization: Bearer ${"q9".repeat(10)} url?key=${"z8".repeat(8)}"))
        a.flush()
        val b = log(); val l = b.list(ProblemLog.APP)
        assertEquals(listOf(3, 1), l.map { it.count }); assertEquals(1, b.faults(ProblemLog.APP))
        val t = b.text(listOf("head"), null)
        assertTrue(t.startsWith("head")); assertTrue(t.contains("a.png  x3")); assertTrue(t.contains("nvapi-***"))
        for (secret in listOf(fake, "q9q9q9", "z8z8z8")) assertFalse(secret, t.contains(secret))
    }

    @Test fun hasALimitAndClears() {
        val a = log(); repeat(260) { a.add(rep("Picture", "p$it.png", "no")) }
        assertEquals(200, a.list(0).size); assertEquals(60, a.left(0)["Picture"]); assertTrue(a.text(emptyList(), null).contains("and 60 more"))
        a.remove(0) { it.area == "Picture" }; assertTrue(a.list(0).isEmpty() && a.left(0).isEmpty())
    }

    @Test fun reportingNeverBreaksTheReporter() {
        Problems.listener = { error("broken log") }
        Problems.report("X", null, Kind.UNREAD, "y", RuntimeException("z"))
    }

    @Test fun aScanTellsWhatItCouldNotReadAndForgetsItWhenFixed() = runBlocking(Dispatchers.IO) {
        val g = File(root, "game1/game").apply { mkdirs() }
        File(g, "script.rpy").writeText("label start:\n    scene bg nowhere\n    \"Hello there.\"\n    ??? odd line\n    jump lost_part\n")
        File(g, "broken.rpyc").writeBytes("ENCRYPTED!stuff that is no script".toByteArray())
        File(g, "data.rpa").writeBytes("ZZZ-9.9 not an archive".toByteArray())
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = StoryDatabase.create(ctx, name = "log.db"); val ir = IrStore(File(root, "ir"))
        val log = ProblemLog { id -> File(ir.dir(id), "problems.json") }; Problems.listener = log::add
        val sc = GameScanner(db, ParserRegistry(listOf(RenPyParser())), ir, File(root, "tmp")) { s -> DirectoryFileSystem(File(s.uri)) }.apply { problems = log }
        val src = GameSource(File(root, "game1").path, "path", "G")
        val id = sc.scan(src) {}.gameId
        fun of(file: String) = log.list(id).filter { it.file?.endsWith(file) == true }
        of("broken.rpyc").single().let { p -> assertEquals(Kind.UNREAD, p.kind); assertTrue(p.detail!!, p.detail!!.contains("45 4E 43 52 59 50 54") && p.detail!!.contains("ENCRYPT") && p.detail!!.contains("at ")) }
        of("data.rpa").single().let { p -> assertEquals("Archive", p.area); assertTrue(p.detail!!.contains("ZZZ-9.9")) }
        of("script.rpy").single().let { p -> assertEquals(Kind.PARTLY, p.kind); assertTrue(p.detail!!, p.detail!!.contains("line 4") && p.detail!!.contains("odd line")) }
        assertTrue(log.list(id).any { it.area == "Story" && it.kind == Kind.PARTLY && it.detail!!.contains("lost_part") })
        assertTrue(log.list(id).any { it.area == "Story" && it.detail!!.contains("bg nowhere") })
        // nothing changed: the same entries, once each
        sc.scan(src) {}
        assertEquals(1, of("script.rpy").size); assertEquals(1, of("broken.rpyc").size)
        // fixed
        File(g, "broken.rpyc").delete(); File(g, "data.rpa").delete()
        File(g, "script.rpy").writeText("label start:\n    \"Hello there, again.\"\n    jump next\nlabel next:\n    \"Bye.\"\n")
        sc.scan(src) {}
        assertEquals(log.text(emptyList(), id), 0, log.faults(id))
        db.close()
    }
}

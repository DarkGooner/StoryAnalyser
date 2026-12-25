package com.storyanalyser.parser.renpy

import com.storyanalyser.parser.renpy.rpyc.PickleException
import com.storyanalyser.parser.renpy.rpyc.PickleReader
import com.storyanalyser.parser.renpy.rpyc.PyBytes
import com.storyanalyser.parser.renpy.rpyc.PyInstance
import com.storyanalyser.parser.renpy.rpyc.PyTuple
import com.storyanalyser.parser.renpy.rpyc.RenPyPickleFactory
import com.storyanalyser.parser.renpy.rpyc.RpycAstConverter
import com.storyanalyser.core.model.SayNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.EOFException
import java.math.BigInteger

class PickleReaderTest {
    private fun load(bytes: ByteArray) = PickleReader(bytes.inputStream(), RenPyPickleFactory()).load()
    private fun bin(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    @Test
    fun protocol0Python2Pickle() {
        val p = "(lp0\nS'hello'\np1\naI42\naL12345678901234567890L\naV\\u00e9t\\u00e9\np2\na(dp3\nS'k'\np4\ng1\nsaI01\na."
        val list = load(bin(p)) as List<*>
        assertEquals(PyBytes("hello".toByteArray()), list[0])
        assertEquals(42L, list[1])
        assertEquals(BigInteger("12345678901234567890"), list[2])
        assertEquals("été", list[3])
        assertEquals(mapOf(PyBytes("k".toByteArray()) to PyBytes("hello".toByteArray())), list[4])
        assertEquals(true, list[5])
    }

    /** A Ren'Py 7 (Python 2) Say node: protocol 2, BINSTRING/SHORT_BINSTRING str values, (None, dict) state. */
    @Test
    fun python2RenPySayNode() {
        val p = "\u0080\u0002]q\u0000crenpy.ast\nSay\nq\u0001)\u0081q\u0002N}q\u0003(U\u0003whoq\u0004U\u0001eq\u0005" +
            "U\u0004whatq\u0006X\u0002\u0000\u0000\u0000Hiq\u0007U\nlinenumberq\bK\u0005u\u0086q\tbq\na."
        val stmts = load(bin(p)) as List<*>
        val say = stmts.single() as PyInstance
        assertEquals("Say", say.cls.name)
        val script = RpycAstConverter("game/a.rpyc").convert(stmts)
        val node = script.nodes.single() as SayNode
        assertEquals("e", node.speakerId)
        assertEquals("Hi", node.text)
        assertEquals(5, node.line)
    }

    @Test
    fun tuplesAndLongs() {
        // protocol 2: (1, -2, 2**70) via TUPLE3 with LONG1
        val v = load(bin("\u0080\u0002K\u0001J\u00fe\u00ff\u00ff\u00ff\u008a\t\u0000\u0000\u0000\u0000\u0000\u0000\u0000\u0000@\u0087q\u0000.")) as PyTuple
        assertEquals(1L, v[0]); assertEquals(-2L, v[1]); assertEquals(BigInteger.TWO.pow(70), v[2])
    }

    @Test
    fun malformedInputFailsCleanly() {
        for (bad in listOf("", "\u0080\u0002", "\u00ff", "\u0080\u0002a.", "\u0080\u0002h\u0009.", "\u0080\u0002T\u00ff\u00ff\u00ff\u007f")) {
            try {
                load(bin(bad))
                fail("expected failure for ${bad.map { it.code }}")
            } catch (e: PickleException) {
            } catch (e: EOFException) {
            }
        }
    }

    @Test
    fun neverExecutesGlobals() {
        // os.system('echo pwned') via REDUCE just becomes an inert instance.
        val v = load(bin("cos\nsystem\n(S'echo pwned'\ntR."))
        assertTrue(v is PyInstance && v.cls.qualified == "os.system")
    }
}

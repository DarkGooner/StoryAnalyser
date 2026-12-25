package com.storyanalyser.parser.rpgmaker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Saves written by the real formats: LZ-String (MV), deflate as text (MZ), Ruby Marshal (VX Ace, XP). */
class RmSaveTest {
    private fun read(n: String) = RmSave.read(Fixtures.bytes("saves/$n"))

    @Test fun mv() = read("file1.rpgsave").let { assertEquals(mapOf(1 to "Raj", 3 to "aunt"), it.actors); assertEquals(mapOf(2 to "stepmother"), it.variables) }
    @Test fun mz() = read("file1.rmmzsave").let { assertEquals(mapOf(1 to "Zoë 你好"), it.actors); assertEquals(mapOf(2 to "stepmother"), it.variables) }
    @Test fun vxAce() = read("Save01.rvdata2").let { assertEquals(mapOf(1 to "Raj", 3 to "aunt"), it.actors); assertEquals(mapOf(2 to "stepmother"), it.variables) }
    @Test fun xp() = read("Save1.rxdata").let { assertEquals(mapOf(1 to "Raj"), it.actors); assertEquals(mapOf(1 to "cousin"), it.variables) }

    @Test fun otherFilesAreRefused() {
        for (b in listOf("hello world", "", "{\"a\":1}", "QUJD", "PK\u0003\u0004zip")) assertThrows(java.io.IOException::class.java) { RmSave.read(b.toByteArray()) }
    }
}

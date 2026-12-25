package com.storyanalyser.parser.renpy

import com.storyanalyser.core.io.ByteArraySource
import com.storyanalyser.parser.renpy.rpa.RpaArchive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RpaFormatsTest {
    private fun bytes(n: String) = javaClass.getResourceAsStream("/renpy/$n")!!.use { it.readBytes() }

    private fun check(a: RpaArchive) {
        assertEquals(setOf("images/cg_01.png", "script.rpy"), a.entries.keys)
        val e = a.entries.getValue("script.rpy")
        assertTrue(String(a.openStream(e).readBytes()).contains("Hello from the archive."))
    }

    @Test fun rpa4() = check(RpaArchive.open(ByteArraySource(bytes("v4.rpa"))))
    @Test fun alt1() = check(RpaArchive.open(ByteArraySource(bytes("alt.rpa"))))
    @Test fun renamedHeader() = check(RpaArchive.open(ByteArraySource(bytes("renamed.rpa"))))
    @Test fun rpa1WithRpi() = check(RpaArchive.openV1(ByteArraySource(bytes("old.rpa")), ByteArraySource(bytes("old.rpi"))))
}

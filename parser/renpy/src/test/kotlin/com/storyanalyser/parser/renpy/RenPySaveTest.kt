package com.storyanalyser.parser.renpy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RenPySaveTest {
    private fun open(n: String) = javaClass.getResourceAsStream("/saves/$n")!!

    @Test fun aSaveHoldsTheWordsTyped() = assertEquals(mapOf("laura_rel" to "daughter", "kyle_rel" to "Söhn"), RenPySave.texts(open("1-1-LT1.save")))
    @Test fun soDoesPersistent() = assertEquals(mapOf("persistent.laura_rel" to "niece", "persistent.mc_name" to "Raj"), RenPySave.texts(open("persistent")))
    @Test fun otherFilesAreRefused() {
        for (b in listOf("hello", "", "PK\u0003\u0004nothing")) assertThrows(java.io.IOException::class.java) { RenPySave.texts(b.byteInputStream()) }
    }
}

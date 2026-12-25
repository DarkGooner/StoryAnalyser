package com.storyanalyser.parser.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EtaEstimatorTest {
    @Test
    fun estimatesRemainingTimeFromThroughput() {
        val eta = EtaEstimator(alpha = 1.0)
        assertNull(eta.update(0, 0, 1000))
        // 100 bytes per 1000 ms -> 900 bytes left -> 9000 ms
        assertEquals(9000L, eta.update(1000, 100, 1000))
    }

    @Test
    fun progressFractionPrefersBytes() {
        assertEquals(0.25f, ParseProgress(ParsePhase.PARSING, 1, 2, 25, 100).fraction)
        assertEquals(0.5f, ParseProgress(ParsePhase.PARSING, 1, 2, 0, 0).fraction)
    }
}

package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionChartTextProbeTest {
    @Test fun readsOneCompleteExplicitRow() {
        val result = FusionChartTextProbe.read("XAUUSD",
            listOf("OANDA:XAUUSD M5","O 2 H 3 L 1 C 2.5"))!!
        assertEquals("M5",result.header.timeframe)
        assertEquals("2.5",result.values!!.close.toPlainString())
        assertTrue(result.summary().contains("sham holati"))
    }
    @Test fun noValuesWhenAmbiguousOrSplitAcrossRows() {
        val header = "OANDA:XAUUSD M5"
        assertNull(FusionChartTextProbe.read("XAUUSD",listOf(header,"O 2","H 3","L 1","C 2"))!!.values)
        assertNull(FusionChartTextProbe.read("XAUUSD",listOf(header,"O 2 H 3 L 1 C 2","O 2 H 3 L 1 C 2"))!!.values)
    }
    @Test fun wrongProviderOrConflictingTimeframeRejected() {
        assertNull(FusionChartTextProbe.read("XAUUSD",listOf("ICE:XAUUSD M5")))
        assertNull(FusionChartTextProbe.read("XAUUSD",listOf("OANDA:XAUUSD M5","M15")))
    }
}

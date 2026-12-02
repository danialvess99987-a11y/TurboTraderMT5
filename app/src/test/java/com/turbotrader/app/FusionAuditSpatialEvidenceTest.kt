package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionAuditSpatialEvidenceTest {
    private val t=FusionScanTarget("XAUUSD","M5")
    private val header=FusionLocatedText("OANDA:XAUUSD M5",FusionScreenRect(10,20,210,45))
    private val ema=FusionLocatedText("EMA 9 104.25",FusionScreenRect(10,60,180,80))
    private val rsi=FusionLocatedText("RSI 14 60",FusionScreenRect(10,200,150,220))
    private fun measure(lines: List<FusionLocatedText>) =
        FusionAuditSpatialEvidence.measure(t,400,600,lines)

    @Test fun reportsRealCoordinatesWithoutInventingPlot() {
        val l=measure(listOf(header,ema,rsi))!!
        assertEquals(header.bounds,l.header)
        assertEquals(ema.bounds,l.rows.first().bounds)
        assertEquals(2,l.rows.size)
    }
    @Test fun missingOrAmbiguousHeaderHasNoLayout() {
        assertNull(measure(listOf(header.copy(bounds=null),ema)))
        assertNull(measure(listOf(header,header,ema)))
        assertNull(measure(listOf(header.copy(text="OANDA:XAUUSD M15"),ema)))
        assertNull(measure(listOf(header.copy(text="OANDA:XAUUSD"),FusionLocatedText("M5",rsi.bounds),ema)))
    }
    @Test fun excludesOutsideOverlapAndDuplicateRows() {
        val l=measure(listOf(header,ema,ema,rsi.copy(bounds=FusionScreenRect(10,590,150,620))))!!
        assertTrue(l.rows.isEmpty())
        assertTrue(measure(listOf(header,ema.copy(bounds=header.bounds)))!!.rows.isEmpty())
        assertTrue(measure(listOf(header,ema,rsi.copy(bounds=ema.bounds)))!!.rows.isEmpty())
    }
}

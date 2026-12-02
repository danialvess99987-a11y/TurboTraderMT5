package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionIndicatorTextParserTest {
    private val periods = FusionIndicatorPeriods(9,21,14,14,14)
    private val rows = listOf("EMA 9 104.25","EMA 21 100.10",
        "RSI (14): 60.5","ADX 14 30.0","ATR 14 2.50")
    private fun parse(input: List<String> = rows, tf: String = "M5", id: Long = 7L) =
        FusionIndicatorTextParser.parse(input,periods,tf,id,1000L)

    @Test fun explicitLegendProducesBoundSnapshot() {
        val v = parse()!!
        assertEquals(104.25,v.emaFast,0.0)
        assertEquals(100.10,v.emaSlow,0.0)
        assertEquals(60.5,v.rsi,0.0)
        assertEquals(30.0,v.adx,0.0)
        assertEquals(2.5,v.atr,0.0)
        assertEquals(7L,v.frameId!!)
        assertEquals(1000L,v.asOfMs)
        assertEquals("M5",v.timeframe)
    }
    @Test fun unrelatedChartPriceCannotFillMissingIndicator() {
        assertNull(parse(rows.dropLast(1)+listOf("2.50","BUY 2.50")))
    }
    @Test fun wrongPeriodCannotSubstitute() {
        assertNull(parse(rows.map { if(it.startsWith("EMA 9")) "EMA 10 104.25" else it }))
    }
    @Test fun conflictingOrRepeatedLegendIsRejected() {
        assertNull(parse(rows+"EMA 9 105.0"))
        assertNull(parse(rows+"EMA 9 104.25"))
    }
    @Test fun outOfRangeOrUnreadableValuesAreRejected() {
        assertNull(parse(rows.map { if(it.startsWith("RSI")) "RSI 14 101" else it }))
        assertNull(parse(rows.map { if(it.startsWith("ATR")) "ATR 14 0" else it }))
        assertNull(parse(rows.map { if(it.startsWith("ATR")) "ATR 14 2,50" else it }))
    }
    @Test fun invalidTimeframeOrFrameRejected() {
        assertNull(parse(tf="H1"))
        assertNull(parse(id=0L))
    }
}

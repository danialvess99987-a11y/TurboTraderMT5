package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test
import java.math.BigDecimal

class FusionOhlcInspectionParserTest {
    private fun frame() = FusionChartInspectionFrame(
        FusionApp.TRADING_VIEW,"XAUUSD","M5",7,41L,100L,
        FusionScreenRect(20,40,400,600),true,true,true,
        FusionTouchPoint(250,300),
        FusionTvChartSourceProof.fromObservedChartLabels("OANDA","XAUUSD",41L,7,100L,true))
    private val valid = listOf("O 2000.15 H 2005.25 L 1999.50 C 2001.00")
    private fun parse(lines: List<String> = valid, f: FusionChartInspectionFrame = frame(),
                      now: Long = 101L) = FusionOhlcInspectionParser.parse(f,lines,now)

    @Test fun parsesCombinedLabelsWithExactDecimalPrecision() {
        val r = parse()!!
        assertEquals(BigDecimal("2000.15"),r.open)
        assertEquals(BigDecimal("2005.25"),r.high)
        assertEquals(BigDecimal("1999.50"),r.low)
        assertEquals(BigDecimal("2001.00"),r.close)
        assertEquals(41L,r.frameId)
        assertEquals(100L,r.capturedAtMs)
    }
    @Test fun parsesExplicitSeparateRowsAndFlatCandle() {
        assertNotNull(parse(listOf("Open: 1.20000","High: 1.20000",
            "Low: 1.20000","Close: 1.20000")))
    }
    @Test fun rejectsMissingDuplicateAndUnlabeledValues() {
        assertNull(parse(listOf("O 2 H 3 L 1")))
        assertNull(parse(valid+listOf("C 2001.00")))
        assertNull(parse(listOf("2 3 1 2")))
    }
    @Test fun rejectsAmbiguousOrMalformedNumericFormats() {
        for (line in listOf("O 2,000 H 3 L 1 C 2","O 2e3 H 3 L 1 C 2",
            "O -2 H 3 L 1 C 2","O 2 H 3 L 0 C 2","O 2 H 3 L 1 C 2 extra"))
            assertNull(parse(listOf(line)))
    }
    @Test fun rejectsImpossibleCandleGeometry() {
        assertNull(parse(listOf("O 2 H 1 L 3 C 2")))
        assertNull(parse(listOf("O 4 H 3 L 1 C 2")))
        assertNull(parse(listOf("O 2 H 3 L 1 C 0.5")))
    }
    @Test fun rejectsUnverifiedOrStaleInspectionFrames() {
        assertNull(parse(f=frame().copy(inspectionVisible=false)))
        assertNull(parse(f=frame().copy(inspectionVisible=null)))
        assertNull(parse(f=frame().copy(app=FusionApp.META_TRADER_5)))
        assertNull(parse(f=frame().copy(clearPlot=false)))
        assertNull(parse(f=frame().copy(sourceProof=null)))
        assertNull(parse(f=frame().copy(frameId=42L)))
        assertNull(parse(f=frame().copy(windowId=8)))
        assertNull(parse(now=1601L))
        assertNull(parse(now=99L))
    }
}

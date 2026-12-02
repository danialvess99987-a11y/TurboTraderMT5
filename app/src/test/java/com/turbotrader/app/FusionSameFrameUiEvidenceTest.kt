package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionSameFrameUiEvidenceTest {
    private val pkg = "com.tradingview.tradingviewapp"
    private val target = FusionScanTarget("XAUUSD","M5")
    private val previous = FusionState(
        FusionReading(FusionApp.TRADING_VIEW,FusionScreen.CHART,84,"fixture","XAUUSD"),
        true,1000L,2)
    private fun confirm(rows: List<String>, state: FusionState = previous,
                        packageName: String = pkg, captured: Long = 1200L,
                        now: Long = 1300L) = FusionSameFrameUiEvidence.confirm(
        state,FusionEvidence(packageName,rows),target,7L,captured,now,
        setOf("XAUUSD","EURUSD"))

    @Test fun actualChartReceivesCaptureIdentity() {
        val result = confirm(listOf("OANDA:XAUUSD","5m"))!!
        assertEquals(7L,result.frameId!!)
        assertEquals(1200L,result.observedAtMs)
        assertEquals("XAUUSD",result.reading.symbol)
    }
    @Test fun searchScreenCannotInheritChartIdentity() {
        assertNull(confirm(listOf("Symbol search","OANDA:XAUUSD","5m")))
    }
    @Test fun wrongOrMultipleSymbolsCannotInheritChartIdentity() {
        assertNull(confirm(listOf("EURUSD","5m")))
        assertNull(confirm(listOf("EURUSD","XAUUSD","5m")))
    }
    @Test fun staleUnconfirmedOrWrongAppEvidenceIsRejected() {
        val rows = listOf("XAUUSD","5m")
        assertNull(confirm(rows,state=previous.copy(confirmed=false)))
        assertNull(confirm(rows,state=previous.copy(observedAtMs=0L),captured=2000L,now=2100L))
        assertNull(confirm(rows,packageName="net.metaquotes.metatrader5"))
        assertNull(confirm(rows,now=3000L))
    }
}

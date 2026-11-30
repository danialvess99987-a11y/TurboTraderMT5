package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class CloseRecoveryTest {
    @Test fun openRowsNeverCountAsEmpty() { assertFalse(CloseRecovery.emptyTrade(true,null,true,82.0,82.0,0.0)) }
    @Test fun nonzeroPnlNeverCountsAsEmpty() { assertFalse(CloseRecovery.emptyTrade(false,1.66,true,82.0,82.0,0.0)) }
    @Test fun zeroPnlAloneIsNotProof() { assertFalse(CloseRecovery.emptyTrade(false,0.0,true,82.0,82.0,1.63)) }
    @Test fun zeroPnlAndZeroMargin() { assertTrue(CloseRecovery.emptyTrade(false,0.0,true,82.0,82.0,0.0)) }
    @Test fun contradictoryMarginOrEquityOverridesLabel() {
        assertFalse(CloseRecovery.emptyTrade(false,null,true,82.0,82.0,1.63))
        assertFalse(CloseRecovery.emptyTrade(false,null,true,82.0,83.0,null))
        assertFalse(CloseRecovery.emptyTrade(false,null,true,82.0,82.0,Double.NaN))
    }
    @Test fun normalEmptyTrade() { assertTrue(CloseRecovery.emptyTrade(false,null,true,null,null,null)) }
    @Test fun emptyTradeWithoutMarginLabel() { assertTrue(CloseRecovery.emptyTrade(false,null,false,82.0,82.0,null)) }
    @Test fun unrecognizedTradeDoesNotCount() { assertFalse(CloseRecovery.emptyTrade(false,null,false,null,null,null)) }
    @Test fun inconsistentEquityDoesNotCount() { assertFalse(CloseRecovery.emptyTrade(false,null,false,82.0,83.0,null)) }
    @Test fun requiresTwoConsecutiveFrames() {
        assertEquals(1,CloseRecovery.nextEmptyCount(0,true))
        assertEquals(0,CloseRecovery.nextEmptyCount(1,false))
        assertEquals(2,CloseRecovery.nextEmptyCount(1,true))
    }
    @Test fun retriesAreBoundedAndSpaced() {
        assertTrue(CloseRecovery.canRetry(0L,1L,0))
        assertFalse(CloseRecovery.canRetry(100L,599L,1))
        assertTrue(CloseRecovery.canRetry(100L,600L,1))
        assertFalse(CloseRecovery.canRetry(100L,2000L,4))
        assertEquals(20_000L,CloseRecovery.stageTimeout(true))
    }
    @Test fun freeMarginIsNotUsedMargin() {
        assertFalse(CloseRecovery.exactLabel("Свободная маржа:",listOf("МАРЖА","MARGIN")))
        assertFalse(CloseRecovery.exactLabel("Free Margin:",listOf("МАРЖА","MARGIN")))
        assertTrue(CloseRecovery.exactLabel("Маржа:",listOf("МАРЖА","MARGIN")))
        assertTrue(CloseRecovery.exactLabel("Margin",listOf("МАРЖА","MARGIN")))
    }
    @Test fun fasterPollingDoesNotChangeNormalCaptureInterval() {
        assertEquals(40L,CloseRecovery.captureInterval(true))
        assertEquals(400L,CloseRecovery.captureInterval(false))
    }
    @Test fun latencyWindowIsBounded() {
        val f=FrameLatency()
        repeat(125){ f.record(100L) }
        assertEquals("OCR: n=120 p50=100ms p95=100ms",f.summary())
    }
}

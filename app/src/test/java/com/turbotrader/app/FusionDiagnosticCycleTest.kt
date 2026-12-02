package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionDiagnosticCycleTest {
    private val target = FusionScanTarget("XAUUSD","M15")
    private fun chart(symbol: String, at: Long) = FusionState(
        FusionReading(FusionApp.TRADING_VIEW,FusionScreen.CHART,95,"chart",symbol),
        true,at,2)
    private fun untilRow(c: FusionDiagnosticCycle) {
        c.sync(target,100L)
        c.searchArrived(110L)
        c.querySet(120L)
        c.rowSent(140L)
    }

    @Test fun staleOrWrongChartCannotAdvance() {
        val c = FusionDiagnosticCycle()
        untilRow(c)
        c.chartObserved(chart("XAUUSD",140L),160L)
        assertEquals(FusionDiagnosticCycle.Phase.WAIT_CHART,c.phase)
        c.chartObserved(chart("EURUSD",150L),160L)
        assertEquals(FusionDiagnosticCycle.Phase.WAIT_CHART,c.phase)
        c.chartObserved(chart("XAUUSD",155L),160L)
        assertEquals(FusionDiagnosticCycle.Phase.INTERVAL,c.phase)
    }
    @Test fun captureMustBeAcceptedBeforeNextTimeframe() {
        val c = FusionDiagnosticCycle()
        untilRow(c)
        c.chartObserved(chart("XAUUSD",150L),160L)
        c.intervalSent(170L)
        c.intervalObserved(chart("XAUUSD",180L),190L)
        c.captureStarted(200L)
        c.captureFinished(true)
        c.sync(target,210L)
        assertEquals(FusionDiagnosticCycle.Phase.WAIT_CAPTURE,c.phase)
        c.sync(FusionScanTarget("XAUUSD","M5"),220L)
        assertEquals(FusionDiagnosticCycle.Phase.INTERVAL,c.phase)
    }
    @Test fun newAssetReturnsToSearch() {
        val c = FusionDiagnosticCycle()
        untilRow(c)
        c.chartObserved(chart("XAUUSD",150L),160L)
        c.intervalAlreadySelected(170L)
        c.captureStarted(180L)
        c.captureFinished(true)
        c.sync(FusionScanTarget("EURUSD","M15"),190L)
        assertEquals(FusionDiagnosticCycle.Phase.SEARCH,c.phase)
    }
    @Test fun timeoutDoesNotRepeatClick() {
        val c = FusionDiagnosticCycle(1000L)
        untilRow(c)
        c.sync(target,1141L)
        assertEquals(FusionDiagnosticCycle.Phase.FAILED,c.phase)
        c.sync(target,1200L)
        assertEquals(FusionDiagnosticCycle.Phase.FAILED,c.phase)
    }
    @Test fun failedCaptureDoesNotAdvance() {
        val c = FusionDiagnosticCycle()
        untilRow(c)
        c.chartObserved(chart("XAUUSD",150L),160L)
        c.intervalAlreadySelected(170L)
        c.captureStarted(180L)
        c.captureFinished(false)
        assertEquals(FusionDiagnosticCycle.Phase.FAILED,c.phase)
    }
    @Test fun noRemainingTargetsCompletesPass() {
        val c = FusionDiagnosticCycle()
        c.sync(null,100L)
        assertEquals(FusionDiagnosticCycle.Phase.COMPLETE,c.phase)
    }
    @Test fun boundedVisibleSearchRecordsUnverifiedNotMissingAndContinues() {
        val c = FusionDiagnosticCycle(1000L)
        c.sync(target,100L)
        c.searchArrived(110L)
        c.querySet(120L)
        c.observeSource(FusionTvSourceStatus.NOT_IN_VISIBLE_RESULTS,1100L)
        c.sync(target,1121L)
        assertEquals(FusionDiagnosticCycle.Phase.SOURCE_UNVERIFIED,c.phase)
        assertEquals("oanda-unverified-within-visible-search-budget",c.reason)
        assertFalse(c.continueAfterUnavailable(FusionScanTarget("XAUUSD","M5"),1122L))
        assertTrue(c.continueAfterUnavailable(FusionScanTarget("EURUSD","M15"),1123L))
        assertEquals(FusionDiagnosticCycle.Phase.SEARCH,c.phase)
    }

    @Test fun staleProbeOrFailedProbeDoesNotAuthorizeAssetContinuation() {
        for (status in listOf(FusionTvSourceStatus.NOT_IN_VISIBLE_RESULTS,FusionTvSourceStatus.PROBE_FAILED)) {
            val c = FusionDiagnosticCycle(2000L)
            c.sync(target,100L)
            c.searchArrived(110L)
            c.querySet(120L)
            c.observeSource(status,130L)
            c.sync(target,2121L)
            assertEquals(FusionDiagnosticCycle.Phase.FAILED,c.phase)
        }
    }

    @Test fun exhaustedListCanCompleteLastUnavailableAsset() {
        val c = FusionDiagnosticCycle()
        c.sync(target,100L)
        c.searchArrived(110L)
        c.querySet(120L)
        c.observeSource(FusionTvSourceStatus.OANDA_MISSING,130L)
        assertEquals(FusionDiagnosticCycle.Phase.SOURCE_UNVERIFIED,c.phase)
        assertTrue(c.continueAfterUnavailable(null,140L))
        assertEquals(FusionDiagnosticCycle.Phase.COMPLETE,c.phase)
    }
    @Test fun scrollAttemptsAreBoundedAndNeedFreshObservation() {
        val c = FusionDiagnosticCycle()
        c.sync(target,100L)
        c.searchArrived(110L)
        c.querySet(120L)
        assertTrue(c.mayScroll())
        repeat(3) { n ->
            assertTrue(c.mayScroll())
            c.scrollAttempted(true,200L+n*20)
            assertFalse(c.freshAfterAction(chart("XAUUSD",200L+n*20),260L))
        }
        assertFalse(c.mayScroll())
        assertTrue(c.freshAfterAction(chart("XAUUSD",261L),270L))
        assertEquals(FusionDiagnosticCycle.Phase.OPEN_ROW,c.phase)
    }

    @Test fun rejectedScrollIsNotRetriedOrTreatedAsMissing() {
        val c = FusionDiagnosticCycle()
        c.sync(target,100L)
        c.searchArrived(110L)
        c.querySet(120L)
        c.scrollAttempted(false,130L)
        assertFalse(c.mayScroll())
        assertEquals(FusionDiagnosticCycle.Phase.OPEN_ROW,c.phase)
        assertEquals("",c.reason)
    }

    @Test fun scrollBudgetResetsForNextAsset() {
        val c = FusionDiagnosticCycle()
        c.sync(target,100L)
        c.searchArrived(110L)
        c.querySet(120L)
        c.scrollAttempted(false,130L)
        c.observeSource(FusionTvSourceStatus.OANDA_MISSING,140L)
        assertTrue(c.continueAfterUnavailable(FusionScanTarget("EURUSD","M15"),150L))
        assertFalse(c.mayScroll())
        c.searchArrived(160L)
        c.querySet(170L)
        assertTrue(c.mayScroll())
    }
}

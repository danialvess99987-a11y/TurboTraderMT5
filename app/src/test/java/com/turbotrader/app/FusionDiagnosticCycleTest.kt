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
}

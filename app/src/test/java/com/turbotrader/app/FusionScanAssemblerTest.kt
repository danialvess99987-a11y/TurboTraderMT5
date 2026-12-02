package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionScanAssemblerTest {
    private val now = 100_000L
    private fun proof(symbol: String) =
        FusionTvChartSourceProof(FusionTvOandaPolicy.requiredChartTicker(symbol), now, true)
    private fun fullSession(symbol: String = "XAUUSD"): FusionScanSession {
        val s = FusionScanSession(listOf(symbol))
        while (s.current() != null) {
            val target = s.current()!!
            val frame = FusionIndicatorSnapshot(
                target.timeframe, now, 104.0, 100.0, 60.0, 30.0, 2.5
            )
            val state = FusionState(FusionReading(FusionApp.TRADING_VIEW,
                FusionScreen.CHART, 92, "verified", symbol), true, now, 2)
            assertTrue(s.record(target, frame, state, target.timeframe, now, "TradingView", proof(symbol)))
        }
        return s
    }
    private fun quote(sym: String = "XAUUSDm") = FusionVerifiedMt5Quote(
        sym, 100.0, 100.2, now, 0.05, 0.01, "MT5 UI"
    )

    @Test fun completeThreeTimeframeScanCombinesWithExactBrokerQuote() {
        val combined = FusionScanAssembler.combine(
            fullSession(), listOf(quote()), mapOf("XAUUSD" to "XAUUSDm")
        )
        assertEquals(1, combined.size)
        assertEquals("XAUUSDm", combined.single().mt5Symbol)
        assertEquals(setOf("M1","M5","M15"),
            combined.single().frames.map { it.timeframe }.toSet())
    }

    @Test fun noBrokerQuoteMeansNoInventedMarketPrice() {
        assertTrue(FusionScanAssembler.combine(
            fullSession(), emptyList(), mapOf("XAUUSD" to "XAUUSDm")
        ).isEmpty())
    }

    @Test fun duplicateConflictingQuoteRecordsAreNotSilentlyMerged() {
        assertTrue(FusionScanAssembler.combine(
            fullSession(), listOf(quote(), quote().copy(ask=100.4)),
            mapOf("XAUUSD" to "XAUUSDm")
        ).isEmpty())
    }

    @Test fun noFinishedM5ChartMeansNoMarketReading() {
        val session = FusionScanSession(listOf("XAUUSD"))
        val first = session.current()!!
        session.markUnavailable(first, "indicator not present")
        assertTrue(FusionScanAssembler.combine(
            session, listOf(quote()), mapOf("XAUUSD" to "XAUUSDm")
        ).isEmpty())
    }

    @Test fun wrongBrokerSuffixIsNotAccepted() {
        assertTrue(FusionScanAssembler.combine(
            fullSession(), listOf(quote("GOLD")),
            mapOf("XAUUSD" to "XAUUSDm")
        ).isEmpty())
    }
}

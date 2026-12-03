package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionOandaSignalTest {
    private val now = 40_000L
    private val aliases = mapOf("XAUUSD" to "XAUUSDm", "EURUSD" to "EURUSD")

    private fun frames(symbol: String, firstId: Long, fast: Double, rsi: Double = 58.0) =
        listOf("M1", "M5", "M15").mapIndexed { index, timeframe ->
            val values = listOf(FusionIndicatorAuditRow("EMA", 9, fast),
                FusionIndicatorAuditRow("EMA", 21, 100.0), FusionIndicatorAuditRow("RSI", 14, rsi),
                FusionIndicatorAuditRow("ADX", 14, 28.0), FusionIndicatorAuditRow("ATR", 14, 2.0))
            val layout = FusionAuditLayout(600, 1000, FusionScreenRect(20, 140, 240, 170),
                values.mapIndexed { row, value ->
                    FusionLocatedIndicator(value, FusionScreenRect(20, 180 + row * 22, 230, 198 + row * 22))
                })
            FusionAuditChartObservation(FusionScanTarget(symbol, timeframe), firstId + index,
                now - 1000 - index, values, layout)
        }

    @Test fun highestAlignedSetupUsesExactBrokerAlias() {
        val signals = FusionOandaSignals.rank(frames("EURUSD", 7, 100.25) +
            frames("XAUUSD", 1, 101.0), aliases, now)
        assertEquals(listOf("XAUUSDm", "EURUSD"), signals.map { it.brokerSymbol })
        assertEquals(FusionTradeSide.BUY, signals.first().side)
        assertEquals(0.125, signals.first().spreadToAtr(FusionStartMt5Evidence.Quote(100.0, 100.25))!!, 0.001)
        assertEquals(FusionTradeSide.SELL,
            FusionOandaSignals.rank(frames("XAUUSD", 1, 99.0, 42.0), aliases, now).single().side)
    }

    @Test fun rejectsIncompleteAmbiguousStaleAndUnlocatedInputs() {
        val good = frames("XAUUSD", 1, 101.0)
        val invalid = listOf(good.dropLast(1), good + good.first(),
            good.map { it.copy(capturedAtMs = now - 25_001) },
            good.map { it.copy(layout = null) },
            good.map { it.copy(frameId = 1) },
            good + frames("EURUSD", 3, 100.9))
        for (input in invalid) assertTrue(FusionOandaSignals.rank(input, aliases, now).isEmpty())
    }

    @Test fun mt5HandoffAcceptsOnlyTheWinningSymbolAndAllFreshTimeframes() {
        val all = frames("EURUSD", 7, 100.25) + frames("XAUUSD", 1, 101.0)
        val winner = FusionOandaSignals.rank(all, aliases, now).first()
        val handoff = FusionStartMt5Evidence(now - 2000, now, all, brokerMapping = aliases, signal = winner)
        val quote = FusionStartMt5Evidence.Quote(100.0, 100.1)
        assertNull(handoff.match("EURUSD", quote, now + 50, now + 50))
        assertNotNull(handoff.match("XAUUSDm", quote, now + 50, now + 50))
        assertTrue(handoff.expired(winner.oldestCaptureMs + 25_001))
        assertNull(handoff.match("XAUUSDm", quote, winner.oldestCaptureMs + 25_001,
            winner.oldestCaptureMs + 25_001))
    }

    @Test fun expiredEarlyWinnerCanBeSelectedForRefreshButCannotBeUsedForHandoff() {
        val early = frames("XAUUSD", 1, 101.0).map { it.copy(capturedAtMs = it.capturedAtMs - 30_000) }
        val all = early + frames("EURUSD", 7, 100.25)
        assertEquals("EURUSD", FusionOandaSignals.rank(all, aliases, now).first().baseSymbol)
        assertEquals("XAUUSD", FusionOandaSignals.rankForRefresh(all, aliases, now).first().baseSymbol)
        val dispersed = early.mapIndexed { i, frame -> if (i == 1) frame.copy(capturedAtMs = now) else frame }
        assertTrue(FusionOandaSignals.rankForRefresh(dispersed, aliases, now).isEmpty())
    }

    @Test fun incompleteRefreshKeepsFreshAlternativeWithoutMixingOldAndNewFrames() {
        val previous = frames("XAUUSD", 1, 101.0) + frames("EURUSD", 7, 100.25)
        val refreshed = frames("XAUUSD", 20, 101.1)

        val incomplete = FusionOandaSignals.replaceAssetFrames(previous, "XAUUSD", refreshed.take(1))
        assertEquals("EURUSD", FusionOandaSignals.rank(incomplete, aliases, now).single().baseSymbol)

        val complete = FusionOandaSignals.replaceAssetFrames(previous, "XAUUSD", refreshed)
        assertEquals(listOf("XAUUSD", "EURUSD"), FusionOandaSignals.rank(complete, aliases, now).map { it.baseSymbol })
        assertTrue(complete.filter { it.target.baseSymbol == "XAUUSD" }.none { it.frameId < 20L })
        assertTrue(FusionOandaSignals.rank(incomplete, aliases, now + 25_001L).isEmpty())
    }
}

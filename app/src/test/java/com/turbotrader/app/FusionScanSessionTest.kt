package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionScanSessionTest {
    private val assets = listOf("BTCUSD","ETHBTC","XAUUSD","USOIL",
        "XAGUSD","EURUSD","USDJPY","GBPUSD")
    private val now = 100_000L
    private fun proof(symbol: String = "XAUUSD") =
        FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA", symbol, 41L, 7, now, true
        )!!

    private fun ui(symbol: String, at: Long = now, confirmed: Boolean = true) =
        FusionState(
            FusionReading(FusionApp.TRADING_VIEW, FusionScreen.CHART,
                if (confirmed) 92 else 45, "fixture", symbol),
            confirmed, at, if (confirmed) 2 else 1, frameId=41L
        )
    private fun indicator(tf: String) = FusionIndicatorSnapshot(
        tf, now, 104.0, 100.0, 60.0, 30.0, 2.5, frameId=41L
    )

    @Test fun eightAssetsRequireTwentyFourVerifiedFrames() {
        val s = FusionScanSession(assets)
        assertEquals(24, s.progress().total)
        assertEquals(FusionScanTarget("BTCUSD","M15"), s.current())
        assertFalse(s.progress().complete)
    }

    @Test fun exactSymbolAndTimeframeAreRequiredForAcceptance() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val target = s.current()!!
        assertFalse(s.record(target, indicator("M15"), ui("EURUSD"), "M15", now, "TradingView", proof()))
        assertFalse(s.record(target, indicator("M5"), ui("XAUUSD"), "M15", now, "TradingView", proof()))
        assertFalse(s.record(target, indicator("M15"), ui("XAUUSD"), "M5", now, "TradingView", proof()))
        assertTrue(s.record(target, indicator("M15"), ui("XAUUSD"), "M15", now, "TradingView", proof()))
        assertEquals(FusionScanTarget("XAUUSD","M5"), s.current())
    }

    @Test fun noStaleOrUnconfirmedScreenCanBeUsedAsData() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val target = s.current()!!
        assertFalse(s.record(target, indicator("M15"), ui("XAUUSD", confirmed = false),
            "M15", now, "TradingView", proof()))
        assertFalse(s.record(target, indicator("M15"), ui("XAUUSD", at = now-5000),
            "M15", now, "TradingView", proof()))
        assertEquals(0, s.progress().collected)
    }

    @Test fun explicitUnavailableReasonPreventsFillingFromPreviousAsset() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val target = s.current()!!
        assertTrue(s.markUnavailable(target, "TradingView chart did not open"))
        assertEquals(FusionScanOutcome.UNAVAILABLE, s.reports().single().outcome)
        assertNull(s.reports().single().frame)
        assertEquals(FusionScanTarget("XAUUSD","M5"), s.current())
    }

    @Test fun pausedSessionNeverStoresFrameOrSkipsTarget() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val first = s.current()!!
        s.pause()
        assertNull(s.current())
        assertFalse(s.record(first, indicator("M15"), ui("XAUUSD"), "M15", now, "TradingView", proof()))
        assertFalse(s.markUnavailable(first, "network offline"))
        s.resume()
        assertEquals(first, s.current())
    }

    @Test fun completeSessionCanProvideThreeFramesToRanking() {
        val s = FusionScanSession(listOf("XAUUSD"))
        repeat(3) {
            val target = s.current()!!
            assertTrue(s.record(target, indicator(target.timeframe), ui("XAUUSD"),
                target.timeframe, now, "TradingView", proof()))
        }
        assertTrue(s.progress().complete)
        assertEquals(3, s.framesFor("XAUUSD").size)
    }

    @Test fun extraCustomAssetsAreAllowedAndNoHiddenWhitelistExists() {
        val s = FusionScanSession(listOf("CUSTOMUSD","CUSTOMUSD","XAUUSD"))
        assertEquals(6, s.progress().total)
    }

    @Test fun sameStepCannotBeRecordedAgainUnderNewIndex() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val target = s.current()!!
        assertTrue(s.record(target, indicator("M15"), ui("XAUUSD"), "M15", now, "TradingView", proof()))
        assertFalse(s.record(target, indicator("M15"), ui("XAUUSD"), "M15", now, "TradingView", proof()))
    }

    @Test fun unavailableFrameRemainsMissingRatherThanInventingIndicator() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val t = s.current()!!
        s.markUnavailable(t, "app frozen")
        while (s.current() != null) {
            val c = s.current()!!
            s.record(c, indicator(c.timeframe), ui("XAUUSD"), c.timeframe, now, "TradingView", proof())
        }
        assertEquals(2, s.framesFor("XAUUSD").size)
    }

    @Test fun unknownOrMt5ScreenCannotBeMisusedAsTradingViewEvidence() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val t = s.current()!!
        val wrong = FusionState(
            FusionReading(FusionApp.META_TRADER_5, FusionScreen.CHART, 99, "fixture","XAUUSD"),
            true, now, 2, frameId=41L
        )
        assertFalse(s.record(t, indicator("M15"), wrong, "M15", now, "MT5", proof()))
    }

    @Test fun nonOandaSourceProofIsRejectedEvenForSameSymbol() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val t = s.current()!!
        for (provider in listOf("ICE", "FOREXCOM", "VANTAGE", "FXCM")) {
            assertNull(FusionTvChartSourceProof.fromObservedChartLabels(
                provider,"XAUUSD",41L,7,now,true
            ))
            assertFalse(s.record(t, indicator("M15"), ui("XAUUSD"),
                "M15", now, "TradingView", proof("EURUSD")))
        }
        assertEquals(0, s.progress().collected)
    }

    @Test fun missingOandaProofMustNotQuietlyFallBack() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val t = s.current()!!
        assertNull(FusionTvChartSourceProof.fromObservedChartLabels(
            "", "XAUUSD", 41L, 7, now, true
        ))
        assertFalse(s.record(t, indicator("M15"), ui("XAUUSD"),
            "M15", now, "TradingView", proof("EURUSD")))
        assertTrue(s.markUnavailable(t, "OANDA XAUUSD not found"))
        assertEquals(FusionScanOutcome.UNAVAILABLE, s.reports().first().outcome)
    }

    @Test fun acceptedScanReportContainsExactOandaSourceIdentity() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val t = s.current()!!
        assertTrue(s.record(t, indicator("M15"), ui("XAUUSD"),
            "M15", now, "TradingView", proof()))
        assertEquals("OANDA:XAUUSD", s.reports().single().source)
    }

    @Test fun mismatchedScreenshotFrameCannotBeRelabeledAsOanda() {
        val s = FusionScanSession(listOf("XAUUSD"))
        val target = s.current()!!
        assertFalse(s.record(target, indicator("M15").copy(frameId=42L),
            ui("XAUUSD"), "M15", now, "TradingView", proof()))
        assertFalse(s.record(target, indicator("M15"),
            ui("XAUUSD").copy(frameId=42L), "M15", now, "TradingView", proof()))
        assertEquals(0,s.progress().collected)
    }
}

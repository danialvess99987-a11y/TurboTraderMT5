package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionScanSessionTest {
    private val assets = listOf("BTCUSD","ETHBTC","XAUUSD","USOIL",
        "XAGUSD","EURUSD","USDJPY","GBPUSD")
    private val now = 100_000L
    private fun proof(symbol: String = "XAUUSD", id: Long = 41L) =
        FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA", symbol, id, 7, now, true
        )!!

    private fun ui(symbol: String, at: Long = now, confirmed: Boolean = true, id: Long = 41L) =
        FusionState(
            FusionReading(FusionApp.TRADING_VIEW, FusionScreen.CHART,
                if (confirmed) 92 else 45, "fixture", symbol),
            confirmed, at, if (confirmed) 2 else 1, frameId=id
        )
    private fun indicator(tf: String, id: Long = 41L) = FusionIndicatorSnapshot(
        tf, now, 104.0, 100.0, 60.0, 30.0, 2.5, frameId=id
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
            val id = 41L + it
            assertTrue(s.record(target, indicator(target.timeframe, id), ui("XAUUSD", id=id),
                target.timeframe, now, "TradingView", proof(id=id)))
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
            val id = 41L + s.progress().collected
            assertTrue(s.record(c, indicator(c.timeframe,id), ui("XAUUSD",id=id), c.timeframe, now, "TradingView", proof(id=id)))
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
    @Test fun sameCaptureCannotBeReusedForDifferentTimeframeOrAsset() {
        val s = FusionScanSession(listOf("XAUUSD","EURUSD"), listOf("M15","M5"))
        val first = s.current()!!
        assertTrue(s.record(first, indicator("M15"), ui("XAUUSD"), "M15", now, "TV", proof()))
        val second = s.current()!!
        assertFalse(s.record(second, indicator("M5"), ui("XAUUSD"), "M5", now, "TV", proof()))
        assertEquals(second, s.current())
        assertTrue(s.record(second, indicator("M5",42L), ui("XAUUSD",id=42L),
            "M5", now, "TV", proof(id=42L)))
        val third = s.current()!!
        assertFalse(s.record(third, indicator("M15"), ui("EURUSD"), "M15", now, "TV", proof("EURUSD")))
        assertEquals(third, s.current())
        assertTrue(s.record(third, indicator("M15",43L), ui("EURUSD",id=43L),
            "M15", now, "TV", proof("EURUSD",43L)))
        assertEquals(3,s.progress().collected)
    }
    @Test fun unverifiedAssetSkipsOnlyItsOwnRemainingFrames() {
        val s = FusionScanSession(listOf("ETHBTC","XAUUSD"))
        val first = s.current()!!
        assertEquals(3,s.markCurrentAssetUnavailable(first,"oanda-unverified"))
        assertEquals(FusionScanTarget("XAUUSD","M15"),s.current())
        assertEquals(3,s.progress().unavailable)
        assertEquals(0,s.progress().collected)
        assertTrue(s.reports().all { it.frame == null && it.source.isEmpty() })
        assertEquals(0,s.markCurrentAssetUnavailable(first,"stale-request"))
    }

    @Test fun unavailableAssetPreservesPreviouslyCollectedFrame() {
        val s = FusionScanSession(listOf("XAUUSD","EURUSD"))
        assertTrue(s.record(s.current()!!,indicator("M15"),ui("XAUUSD"),"M15",now,"TV",proof()))
        assertEquals(2,s.markCurrentAssetUnavailable(s.current()!!,"unverified"))
        assertEquals(1,s.framesFor("XAUUSD").size)
        assertEquals(FusionScanTarget("EURUSD","M15"),s.current())
    }

    @Test fun pausedOrBlankReasonCannotSkipAsset() {
        val s = FusionScanSession(listOf("XAUUSD","EURUSD"))
        val first = s.current()!!
        assertEquals(0,s.markCurrentAssetUnavailable(first," "))
        s.pause()
        assertEquals(0,s.markCurrentAssetUnavailable(first,"unverified"))
        s.resume()
        assertEquals(first,s.current())
    }
}

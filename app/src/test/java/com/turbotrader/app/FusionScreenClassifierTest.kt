package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionScreenClassifierTest {
    private val tv = "com.tradingview.tradingviewapp"
    private val mt5 = "net.metaquotes.metatrader5"

    @Test fun recognizesTradingViewSymbolSearch() {
        val r = FusionScreenClassifier.classify(
            FusionEvidence(tv, listOf("Symbol search", "Search", "XAUUSD"))
        )
        assertEquals(FusionApp.TRADING_VIEW, r.app)
        assertEquals(FusionScreen.SYMBOL_SEARCH, r.screen)
    }

    @Test fun recognizesIndicatorLibrary() {
        val r = FusionScreenClassifier.classify(
            FusionEvidence(tv, listOf("Indicators", "Favorites", "Search"))
        )
        assertEquals(FusionScreen.INDICATORS, r.screen)
    }

    @Test fun recognizesTradingViewChart() {
        val r = FusionScreenClassifier.classify(
            FusionEvidence(tv, listOf("XAUUSD", "5m", "UT Bot Alerts"))
        )
        assertEquals(FusionScreen.CHART, r.screen)
    }

    @Test fun recognizesExplicitAdvertisementButDoesNotAssumeGenericCloseMeansAd() {
        assertEquals(
            FusionScreen.AD_DIALOG,
            FusionScreenClassifier.classify(
                FusionEvidence(tv, listOf("Advertisement", "Skip Ad"))
            ).screen
        )
        assertEquals(
            FusionScreen.UNKNOWN,
            FusionScreenClassifier.classify(
                FusionEvidence(tv, listOf("Close", "Buy", "Sell"))
            ).screen
        )
    }

    @Test fun recognizesMt5OrderTicket() {
        val r = FusionScreenClassifier.classify(
            FusionEvidence(mt5, listOf("New Order", "Market Execution", "Sell By Market"))
        )
        assertEquals(FusionScreen.ORDER_TICKET, r.screen)
    }

    @Test fun doesNotClassifyUnrecognizedAppAsTradingPlatform() {
        val r = FusionScreenClassifier.classify(
            FusionEvidence("com.example.other", listOf("XAUUSD", "M5", "Buy"))
        )
        assertEquals(FusionApp.UNKNOWN, r.app)
        assertEquals(FusionScreen.UNKNOWN, r.screen)
    }

    @Test fun accountTypeDoesNotChangeClassification() {
        val common = listOf("Market Execution", "Buy By Market", "XAUUSD")
        val demo = FusionScreenClassifier.classify(FusionEvidence(mt5, common + "Demo account"))
        val real = FusionScreenClassifier.classify(FusionEvidence(mt5, common + "Real account"))
        assertEquals(demo.screen, real.screen)
        assertEquals(demo.confidence, real.confidence)
    }

    @Test fun requiresSecondConsistentObservationBeforeConfirming() {
        val t = FusionUiTracker()
        val e = FusionEvidence(tv, listOf("XAUUSD", "5m", "UT Bot Alerts"))
        assertFalse(t.observe(e, 1_000).confirmed)
        assertTrue(t.observe(e, 1_250).confirmed)
    }

    @Test fun transientAndStaleScreensNeverCarryPreviousConfirmation() {
        val t = FusionUiTracker()
        val chart = FusionEvidence(tv, listOf("XAUUSD", "5m", "UT Bot Alerts"))
        val unknown = FusionEvidence(tv, listOf("Some unknown popup"))
        t.observe(chart, 1_000)
        assertTrue(t.observe(chart, 1_100).confirmed)
        assertFalse(t.observe(unknown, 1_200).confirmed)
        assertFalse(t.observe(chart, 1_300).confirmed)
        assertFalse(t.observe(chart, 10_000).confirmed)
        assertTrue(t.observe(chart, 10_200).confirmed)
    }
}

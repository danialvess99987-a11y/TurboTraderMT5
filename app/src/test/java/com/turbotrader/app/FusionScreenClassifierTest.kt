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

    @Test fun genericModalAndAdCloseLabelAloneDoNotProveAdvertisement() {
        assertEquals(FusionScreen.UNKNOWN, FusionScreenClassifier.classify(
            FusionEvidence(tv, listOf("Close advertisement"), dialogWindow = true)
        ).screen)
        assertEquals(FusionScreen.AD_DIALOG, FusionScreenClassifier.classify(
            FusionEvidence(tv, listOf("Реклама", "Закрыть рекламу"), dialogWindow = true)
        ).screen)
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
        assertTrue(t.observe(chart, 1_400).confirmed)
        assertFalse(t.observe(unknown, 1_500).confirmed)
        assertFalse(t.observe(chart, 1_600).confirmed)
        assertFalse(t.observe(chart, 10_000).confirmed)
        assertTrue(t.observe(chart, 10_350).confirmed)
    }

    @Test fun mt5PackagePrefixInResourceIdIsNotTradeEvidence() {
        val r = FusionScreenClassifier.classify(FusionEvidence(
            mt5, listOf("Balance", "Margin"),
            viewIds = listOf("net.metaquotes.metatrader5:id/balance")
        ))
        assertNotEquals(FusionScreen.POSITIONS, r.screen)
    }

    @Test fun newOrderButtonAloneIsNotAnOrderTicket() {
        val r = FusionScreenClassifier.classify(FusionEvidence(
            mt5, listOf("New order", "XAUUSD", "M5", "Buy", "Sell")
        ))
        assertNotEquals(FusionScreen.ORDER_TICKET, r.screen)
    }

    @Test fun historyDealsHasPriorityOverPositionsSummary() {
        val r = FusionScreenClassifier.classify(FusionEvidence(
            mt5, listOf("History", "Deals", "Balance", "Profit", "Trade")
        ))
        assertEquals(FusionScreen.HISTORY, r.screen)
    }

    @Test fun everyConfiguredSymbolIsRecognizedWithAppSpecificNaming() {
        for (base in FusionScreenClassifier.DEFAULT_SYMBOLS) {
            // TradingView/OANDA requires EXACT ticker; only MT5 broker names
            // may contain suffixes such as XAUUSDm.
            val tvResult = FusionScreenClassifier.classify(
                FusionEvidence(tv, listOf(base, "5m", "Candles"))
            )
            val mt5Result = FusionScreenClassifier.classify(
                FusionEvidence(mt5, listOf(base + "m", "M5", "Chart"))
            )
            assertEquals(base, tvResult.symbol)
            assertEquals(base, mt5Result.symbol)
            assertEquals(FusionScreen.CHART, tvResult.screen)
            assertEquals(FusionScreen.CHART, mt5Result.screen)
        }
    }

    @Test fun shortDwellIsNotEnoughForConfirmation() {
        val tracker = FusionUiTracker()
        val e = FusionEvidence(tv, listOf("XAUUSD", "5m", "Candles"))
        assertFalse(tracker.observe(e, 1_000).confirmed)
        assertFalse(tracker.observe(e, 1_050).confirmed)
        assertTrue(tracker.observe(e, 1_300).confirmed)
    }

    @Test fun changingSymbolInvalidatesPreviousConfirmation() {
        val tracker = FusionUiTracker()
        val gold = FusionEvidence(tv, listOf("XAUUSD", "5m", "Candles"))
        val oil = FusionEvidence(tv, listOf("USOIL", "5m", "Candles"))
        tracker.observe(gold, 1_000)
        assertTrue(tracker.observe(gold, 1_350).confirmed)
        assertFalse(tracker.observe(oil, 1_450).confirmed)
        assertTrue(tracker.observe(oil, 1_800).confirmed)
        tracker.reset()
        assertFalse(tracker.observe(oil, 1_900).confirmed)
    }

    @Test fun truncatedEvidenceNeverBecomesConfirmed() {
        val tracker = FusionUiTracker()
        val incomplete = FusionEvidence(tv, listOf("XAUUSD", "5m", "Candles"), truncated = true)
        tracker.observe(incomplete, 1_000)
        assertFalse(tracker.observe(incomplete, 1_500).confirmed)
    }

    @Test fun userConfiguredCustomAssetIsRecognizedWithoutHiddenWhitelist() {
        val tracker=FusionUiTracker(knownSymbols=setOf("CUSTOMUSD","XAUUSD"))
        val evidence=FusionEvidence(
            "com.tradingview.tradingviewapp",
            listOf("CUSTOMUSD","M5","Chart")
        )
        val first=tracker.observe(evidence,1000L)
        assertEquals(FusionScreen.CHART,first.reading.screen)
        assertEquals("CUSTOMUSD",first.reading.symbol)
        assertFalse(first.confirmed)
        assertTrue(tracker.observe(evidence,1400L).confirmed)
    }
}

package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

/** User-supplied TradingView Android XAUU symbol-search screenshot fixtures. */
class FusionTvSearchFixtureTest {
    private val pkg="com.tradingview.tradingviewapp"

    @Test fun androidSearchScreenWithCategoryTabsAndOandaIsNotWatchlist() {
        val screen=FusionScreenClassifier.classify(FusionEvidence(
            pkg,
            listOf(
                "XAUU", "All", "Stocks", "Funds", "Futures",
                "XAUUSD", "ICE", "GOLD / U.S. DOLLAR",
                "XAUUSDT.P", "OKX", "Bybit",
                "XAUUSD", "Vantage",
                "XAUUSD", "FOREXCOM",
                "XAUUSD", "OANDA", "Gold",
                "Watchlist", "Chart", "Explore", "Community", "Menu"
            )
        ))
        assertEquals(FusionScreen.SYMBOL_SEARCH,screen.screen)
        assertEquals("XAUUSD",screen.symbol)
        assertTrue(screen.confidence >= 80)
    }

    @Test fun mixedSearchResultsRemainNavigableWithoutInferringOneChartSymbol() {
        val search = FusionScreenClassifier.classify(FusionEvidence(
            pkg, listOf("All", "Stocks", "Funds", "Futures", "XAUUSD", "OANDA", "EURUSD", "OANDA")
        ))
        assertEquals(FusionScreen.SYMBOL_SEARCH, search.screen)
        assertNull(search.symbol)
    }

    @Test fun noResultsStateKeepsSearchAvailableForTheNextAsset() {
        val search = FusionScreenClassifier.classify(FusionEvidence(
            pkg, listOf("All", "Stocks", "Funds", "Futures", "No symbols found")
        ))
        assertEquals(FusionScreen.SYMBOL_SEARCH, search.screen)
        assertNull(search.symbol)
    }

    @Test fun anUnconfiguredChartCanBeNavigatedButCannotSupplyConfiguredSymbolEvidence() {
        val chart = FusionScreenClassifier.classify(FusionEvidence(
            pkg, listOf("AAPL", "5m", "Chart", "Watchlist")
        ))
        assertEquals(FusionScreen.CHART, chart.screen)
        assertNull(chart.symbol)
    }

    @Test fun chartWithOandaAndBottomNavDoesNotBecomeSearch() {
        val chart=FusionScreenClassifier.classify(FusionEvidence(
            pkg, listOf("XAUUSD","OANDA","5m","Chart","Watchlist","Explore")
        ))
        assertEquals(FusionScreen.CHART,chart.screen)
    }

    @Test fun categoryTabsWithoutBrokerAndSymbolNotEnoughToConfirmSearch() {
        val result=FusionScreenClassifier.classify(FusionEvidence(
            pkg, listOf("All","Stocks","Funds","Futures","Explore","Watchlist")
        ))
        assertNotEquals(FusionScreen.SYMBOL_SEARCH,result.screen)
    }

    @Test fun brokerNamesWithoutSearchTabsAreNotSufficient() {
        val result=FusionScreenClassifier.classify(FusionEvidence(
            pkg, listOf("XAUUSD","OANDA","Chart","5m","Watchlist")
        ))
        assertNotEquals(FusionScreen.SYMBOL_SEARCH,result.screen)
    }

    @Test fun confirmedSearchStateIsStableAcrossTwoObservations() {
        val tracker=FusionUiTracker()
        val evidence=FusionEvidence(pkg,listOf(
            "All","Stocks","Funds","Futures","XAUUSD","OANDA","Watchlist"
        ))
        assertFalse(tracker.observe(evidence,1_000L).confirmed)
        val second=tracker.observe(evidence,1_300L)
        assertTrue(second.confirmed)
        assertEquals(FusionScreen.SYMBOL_SEARCH,second.reading.screen)
    }

    @Test fun tvUsdcStablecoinMustNeverBeMisreadAsBtcUsdBrokerSuffix() {
        val view=FusionScreenClassifier.classify(
            FusionEvidence(pkg,listOf("BTCUSDC","5m","Chart"))
        )
        assertNull(view.symbol)
        assertNotEquals(FusionScreen.CHART,view.screen)
    }

    @Test fun mt5BrokerSuffixStillRecognizesSameUnderlyingSymbol() {
        val mt5=FusionScreenClassifier.classify(
            FusionEvidence("net.metaquotes.metatrader5",
                listOf("XAUUSDm","M5","Chart"))
        )
        assertEquals("XAUUSD",mt5.symbol)
        assertEquals(FusionScreen.CHART,mt5.screen)
    }

    @Test fun categoryTabsWithUnambiguousOandaResultRemainSearch() {
        val view=FusionScreenClassifier.classify(
            FusionEvidence(pkg,listOf(
                "All","Stocks","Funds","Futures","XAUUSD",
                "OANDA","Add to watchlist","Chart"))
        )
        assertEquals(FusionScreen.SYMBOL_SEARCH,view.screen)
    }
}

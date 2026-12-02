package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

/** Regression fixtures based on independent Claude Code P0 audit. */
class FusionClaudeRegressionTest {
    private val tv = "com.tradingview.tradingviewapp"
    private val mt5 = "net.metaquotes.metatrader5"
    private fun c(pkg: String, vararg values: String) =
        FusionScreenClassifier.classify(FusionEvidence(pkg, values.toList()))

    @Test fun chartWithBottomNavigationLabelsIsStillChart() {
        assertEquals(FusionScreen.CHART,
            c(tv, "XAUUSD", "5m", "Indicators", "Watchlist", "Chart", "Ideas").screen)
    }

    @Test fun watchlistWithAddSymbolIsNotSearchPage() {
        assertEquals(FusionScreen.WATCHLIST,
            c(tv, "Watchlist", "Add symbol", "Search", "BTCUSD", "XAUUSD").screen)
    }

    @Test fun chartIndicatorButtonAloneIsNotLibrary() {
        assertEquals(FusionScreen.CHART,
            c(tv, "XAUUSD", "5m", "Indicators", "Search").screen)
    }

    @Test fun quoteCurrencyMustNotBeConfusedWithBrokerSuffix() {
        assertNull(c(tv, "BTCUSDT", "5m").symbol)
        assertNull(c(tv, "EURUSDT", "5m").symbol)
    }

    @Test fun ambiguousMultipleSymbolsAreNotAnActiveInstrument() {
        assertNull(c(tv, "XAUUSD", "EURUSD", "GBPUSD", "5m").symbol)
    }

    @Test fun localizedMarketOrderIsRecognizedAsSensitive() {
        assertEquals(FusionScreen.ORDER_TICKET,
            c(mt5, "XAUUSD", "Исполнение по рынку", "Продажа по рынку", "График").screen)
    }

    @Test fun pendingAndCloseDialogsAreSensitiveEvenWithChartNavLabels() {
        for (label in listOf("Buy Limit", "Sell Stop", "Close position", "Modify position")) {
            assertEquals(label, FusionScreen.ORDER_TICKET,
                c(mt5, "XAUUSD", label, "M5", "Chart").screen)
        }
    }

    @Test fun arbitraryDialogNeverInheritsChartClassification() {
        val evidence = FusionEvidence(mt5, listOf("XAUUSD", "M5", "Chart"), dialogWindow = true)
        assertEquals(FusionScreen.UNKNOWN, FusionScreenClassifier.classify(evidence).screen)
    }

    @Test fun identicalDemoRealContestAccountsHaveSameNavigation() {
        val labels = listOf("Demo", "Real", "Contest", "Cent", "Демо", "Реальный", "")
        val outcomes = labels.map { account ->
            val reading = c(mt5, "XAUUSD", "M5", account)
            val planner = FusionNavigationBrain()
            planner.request(FusionNavigationGoal.MT5_POSITIONS)
            val cmd = planner.next(FusionState(reading, true, 1000, 2), 1100).command
            Triple(reading.screen, reading.confidence, cmd?.action)
        }
        assertEquals(1, outcomes.toSet().size)
    }

    @Test fun activeTradingTicketStopsInFlightNavigationImmediately() {
        val brain = FusionNavigationBrain()
        brain.request(FusionNavigationGoal.MT5_POSITIONS)
        val chart = FusionState(FusionReading(FusionApp.META_TRADER_5,
            FusionScreen.CHART, 90, "fixture", "XAUUSD"), true, 1000, 2)
        val command = brain.next(chart, 1000).command!!
        assertTrue(brain.beginDispatch(command, 1050))
        val ticket = FusionState(FusionReading(FusionApp.META_TRADER_5,
            FusionScreen.ORDER_TICKET, 96, "order-ticket", "XAUUSD"), true, 1400, 2)
        assertEquals("sensitive-screen-during-transition", brain.next(ticket, 1400).reason)
        assertNull(brain.activeGoal)
    }

    @Test fun preClickObservationStreakCannotConfirmPostClickDestination() {
        val brain = FusionNavigationBrain()
        brain.request(FusionNavigationGoal.TV_WATCHLIST)
        val chart = FusionState(FusionReading(FusionApp.TRADING_VIEW,
            FusionScreen.CHART, 90, "fixture", "XAUUSD"), true, 1000, 2)
        val c = brain.next(chart, 1000).command!!
        assertTrue(brain.beginDispatch(c, 1100))
        val staleStreak = FusionState(FusionReading(FusionApp.TRADING_VIEW,
            FusionScreen.WATCHLIST, 90, "fixture"), true, 1500, 3, 950)
        assertEquals(FusionNavigationStatus.WAITING_FOR_TRANSITION,
            brain.next(staleStreak, 1500).status)
        val freshStreak = staleStreak.copy(observedAtMs = 1700, streakStartedAtMs = 1400)
        assertEquals(FusionNavigationStatus.ARRIVED,
            brain.next(freshStreak, 1700).status)
    }

    @Test fun navigationTimeoutCanFireWithoutNewAccessibilityEvent() {
        val brain = FusionNavigationBrain(transitionTimeoutMs = 1000)
        brain.request(FusionNavigationGoal.TV_INDICATORS)
        val chart = FusionState(FusionReading(FusionApp.TRADING_VIEW,
            FusionScreen.CHART, 90, "fixture", "XAUUSD"), true, 1000, 2)
        val cmd = brain.next(chart, 1000).command!!
        assertTrue(brain.beginDispatch(cmd, 1100))
        assertEquals(FusionNavigationStatus.WAITING_FOR_TRANSITION,
            brain.tick(1500).status)
        assertEquals(FusionNavigationStatus.BLOCKED, brain.tick(2200).status)
        assertNull(brain.activeGoal)
    }

    @Test fun afterAbortedTapSameCommandCannotBeReplayed() {
        val brain = FusionNavigationBrain()
        brain.request(FusionNavigationGoal.TV_INDICATORS)
        val chart = FusionState(FusionReading(FusionApp.TRADING_VIEW,
            FusionScreen.CHART, 90, "fixture", "XAUUSD"), true, 1000, 2)
        val command = brain.next(chart, 1000).command!!
        assertTrue(brain.beginDispatch(command, 1030))
        assertFalse(brain.beginDispatch(command, 1040))
        assertTrue(brain.abortDispatched(command.id))
        assertNull(brain.activeGoal)
        assertEquals(FusionNavigationStatus.BLOCKED, brain.next(chart, 1050).status)
    }

    @Test fun incompleteNodeTreeCannotConfirmScreen() {
        val observer = FusionUiTracker()
        val partial = FusionEvidence(tv, listOf("XAUUSD", "5m"), truncated = true)
        observer.observe(partial, 1000)
        assertFalse(observer.observe(partial, 1400).confirmed)
    }
}

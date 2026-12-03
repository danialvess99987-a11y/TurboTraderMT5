package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionSemanticControlTest {
    private fun node(
        text: String? = null,
        description: String? = null,
        viewId: String? = null,
        enabled: Boolean = true,
        visible: Boolean = true
    ) = FusionControlCandidate(
        text = text,
        contentDescription = description,
        viewId = viewId,
        clickable = true,
        enabled = enabled,
        visible = visible
    )

    @Test fun matchesEnglishAndRussianLabelsWithoutSubstringGuess() {
        assertTrue(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_WATCHLIST, node("Watchlist")
        ))
        assertTrue(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_INDICATORS, node("Индикаторы")
        ))
        assertFalse(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_WATCHLIST, node("Watchlist manager settings")
        ))
    }

    @Test fun mt5TabByViewIdWorksWithoutMatchingApplicationPackage() {
        assertTrue(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_QUOTES_TAB,
            node(viewId = "net.metaquotes.metatrader5:id/tab_quotes")
        ))
        assertFalse(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_POSITIONS_TAB,
            node(viewId = "net.metaquotes.metatrader5:id/account_balance")
        ))
    }

    @Test fun disabledOrInvisibleNodesCannotBeSelected() {
        assertFalse(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_POSITIONS_TAB, node("Trade", enabled = false)
        ))
        assertFalse(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_POSITIONS_TAB, node("Trade", visible = false)
        ))
    }

    @Test fun neverUsesBuySellCloseOrderOrRealDemoAsNavigationButton() {
        for (text in listOf("Buy", "Sell", "New Order", "Close Position",
            "Deposit", "Real Account", "Demo Account", "Cancel Order")) {
            for (action in FusionNavigationAction.values()) {
                assertFalse("$text accidentally matched $action", FusionSemanticControl.matches(action, node(text)))
            }
        }
    }

    @Test fun adDismissalRequiresExplicitAdControl() {
        val action = FusionNavigationAction.DISMISS_TV_AD
        assertTrue(FusionSemanticControl.matches(action, node(description = "Close advertisement")))
        assertTrue(FusionSemanticControl.matches(action, node("Закрыть рекламу")))
        assertFalse(FusionSemanticControl.matches(action, node("Close")))
        assertFalse(FusionSemanticControl.matches(action, node("Skip")))
        assertFalse(FusionSemanticControl.matches(action, node("Skip ad", enabled = false)))
    }

    @Test fun indicatorLabelDoesNotMatchTradeLabel() {
        assertTrue(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_INDICATORS, node(description = "Indicators")
        ))
        assertFalse(FusionSemanticControl.matches(
            FusionNavigationAction.OPEN_POSITIONS_TAB, node(description = "Indicators")
        ))
    }
}

package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionChartControlLocatorTest {
    private fun c(
        text: String,
        app: FusionApp = FusionApp.TRADING_VIEW,
        zone: FusionChartControlZone = FusionChartControlZone.PRICE_SCALE
    ) = FusionChartControlCandidate(
        text,null,app,zone,true,true,true,checkable=true,checked=false
    )

    @Test fun autoOnPriceScaleIsValidInTradingViewOnly() {
        val result = FusionChartControlLocator.select(
            FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE,
            listOf(c("Auto"), c("Trading", zone=FusionChartControlZone.OTHER))
        )
        assertEquals(FusionChartControlStatus.FOUND, result.status)
        assertEquals(0, result.index)
    }

    @Test fun autotradingSwitchCannotMatchScaleControl() {
        val result = FusionChartControlLocator.select(
            FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE,
            listOf(c("Auto trading", zone=FusionChartControlZone.PRICE_SCALE),
                c("Auto", zone=FusionChartControlZone.OTHER))
        )
        assertEquals(FusionChartControlStatus.MISSING, result.status)
    }

    @Test fun mt5UsesItsOwnChartMenuNotTradingviewControl() {
        val result = FusionChartControlLocator.select(
            FusionChartFitAction.RESTORE_MT5_PRICE_SCALE,
            listOf(c("Auto scale", FusionApp.META_TRADER_5,
                FusionChartControlZone.CHART_CONTEXT_MENU))
        )
        assertEquals(FusionChartControlStatus.FOUND, result.status)
    }

    @Test fun missingOrDuplicateControlsNeverCauseBlindClick() {
        val app = FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE
        assertEquals(FusionChartControlStatus.MISSING,
            FusionChartControlLocator.select(app, emptyList()).status)
        assertEquals(FusionChartControlStatus.AMBIGUOUS,
            FusionChartControlLocator.select(app, listOf(c("Auto"),c("Auto"))).status)
    }

    @Test fun chartPanOrPinchActionsAreNotMisrepresentedAsButtons() {
        val buttons = listOf(c("Buy"),c("Sell"),c("Reset"),c("Auto"),c("Chart"))
        for (action in listOf(
            FusionChartFitAction.ZOOM_OUT_HORIZONTAL,
            FusionChartFitAction.ZOOM_IN_HORIZONTAL,
            FusionChartFitAction.PAN_TO_LATEST_CANDLE
        )) {
            assertEquals(FusionChartControlStatus.MISSING,
                FusionChartControlLocator.select(action, buttons).status)
        }
    }

    @Test fun alreadyEnabledOrUnknownAutoToggleIsNeverPressed() {
        val off = c("Auto")
        val on = off.copy(checked=true)
        val unknown = off.copy(checked=null)
        val noCheck = off.copy(checkable=false)
        for (item in listOf(on,unknown,noCheck)) {
            assertEquals(FusionChartControlStatus.MISSING,
                FusionChartControlLocator.select(
                    FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE,
                    listOf(item)
                ).status)
        }
    }

    @Test fun autotradingContextDisqualifiesEvenAnOffToggle() {
        val deceptive = c("Auto").copy(contextLabels=listOf("One Click Trading"))
        assertEquals(FusionChartControlStatus.MISSING,
            FusionChartControlLocator.select(
                FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE,
                listOf(deceptive)
            ).status)
    }
}

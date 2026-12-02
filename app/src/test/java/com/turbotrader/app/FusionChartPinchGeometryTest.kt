package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionChartPinchGeometryTest {
    private val plot = FusionScreenRect(25, 120, 625, 670)

    @Test fun zoomInExpandsTwoFingersInwardToOutward() {
        val plan = FusionChartPinchGeometry.propose(
            FusionChartFitAction.ZOOM_IN_HORIZONTAL, plot
        )!!
        assertTrue(plan.firstFinger.to.x < plan.firstFinger.from.x)
        assertTrue(plan.secondFinger.to.x > plan.secondFinger.from.x)
        assertEquals(300L, plan.durationMs)
    }

    @Test fun zoomOutPinchesTwoFingersTogether() {
        val plan = FusionChartPinchGeometry.propose(
            FusionChartFitAction.ZOOM_OUT_HORIZONTAL, plot
        )!!
        assertTrue(plan.firstFinger.to.x > plan.firstFinger.from.x)
        assertTrue(plan.secondFinger.to.x < plan.secondFinger.from.x)
    }

    @Test fun noTouchOutsidePlotOrNearTopBottomBars() {
        for (action in listOf(FusionChartFitAction.ZOOM_IN_HORIZONTAL,
            FusionChartFitAction.ZOOM_OUT_HORIZONTAL)) {
            val p = FusionChartPinchGeometry.propose(action, plot)!!
            val points = listOf(p.firstFinger.from,p.firstFinger.to,
                p.secondFinger.from,p.secondFinger.to)
            assertTrue(points.all { it.x in plot.left until plot.right })
            assertTrue(points.all { it.y in plot.top until plot.bottom })
            assertTrue(points.all { it.y > plot.top + plot.height / 3 })
        }
    }

    @Test fun keyboardOrOverlayCrossingGestureIsRejected() {
        val blocked = FusionScreenRect(250, 350, 425, 530)
        assertNull(FusionChartPinchGeometry.propose(
            FusionChartFitAction.ZOOM_IN_HORIZONTAL, plot, listOf(blocked)))
    }

    @Test fun tinyOrInvalidPlotCannotBeTouched() {
        assertNull(FusionChartPinchGeometry.propose(
            FusionChartFitAction.ZOOM_IN_HORIZONTAL,
            FusionScreenRect(0, 0, 100, 75)))
    }

    @Test fun scaleResetAndPanAreNotBlindPinchGestures() {
        for (action in listOf(
            FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE,
            FusionChartFitAction.RESET_TRADINGVIEW_PRICE_SCALE,
            FusionChartFitAction.RESTORE_MT5_PRICE_SCALE,
            FusionChartFitAction.PAN_TO_LATEST_CANDLE,
            FusionChartFitAction.NONE
        )) {
            assertNull(FusionChartPinchGeometry.propose(action, plot))
        }
    }
}

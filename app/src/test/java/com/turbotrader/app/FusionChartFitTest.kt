package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionChartFitTest {
    private val t = 10_000L
    private fun chartProof(symbol:String="XAUUSD",at:Long=t,frame:Long=41L) =
        FusionTvChartSourceProof.fromObservedChartLabels("OANDA",symbol,frame,7,at,true)!!
    private fun v(
        app: FusionApp = FusionApp.TRADING_VIEW,
        symbol: String = "XAUUSD",
        plot: FusionScreenRect = FusionScreenRect(0, 0, 600, 400),
        count: Int = 70,
        firstX: Int? = 15,
        lastX: Int? = 550,
        topY: Int? = 60,
        bottomY: Int? = 340,
        auto: Boolean? = null,
        measuredAt: Long = t,
        proof: FusionTvChartSourceProof? =
            chartProof()
    ) = FusionChartViewport(
        app, symbol, "M5", plot, count, firstX, lastX,
        topY, bottomY, true, true, auto, proof, measuredAt,
        realtimeEdgeVisible = true,
        frameId = 41L,
        clippedTop = false,
        clippedBottom = false,
        occluded = false
    )

    @Test fun readableOandaGoldChartRequiresNoAdjustment() {
        val r = FusionChartFitPlanner.assess(v(), t + 200)
        assertEquals(FusionChartFitStatus.READY, r.status)
        assertEquals(FusionChartFitAction.NONE, r.action)
        assertTrue(r.qualityScore >= 90)
    }

    @Test fun tradingViewAutoScaleIsPreferredWhenItIsOff() {
        val r = FusionChartFitPlanner.assess(v(auto=false), t + 200)
        assertEquals(FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE, r.action)
    }

    @Test fun clippedPriceRangeRequiresResetInsteadOfGuessingPriceValues() {
        val r = FusionChartFitPlanner.assess(v(topY=3), t + 200)
        assertEquals(FusionChartFitAction.RESET_TRADINGVIEW_PRICE_SCALE, r.action)
    }

    @Test fun mt5UsesDifferentScaleAdjustmentAndDoesNotNeedOandaProof() {
        val r = FusionChartFitPlanner.assess(v(app=FusionApp.META_TRADER_5,
            topY=3, proof=null), t + 200)
        assertEquals(FusionChartFitAction.RESTORE_MT5_PRICE_SCALE, r.action)
    }

    @Test fun excessiveCrowdedCandlesPromptsHorizontalZoomIn() {
        val r = FusionChartFitPlanner.assess(v(count=150), t + 200)
        assertEquals(FusionChartFitAction.ZOOM_IN_HORIZONTAL, r.action)
    }

    @Test fun tooFewCandlesPromptsHorizontalZoomOut() {
        val r = FusionChartFitPlanner.assess(v(count=18), t + 200)
        assertEquals(FusionChartFitAction.ZOOM_OUT_HORIZONTAL, r.action)
    }

    @Test fun displacedLastCandlePromptsPanToLatest() {
        val r = FusionChartFitPlanner.assess(v(lastX=280), t + 200)
        assertEquals(FusionChartFitAction.PAN_TO_LATEST_CANDLE, r.action)
    }

    @Test fun missingCandlesMustNotTriggerBlindPinchGesture() {
        val r = FusionChartFitPlanner.assess(v(firstX=null, lastX=null), t + 200)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE, r.status)
        assertEquals(FusionChartFitAction.NONE, r.action)
    }

    @Test fun missingScaleLabelsCannotBeAssumedUsable() {
        val input = v().copy(priceScaleLabelsVisible=false)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,
            FusionChartFitPlanner.assess(input, t + 200).status)
    }

    @Test fun otherBrokerChartIsNeverCalibratedAsOanda() {
        val wrong = v(proof=chartProof(symbol="EURUSD"))
        val r = FusionChartFitPlanner.assess(wrong, t + 100)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE, r.status)
        assertEquals("oanda-chart-source-unverified", r.reason)
    }

    @Test fun staleOrUnconfirmedChartIsNotAdjusted() {
        val old = v(measuredAt=t-2_000)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,
            FusionChartFitPlanner.assess(old, t+100).status)
        val unknown = v().copy(chartAndSymbolConfirmed=false)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,
            FusionChartFitPlanner.assess(unknown, t+100).status)
    }

    @Test fun adaptationWorksAcrossNarrowAndWideDisplayBounds() {
        val narrow = v(plot=FusionScreenRect(10, 40, 330, 520),
            count=37, firstX=16, lastX=315, topY=100, bottomY=455)
        val wide = v(plot=FusionScreenRect(10, 40, 1010, 520),
            count=90, firstX=20, lastX=930, topY=100, bottomY=455)
        assertEquals(FusionChartFitStatus.READY,
            FusionChartFitPlanner.assess(narrow, t+100).status)
        assertEquals(FusionChartFitStatus.READY,
            FusionChartFitPlanner.assess(wide, t+100).status)
    }

    @Test fun adjustmentRequiresNewScreenshotAfterTap() {
        val session = FusionChartFitSession()
        val before = v(topY=2)
        val plan = session.next(before, t+100)
        assertEquals(FusionChartFitStatus.ADJUST, plan.status)
        assertTrue(session.markAdjustmentDispatched(plan.action, t+200))
        assertFalse(session.markAdjustmentDispatched(plan.action, t+250))
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,
            session.next(before, t+300).status)
        val after = v(measuredAt=t+400, proof=chartProof(at=t+400,frame=42L)).copy(frameId=42L)
        assertEquals(FusionChartFitStatus.READY,
            session.next(after, t+500).status)
    }

    @Test fun failureToImproveChartStopsRepeatedGestures() {
        val session = FusionChartFitSession()
        val before = v(topY=3)
        val plan = session.next(before, t+100)
        assertTrue(session.markAdjustmentDispatched(plan.action, t+200))
        val notBetter = v(topY=3, measuredAt=t+400,
            proof=chartProof(at=t+400,frame=42L)).copy(frameId=42L)
        val r = session.next(notBetter, t+500)
        assertEquals(FusionChartFitStatus.UNAVAILABLE, r.status)
        assertEquals("adjustment-not-improving-need-device-review", r.reason)
    }

    @Test fun neverTouchesTradeOrAccountSettings() {
        val values = FusionChartFitAction.values().map { it.name }
        assertTrue(values.none { name ->
            listOf("TRADE", "LOT", "ACCOUNT", "DEMO", "REAL", "ORDER", "BUY", "SELL")
                .any { name.contains(it) }
        })
    }

    @Test fun candleClippedOutsidePlotRequestsResetInsteadOfWaitingForever() {
        assertEquals(FusionChartFitAction.RESET_TRADINGVIEW_PRICE_SCALE,
            FusionChartFitPlanner.assess(v(bottomY=400), t+200).action)
        assertEquals(FusionChartFitAction.RESET_TRADINGVIEW_PRICE_SCALE,
            FusionChartFitPlanner.assess(v(bottomY=null).copy(clippedBottom=true), t+200).action)
    }

    @Test fun historicalChartNeverQualifiesAsRealtimeReady() {
        val history = v().copy(realtimeEdgeVisible=false)
        assertEquals(FusionChartFitAction.PAN_TO_LATEST_CANDLE,
            FusionChartFitPlanner.assess(history,t+100).action)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,
            FusionChartFitPlanner.assess(v().copy(realtimeEdgeVisible=null),t+100).status)
    }

    @Test fun autoScaleMayOnlyBeToggledOncePerCalibrationSession() {
        val session = FusionChartFitSession()
        val initial = v(auto=false)
        val first = session.next(initial, t+100)
        assertEquals(FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE,first.action)
        assertTrue(session.markAdjustmentDispatched(first.action,t+200))
        val after = initial.copy(measuredAtMs=t+450,visibleCandleCount=50,
            tradingViewSourceProof=chartProof(at=t+450,frame=42L), frameId=42L)
        val again = session.next(after,t+500)
        assertEquals(FusionChartFitStatus.UNAVAILABLE,again.status)
        assertEquals("auto-scale-toggle-requires-independent-state-verification",again.reason)
    }

    @Test fun calibrationIdentityMismatchOnNextTimeframeAborts() {
        val session = FusionChartFitSession()
        val init = v(topY=3)
        val first = session.next(init,t+100)
        assertTrue(session.markAdjustmentDispatched(first.action,t+200))
        val different = v(measuredAt=t+450).copy(timeframe="M15",
            tradingViewSourceProof=chartProof(at=t+450,frame=42L), frameId=42L)
        val result = session.next(different,t+500)
        assertEquals(FusionChartFitStatus.UNAVAILABLE,result.status)
        assertEquals("chart-identity-changed-after-adjustment",result.reason)
    }

    @Test fun unknownOcclusionCannotReturnReadyEvenForLegibleChart() {
        val model = v().copy(occluded = null)
        val decision = FusionChartFitPlanner.assess(model,t+100)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,decision.status)
        assertEquals("chart-occlusion-unverified",decision.reason)
    }

    @Test fun overlayOnChartBlocksAllChartAdjustments() {
        val overlay = v(auto=false).copy(occluded = true)
        val decision = FusionChartFitPlanner.assess(overlay,t+100)
        assertEquals(FusionChartFitAction.NONE,decision.action)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,decision.status)
    }

    @Test fun unmeasuredClippingIsNeverAssumedAbsent() {
        val chart = v().copy(clippedTop = null)
        assertEquals("chart-clipping-unverified",
            FusionChartFitPlanner.assess(chart,t+100).reason)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,
            FusionChartFitPlanner.assess(v().copy(clippedBottom=null),t+100).status)
    }

    @Test fun mt5AutoScaleMayOnlyBeToggledOncePerCalibrationSession() {
        val session=FusionChartFitSession()
        val clipped=v(app=FusionApp.META_TRADER_5,topY=3,proof=null)
        val first=session.next(clipped,t+100)
        assertEquals(FusionChartFitAction.RESTORE_MT5_PRICE_SCALE,first.action)
        assertTrue(session.markAdjustmentDispatched(first.action,t+200))
        val nextFrame=clipped.copy(measuredAtMs=t+450,frameId=42L,
            visibleCandleCount=55)
        val second=session.next(nextFrame,t+500)
        assertEquals(FusionChartFitStatus.UNAVAILABLE,second.status)
        assertEquals("auto-scale-toggle-requires-independent-state-verification",
            second.reason)
    }

    @Test fun staleFrameAfterChartGestureDoesNotAuthorizeNextAction() {
        val session=FusionChartFitSession()
        val clipped=v(topY=3)
        val first=session.next(clipped,t+100)
        assertTrue(session.markAdjustmentDispatched(first.action,t+200))
        val recycled=clipped.copy(measuredAtMs=t+450,frameId=41L)
        val result=session.next(recycled,t+500)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,result.status)
        assertEquals("awaiting-different-frame-after-adjustment",result.reason)
    }

    @Test fun initiallyMissingOandaHeaderDoesNotPermanentlyBindWrongIdentity() {
        val session=FusionChartFitSession()
        val loading=v().copy(tradingViewSourceProof=null)
        val wait=session.next(loading,t+100)
        assertEquals(FusionChartFitStatus.WAIT_FOR_EVIDENCE,wait.status)
        val verified=v()
        assertEquals(FusionChartFitStatus.READY,session.next(verified,t+200).status)
    }

    @Test fun missingChartControlDoesNotCountAsUnsuccessfulAdjustment() {
        val session=FusionChartFitSession()
        val clipped=v(topY=3)
        val first=session.next(clipped,t+100)
        assertEquals(FusionChartFitStatus.ADJUST,first.status)
        // No call to markAdjustmentDispatched: the command wasn't executed.
        val same=session.next(clipped,t+200)
        assertEquals(FusionChartFitStatus.ADJUST,same.status)
        assertEquals(first.action,same.action)
    }
}

package com.turbotrader.app

/**
 * Measures how legible a TV or MT5 candlestick chart is for a screen agent.
 * This is a PURE decision engine, NOT an Android gesture executor. Measurements
 * must come from actual window-only screenshots, not guessed pixel positions.
 *
 * Chart tuning is allowed by the user; account settings, order parameters,
 * broker risk controls and trading preferences are never changed here.
 */
internal data class FusionChartViewport(
    val app: FusionApp,
    val baseSymbol: String,
    val timeframe: String,
    val plot: FusionScreenRect,
    val visibleCandleCount: Int,
    val firstCandleX: Int?,
    val lastCandleX: Int?,
    val highestVisiblePriceY: Int?,
    val lowestVisiblePriceY: Int?,
    val priceScaleLabelsVisible: Boolean,
    val chartAndSymbolConfirmed: Boolean,
    /** If the actual chart exposes the Auto scale state, reflect it here. */
    val autoScaleEnabled: Boolean? = null,
    /** TradingView must prove OANDA:SYMBOL, not an unrelated provider's chart. */
    val tradingViewSourceProof: FusionTvChartSourceProof? = null,
    /** Last physical screenshot read, using elapsedRealtime for UI freshness. */
    val measuredAtMs: Long,
    /** Explicit clipping from image analyzer, never inferred from text. */
    val clippedTop: Boolean? = null,
    val clippedBottom: Boolean? = null,
    /** True only with observed current/realtime chart edge (not last visible historical candle). */
    val realtimeEdgeVisible: Boolean? = null,
    /** Must equal the TV source proof's observation frame. */
    val frameId: Long? = null,
    /** Actual screenshot analyzer: null means overlay/occlusion not assessed. */
    val occluded: Boolean? = null
)

internal enum class FusionChartFitStatus {
    READY, ADJUST, WAIT_FOR_EVIDENCE, UNAVAILABLE
}

internal enum class FusionChartFitAction {
    NONE,
    ENABLE_TRADINGVIEW_AUTO_SCALE,
    RESET_TRADINGVIEW_PRICE_SCALE,
    RESTORE_MT5_PRICE_SCALE,
    ZOOM_OUT_HORIZONTAL,
    ZOOM_IN_HORIZONTAL,
    PAN_TO_LATEST_CANDLE
}

internal data class FusionChartFitDecision(
    val status: FusionChartFitStatus,
    val action: FusionChartFitAction,
    val qualityScore: Int,
    val reason: String,
    val measuredAtMs: Long,
    val frameId: Long? = null
)

/**
 * Plan one chart adjustment at a time. No baked-in POCO C65 coordinates.
 * UI-specific controls/gestures must be independently verified and the
 * post-action viewport must be measured again before continuing.
 */
internal object FusionChartFitPlanner {
    fun assess(
        v: FusionChartViewport,
        nowMs: Long
    ): FusionChartFitDecision {
        fun no(status: FusionChartFitStatus, reason: String) =
            FusionChartFitDecision(status, FusionChartFitAction.NONE, 0, reason, v.measuredAtMs, v.frameId)
        if (v.app != FusionApp.TRADING_VIEW && v.app != FusionApp.META_TRADER_5)
            return no(FusionChartFitStatus.UNAVAILABLE, "wrong-app")
        if (!v.chartAndSymbolConfirmed || v.baseSymbol.isBlank() || v.timeframe.isBlank())
            return no(FusionChartFitStatus.WAIT_FOR_EVIDENCE, "chart-identity-unconfirmed")
        if (nowMs < v.measuredAtMs || nowMs - v.measuredAtMs > 1_500L)
            return no(FusionChartFitStatus.WAIT_FOR_EVIDENCE, "stale-chart-measurement")
        if (v.app == FusionApp.TRADING_VIEW &&
            v.tradingViewSourceProof?.matches(v.baseSymbol, v.frameId, v.measuredAtMs) != true)
            return no(FusionChartFitStatus.WAIT_FOR_EVIDENCE, "oanda-chart-source-unverified")
        if (!v.plot.valid || v.plot.width < 120 || v.plot.height < 100 ||
            v.visibleCandleCount < 0)
            return no(FusionChartFitStatus.WAIT_FOR_EVIDENCE, "invalid-or-small-plot")

        // Unknown overlay/IME/advertisement visibility is NOT proof of a clear
        // chart. No chart adjustment or READY while a visual obstruction exists.
        if (v.occluded != false)
            return no(FusionChartFitStatus.WAIT_FOR_EVIDENCE, "chart-occlusion-unverified")
        // Do not infer "no clipping" from omitted analyzer fields.
        if (v.clippedTop == null || v.clippedBottom == null)
            return no(FusionChartFitStatus.WAIT_FOR_EVIDENCE, "chart-clipping-unverified")

        // Deliberately use proportions and dynamically scale horizontal candle
        // density, rather than fixed smartphone coordinates or screen size.
        val w = v.plot.width.toDouble()
        val h = v.plot.height.toDouble()
        val desiredCount = (w / 8.0).toInt().coerceIn(28, 90)
        val minCount = (desiredCount * 0.55).toInt().coerceAtLeast(15)
        val maxCount = (desiredCount * 1.45).toInt().coerceAtLeast(44)

        val highY = v.highestVisiblePriceY
        val lowY = v.lowestVisiblePriceY
        val candleAreaKnown = highY != null && lowY != null &&
            highY in v.plot.top until v.plot.bottom &&
            lowY in v.plot.top until v.plot.bottom && highY <= lowY

        val topMargin = if (candleAreaKnown) (highY!! - v.plot.top) / h else 0.0
        val bottomMargin = if (candleAreaKnown) (v.plot.bottom - 1 - lowY!!) / h else 0.0
        val candleZoneComfortable = candleAreaKnown &&
            topMargin >= 0.06 && bottomMargin >= 0.06

        val first = v.firstCandleX
        val last = v.lastCandleX
        val horizontalDataValid = first != null && last != null &&
            first in v.plot.left until v.plot.right &&
            last in v.plot.left until v.plot.right && first < last
        val latestInView = horizontalDataValid &&
            (last!! - v.plot.left) / w >= 0.58 &&
            (last - v.plot.left) / w <= 0.97

        val countQuality = when {
            v.visibleCandleCount in minCount..maxCount -> 25
            v.visibleCandleCount > 0 -> 8
            else -> 0
        }
        val score = (if (candleAreaKnown) 20 else 0) +
            (if (candleZoneComfortable) 20 else 0) +
            countQuality +
            (if (latestInView) 25 else 0) +
            (if (v.priceScaleLabelsVisible) 10 else 0)

        fun adjust(action: FusionChartFitAction, reason: String) =
            FusionChartFitDecision(FusionChartFitStatus.ADJUST, action, score, reason, v.measuredAtMs, v.frameId)

        val clippedAtPlotEdge = v.clippedTop == true || v.clippedBottom == true ||
            (highY != null && highY <= v.plot.top) ||
            (lowY != null && lowY >= v.plot.bottom - 1)
        if (clippedAtPlotEdge && v.visibleCandleCount > 0 && v.priceScaleLabelsVisible) {
            val action = if (v.app == FusionApp.TRADING_VIEW)
                FusionChartFitAction.RESET_TRADINGVIEW_PRICE_SCALE
            else FusionChartFitAction.RESTORE_MT5_PRICE_SCALE
            return adjust(action, "price-range-clipped-at-plot-edge")
        }

        if (!candleAreaKnown || !horizontalDataValid || v.visibleCandleCount == 0 ||
            !v.priceScaleLabelsVisible)
            return no(FusionChartFitStatus.WAIT_FOR_EVIDENCE, "candles-or-price-scale-not-visible")

        if (v.app == FusionApp.TRADING_VIEW && v.autoScaleEnabled == false) {
            return adjust(
                FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE,
                "tradingview-price-scale-auto-is-off"
            )
        }

        if (!candleZoneComfortable) {
            val action = if (v.app == FusionApp.TRADING_VIEW)
                FusionChartFitAction.RESET_TRADINGVIEW_PRICE_SCALE
            else FusionChartFitAction.RESTORE_MT5_PRICE_SCALE
            return adjust(action, "price-range-clipped-adjust-vertical-scale")
        }

        if (v.realtimeEdgeVisible == null) return no(
            FusionChartFitStatus.WAIT_FOR_EVIDENCE, "realtime-edge-unproven"
        )
        if (v.realtimeEdgeVisible == false) return adjust(
            FusionChartFitAction.PAN_TO_LATEST_CANDLE,
            "chart-scrolled-into-history"
        )
        if (!latestInView) return adjust(
            FusionChartFitAction.PAN_TO_LATEST_CANDLE, "last-candle-not-in-comfortable-right-zone"
        )

        if (v.visibleCandleCount < minCount) return adjust(
            FusionChartFitAction.ZOOM_OUT_HORIZONTAL, "too-few-candles-expand-time-range"
        )
        if (v.visibleCandleCount > maxCount) return adjust(
            FusionChartFitAction.ZOOM_IN_HORIZONTAL, "crowded-candles-improve-legibility"
        )

        return FusionChartFitDecision(
            FusionChartFitStatus.READY, FusionChartFitAction.NONE, score,
            "chart-readable-for-visual-scanning", v.measuredAtMs, v.frameId
        )
    }
}

/**
 * Bounded, evidence-driven calibration session. Any adjustment is merely a
 * suggestion until a separate Android adapter verifies a matching UI control.
 * The maxCorrections value is an ANR/gesture-loop guard, NOT a trading quota.
 */
internal class FusionChartFitSession(
    val maxCorrections: Int = 4
) {
    init { require(maxCorrections > 0) }

    private var lastCandidate: FusionChartFitDecision? = null
    private var lastDispatched: FusionChartFitDecision? = null
    private var lastDispatchedFrameId: Long? = null
    private var awaitingNewFrameSinceMs: Long? = null
    private var corrections = 0
    private var closed = false
    private var boundChartIdentity: String? = null
    private val dispatchedAutoToggles = mutableSetOf<FusionChartFitAction>()
    private val toggleActions = setOf(
        FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE,
        FusionChartFitAction.RESTORE_MT5_PRICE_SCALE
    )

    private fun chartIdentity(view: FusionChartViewport): String =
        view.app.name + "|" + view.baseSymbol + "|" + view.timeframe + "|" +
            (view.tradingViewSourceProof?.chartFullTicker ?: "")

    fun next(view: FusionChartViewport, nowMs: Long): FusionChartFitDecision {
        fun blocked(reason: String) = FusionChartFitDecision(
            FusionChartFitStatus.UNAVAILABLE, FusionChartFitAction.NONE, 0, reason, nowMs
        )
        if (closed) return blocked("calibration-session-ended")
        val identity = chartIdentity(view)
        // Do not bind to an unverified/loading chart. OANDA header proof
        // may appear in a later observation, with no actual chart change.
        if (boundChartIdentity != null && boundChartIdentity != identity) {
            closed = true
            return blocked("chart-identity-changed-after-adjustment")
        }
        val awaiting = awaitingNewFrameSinceMs
        if (awaiting != null) {
            if (view.measuredAtMs < awaiting + 150L ||
                view.frameId == null || view.frameId == lastDispatchedFrameId) {
                return FusionChartFitDecision(
                    FusionChartFitStatus.WAIT_FOR_EVIDENCE,
                    FusionChartFitAction.NONE, 0,
                    "awaiting-different-frame-after-adjustment", view.measuredAtMs, view.frameId
                )
            }
            awaitingNewFrameSinceMs = null
        }
        val decision = FusionChartFitPlanner.assess(view, nowMs)
        if (decision.status == FusionChartFitStatus.READY) {
            closed = true
            return decision
        }
        if (decision.status != FusionChartFitStatus.ADJUST) return decision
        if (boundChartIdentity == null) boundChartIdentity = identity
        if (decision.action in toggleActions &&
            decision.action in dispatchedAutoToggles) {
            closed = true
            return blocked("auto-scale-toggle-requires-independent-state-verification")
        }
        if (corrections >= maxCorrections) {
            closed = true
            return blocked("chart-adjustments-not-converging")
        }
        val prev = lastDispatched
        if (prev != null && decision.action == prev.action &&
            decision.qualityScore <= prev.qualityScore) {
            closed = true
            return blocked("adjustment-not-improving-need-device-review")
        }
        lastCandidate = decision
        return decision
    }

    /** Call ONLY after the suggested UI adjustment was actually dispatched. */
    fun markAdjustmentDispatched(action: FusionChartFitAction, sentAtMs: Long): Boolean {
        val latest = lastCandidate ?: return false
        if (closed || awaitingNewFrameSinceMs != null ||
            action == FusionChartFitAction.NONE ||
            action != latest.action || sentAtMs < latest.measuredAtMs) return false
        // The dispatched gesture is recorded exactly once, including
        // the actual screenshot frame that led to the decision.
        if (latest.frameId == null) return false
        corrections++
        lastDispatched = latest
        lastDispatchedFrameId = latest.frameId
        if (action in toggleActions) dispatchedAutoToggles.add(action)
        awaitingNewFrameSinceMs = sentAtMs
        return true
    }
}

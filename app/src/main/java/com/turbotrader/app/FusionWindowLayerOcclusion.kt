package com.turbotrader.app

/**
 * Accessibility-visible window Z-order, recorded from service.windows.
 *
 * Window-only screenshots intentionally omit IME, notification panels,
 * and our own floating overlay. A clean bitmap is NOT proof that the actual
 * touch surface is unobstructed. This is an additional evidence channel.
 *
 * NO trade/order/account permissions or quotas are managed by this class.
 */
internal data class FusionWindowLayer(
    val windowId: Int,
    val layer: Int,
    val bounds: FusionScreenRect
)
internal data class FusionWindowLayerSnapshot(
    val targetWindowId: Int,
    val observedAtMs: Long,
    val layers: List<FusionWindowLayer>,
    /** False when service.windows failed or the target window was absent. */
    val complete: Boolean
)
internal enum class FusionObstruction {
    /** Actual reported upper window intersects the chart plot. */
    OBSTRUCTED,
    /** No overlap among windows returned by Accessibility (NOT a device guarantee). */
    NO_REPORTED_OBSTRUCTION,
    /** Window layers were unavailable, stale, or ambiguous. */
    UNKNOWN
}

internal object FusionWindowLayerOcclusion {
    fun evaluate(
        snapshot: FusionWindowLayerSnapshot?,
        chartPlotOnScreen: FusionScreenRect,
        nowMs: Long,
        maxAgeMs: Long = 1_500L
    ): FusionObstruction {
        if (snapshot == null || !snapshot.complete ||
            !chartPlotOnScreen.valid || maxAgeMs <= 0L ||
            nowMs < snapshot.observedAtMs ||
            nowMs - snapshot.observedAtMs > maxAgeMs) return FusionObstruction.UNKNOWN
        val targets = snapshot.layers.filter { it.windowId == snapshot.targetWindowId }
        if (targets.size != 1 || !targets.single().bounds.valid) return FusionObstruction.UNKNOWN
        val target = targets.single()
        if (!contains(target.bounds, chartPlotOnScreen)) return FusionObstruction.UNKNOWN
        val others = snapshot.layers.filter { it.windowId != target.windowId }
        if (others.any { !it.bounds.valid }) return FusionObstruction.UNKNOWN
        // Equal-layer windows have ambiguous depth, so do not assume clear.
        if (others.any { it.layer == target.layer &&
                intersects(it.bounds, chartPlotOnScreen) }) return FusionObstruction.UNKNOWN
        if (others.any { it.layer > target.layer &&
                intersects(it.bounds, chartPlotOnScreen) })
            return FusionObstruction.OBSTRUCTED
        return FusionObstruction.NO_REPORTED_OBSTRUCTION
    }

    private fun contains(outer: FusionScreenRect, inner: FusionScreenRect): Boolean =
        outer.left <= inner.left && outer.top <= inner.top &&
            outer.right >= inner.right && outer.bottom >= inner.bottom

    private fun intersects(a: FusionScreenRect, b: FusionScreenRect): Boolean =
        a.left < b.right && a.right > b.left &&
            a.top < b.bottom && a.bottom > b.top
}


/**
 * The app-owned floating overlay is drawn through a separate mechanism and
 * may be absent from Accessibility's returned window list. Therefore
 * "NO_REPORTED_OBSTRUCTION" alone is insufficient to set occluded=false.
 * The overlay controller/geometry analyzer must independently confirm clear.
 */
internal object FusionChartObstructionGate {
    fun chartOccluded(
        layers: FusionObstruction,
        ownOverlayKnownClear: Boolean?
    ): Boolean? = when (layers) {
        FusionObstruction.OBSTRUCTED -> true
        FusionObstruction.UNKNOWN -> null
        FusionObstruction.NO_REPORTED_OBSTRUCTION ->
            if (ownOverlayKnownClear == true) false else null
    }
}

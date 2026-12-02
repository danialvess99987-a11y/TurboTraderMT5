package com.turbotrader.app

/**
 * Relative two-finger chart pinch geometry. Caller MUST obtain real chart
 * plot bounds from a verified window screenshot (not the overall display).
 *
 * This is a proposed gesture, not a UI action. Never apply while an MT5 order
 * ticket, financial confirmation, keyboard, or TradingView trading panel is
 * active. The consuming Android adapter must re-check the foreground window.
 */
internal data class FusionTouchPoint(val x: Int, val y: Int)
internal data class FusionTouchLine(
    val from: FusionTouchPoint,
    val to: FusionTouchPoint
)
internal data class FusionChartPinchPlan(
    val action: FusionChartFitAction,
    val firstFinger: FusionTouchLine,
    val secondFinger: FusionTouchLine,
    val durationMs: Long,
    val plot: FusionScreenRect
)

internal object FusionChartPinchGeometry {
    fun propose(
        action: FusionChartFitAction,
        plot: FusionScreenRect,
        obstructed: List<FusionScreenRect> = emptyList()
    ): FusionChartPinchPlan? {
        if (action != FusionChartFitAction.ZOOM_IN_HORIZONTAL &&
            action != FusionChartFitAction.ZOOM_OUT_HORIZONTAL) return null
        if (!plot.valid || plot.width < 200 || plot.height < 140) return null

        // Keep all gesture endpoints inside 18%-82% plot width, away from
        // price scale, toolbar, and trading buttons.
        val middleX = plot.left + plot.width / 2
        val middleY = plot.top + (plot.height * 0.55).toInt()
        val near = (plot.width * 0.075).toInt().coerceAtLeast(16)
        val far = (plot.width * 0.23).toInt().coerceAtLeast(45)
        val startHalf = if (action == FusionChartFitAction.ZOOM_IN_HORIZONTAL) near else far
        val endHalf = if (action == FusionChartFitAction.ZOOM_IN_HORIZONTAL) far else near
        val f1 = FusionTouchLine(
            FusionTouchPoint(middleX - startHalf, middleY),
            FusionTouchPoint(middleX - endHalf, middleY)
        )
        val f2 = FusionTouchLine(
            FusionTouchPoint(middleX + startHalf, middleY),
            FusionTouchPoint(middleX + endHalf, middleY)
        )
        val points = listOf(f1.from, f1.to, f2.from, f2.to)
        val minX = plot.left + (plot.width * 0.12).toInt()
        val maxX = plot.right - (plot.width * 0.12).toInt()
        if (points.any { it.x !in minX..maxX || it.y !in plot.top until plot.bottom })
            return null

        // Avoid finger strokes crossing any known protected popup/overlay
        // rectangle, using conservative enclosing segment boxes.
        val fingerBounds = listOf(f1, f2).map {
            FusionScreenRect(
                minOf(it.from.x, it.to.x), middleY - 8,
                maxOf(it.from.x, it.to.x) + 1, middleY + 9
            )
        }
        if (obstructed.any { o -> fingerBounds.any { f -> intersects(o, f) } }) return null
        return FusionChartPinchPlan(action, f1, f2, 300L, plot)
    }

    private fun intersects(a: FusionScreenRect, b: FusionScreenRect): Boolean =
        a.valid && b.valid && a.left < b.right && b.left < a.right &&
            a.top < b.bottom && b.top < a.bottom
}

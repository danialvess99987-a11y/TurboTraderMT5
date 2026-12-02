package com.turbotrader.app

/** Only calibrated, unscaled window pixels are permitted for touch dispatch.
 * A window screenshot can be clear while the actual display is obstructed. */
internal object FusionInspectionTouchGate {
    fun point(frame: FusionChartInspectionFrame, command: FusionChartInspectionCommand,
              width: Int, height: Int, capturedBounds: FusionScreenRect,
              currentBounds: FusionScreenRect, layers: FusionWindowLayerSnapshot?,
              ownOverlayKnownClear: Boolean?, now: Long): FusionPixel? {
        if (frame.app != FusionApp.TRADING_VIEW || frame.windowId != command.windowId ||
            frame.frameId != command.frameId || frame.candlePoint != command.point ||
            !frame.chartConfirmed || !frame.clearPlot ||
            !capturedBounds.valid || capturedBounds != currentBounds ||
            capturedBounds.width != width || capturedBounds.height != height ||
            capturedBounds.left < 0 || capturedBounds.top < 0 ||
            frame.capturedAtMs < 0 || now < frame.capturedAtMs ||
            now-frame.capturedAtMs > 1500L ||
            layers?.targetWindowId != frame.windowId) return null
        val plot = FusionWindowCoordinates.mapImageRectToScreen(frame.plot,width,height,capturedBounds)
            ?: return null
        val point = FusionWindowCoordinates.mapImagePixelToScreen(
            FusionPixel(command.point.x,command.point.y),width,height,capturedBounds) ?: return null
        if (point.x !in plot.left until plot.right || point.y !in plot.top until plot.bottom)
            return null
        if (FusionChartObstructionGate.chartOccluded(
                FusionWindowLayerOcclusion.evaluate(layers,plot,now),ownOverlayKnownClear) != false)
            return null
        return point
    }
}

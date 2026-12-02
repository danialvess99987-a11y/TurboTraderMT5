package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityWindowInfo

/** Standalone read-only Android gesture adapter. Its caller must own the
 * diagnostic/gesture lease, supply actual calibrated frame evidence and check
 * its own floating overlay. No invocation from live trading is wired here. */
internal class FusionChartInspectionGestureAdapter(
    private val service: AccessibilityService,
    private val registry: FusionWindowFrameRegistry,
    private val brain: FusionChartInspectionBrain
) {
    private val handler = Handler(Looper.getMainLooper())
    private val layerProbe = FusionWindowLayerProbe(service)

    /** True means Android accepted dispatch, NOT that inspection opened.
     * Only a new screenshot can confirm the inspection state. */
    fun dispatch(command: FusionChartInspectionCommand,
                 capture: FusionWindowCapture.Result.Image,
                 frame: FusionChartInspectionFrame,
                 stillAuthorized: () -> Boolean,
                 ownOverlayKnownClear: () -> Boolean?,
                 onPhysicalResult: (Boolean) -> Unit = {}): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
            !stillAuthorized()) return false
        val pkg = "com.tradingview.tradingviewapp"
        var reserved = false
        try {
            if (capture.bitmap.isRecycled || capture.packageName != pkg ||
                capture.frameId != frame.frameId || capture.windowId != frame.windowId ||
                capture.capturedAtMs != frame.capturedAtMs) return false
            val captured = FusionCapturedFrame(capture.frameId,pkg,capture.windowId,capture.capturedAtMs)
            fun rect(r: Rect) = FusionScreenRect(r.left,r.top,r.right,r.bottom)
            val root = service.rootInActiveWindow ?: return false
            if (root.packageName?.toString() != pkg || root.windowId != frame.windowId)
                return false
            val window = service.windows.singleOrNull {
                it.id == frame.windowId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                    (it.isActive || it.isFocused) && it.displayId == Display.DEFAULT_DISPLAY &&
                    it.root?.packageName?.toString() == pkg
            } ?: return false
            val bounds = Rect()
            window.getBoundsInScreen(bounds)
            val layers = layerProbe.snapshot(frame.windowId)
            val overlayClear = ownOverlayKnownClear()
            val now = SystemClock.elapsedRealtime()
            if (!registry.matchesCapture(captured,now)) return false
            val point = FusionInspectionTouchGate.point(frame,command,
                capture.bitmap.width,capture.bitmap.height,rect(capture.windowBoundsOnScreen),
                rect(bounds),layers,overlayClear,now) ?: return false
            val duration = when (command.action) {
                FusionChartInspectionCommand.Action.LONG_PRESS_CANDLE ->
                    ViewConfiguration.getLongPressTimeout().toLong() + 100L
                FusionChartInspectionCommand.Action.TAP_TO_EXIT -> 70L
            }
            val path = Path().apply { moveTo(point.x.toFloat(),point.y.toFloat()) }
            val gesture = GestureDescription.Builder()
                .addStroke(GestureDescription.StrokeDescription(path,0L,duration)).build()
            val finalRoot = service.rootInActiveWindow ?: return false
            if (!stillAuthorized() || ownOverlayKnownClear() != true ||
                finalRoot.packageName?.toString() != pkg ||
                finalRoot.windowId != frame.windowId) return false
            val sentAt = SystemClock.elapsedRealtime()
            if (!registry.matchesCapture(captured,sentAt) ||
                !brain.beginDispatch(command,frame,sentAt)) return false
            reserved = true
            val sent = service.dispatchGesture(gesture,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        onPhysicalResult(true)
                    }
                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        brain.dispatchRejected(command)
                        onPhysicalResult(false)
                    }
                },handler)
            if (!sent) brain.dispatchRejected(command)
            return sent
        } catch (_: RuntimeException) {
            if (reserved) brain.dispatchRejected(command)
            return false
        }
    }
}

package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/** Acts on a proven TradingView price-axis control during a START scan. */
internal class FusionTradingViewAutoScale(
    private val service: AccessibilityService,
    private val registry: FusionWindowFrameRegistry
) {
    private val layers = FusionWindowLayerProbe(service)

    fun enable(frame: FusionAuditChartObservation, authorized: () -> Boolean): Boolean =
        inspect(frame, authorized) { node ->
            !node.isChecked && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

    fun enabled(frame: FusionAuditChartObservation, authorized: () -> Boolean): Boolean =
        inspect(frame, authorized) { it.isChecked }

    private fun inspect(
        frame: FusionAuditChartObservation,
        authorized: () -> Boolean,
        action: (AccessibilityNodeInfo) -> Boolean
    ): Boolean {
        val windowId = frame.windowId ?: return false
        val pkg = FusionStartRouting.TRADING_VIEW
        val capture = FusionCapturedFrame(frame.frameId, pkg, windowId, frame.capturedAtMs)
        return try {
            if (!authorized() || !registry.matchesCapture(capture, SystemClock.elapsedRealtime())) return false
            val root = service.rootInActiveWindow ?: return false
            if (root.windowId != windowId || root.packageName?.toString() != pkg) return false

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            val candidates = mutableListOf<FusionChartControlCandidate>()
            val startedAt = SystemClock.elapsedRealtime()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty()) {
                if (++visited > 160 || SystemClock.elapsedRealtime() - startedAt > 25) return false
                val node = queue.removeFirst()
                candidate(node, windowId)?.let {
                    nodes.add(node)
                    candidates.add(it)
                }
                if (node.childCount > 32) return false
                for (i in 0 until node.childCount) node.getChild(i)?.let(queue::addLast)
            }

            val index = FusionChartControlLocator.select(
                FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE, candidates,
                allowCheckedToggle = true).index ?: return false
            val node = nodes[index]
            if (!node.refresh() || candidate(node, windowId) != candidates[index]) return false
            val rect = Rect().also(node::getBoundsInScreen)
            if (rect.isEmpty || Rect.intersects(FloatingOverlayService.overlayBounds, rect)) return false
            val snapshot = layers.snapshot(windowId)
            val now = SystemClock.elapsedRealtime()
            val bounds = FusionScreenRect(rect.left, rect.top, rect.right, rect.bottom)
            val active = service.rootInActiveWindow ?: return false
            val clear = FusionWindowLayerOcclusion.evaluate(snapshot, bounds, now)
            active.windowId == windowId && active.packageName?.toString() == pkg && authorized() &&
                clear == FusionObstruction.NO_REPORTED_OBSTRUCTION &&
                registry.matchesCapture(capture, now) && action(node)
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun candidate(node: AccessibilityNodeInfo, windowId: Int): FusionChartControlCandidate? {
        if (!node.isCheckable || !node.isClickable || node.windowId != windowId || node.isPassword ||
            node.isEditable || node.packageName?.toString() != FusionStartRouting.TRADING_VIEW) return null
        val parent = node.parent ?: return null
        if (parent.windowId != windowId || parent.isPassword || parent.isEditable) return null
        return FusionChartControlCandidate(
            node.text?.toString(), node.contentDescription?.toString(), FusionApp.TRADING_VIEW,
            FusionChartControlZone.PRICE_SCALE, node.isVisibleToUser, node.isEnabled, node.isClickable,
            checkable = true, checked = node.isChecked,
            contextLabels = listOfNotNull(parent.text?.toString(), parent.contentDescription?.toString())
        )
    }
}

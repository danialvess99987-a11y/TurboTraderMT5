package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock

/**
 * Read-only survey of foreground Accessibility-visible windows. Calling code
 * must additionally check application state, window-only screenshot, and
 * the app's own overlay state before executing chart gestures.
 */
internal class FusionWindowLayerProbe(
    private val service: AccessibilityService
) {
    fun snapshot(targetWindowId: Int): FusionWindowLayerSnapshot {
        val atMs = SystemClock.elapsedRealtime()
        if (Looper.myLooper() != Looper.getMainLooper() || targetWindowId < 0)
            return FusionWindowLayerSnapshot(targetWindowId, atMs, emptyList(), false)
        return try {
            val windows = service.windows
            if (windows.isNullOrEmpty()) {
                FusionWindowLayerSnapshot(targetWindowId, atMs, emptyList(), false)
            } else {
                val frames = windows.map { w ->
                    val rect = Rect()
                    w.getBoundsInScreen(rect)
                    FusionWindowLayer(
                        windowId = w.id,
                        layer = w.layer,
                        bounds = FusionScreenRect(
                            rect.left, rect.top, rect.right, rect.bottom
                        )
                    )
                }
                val found = frames.count { it.windowId == targetWindowId }
                FusionWindowLayerSnapshot(
                    targetWindowId,
                    SystemClock.elapsedRealtime(),
                    frames,
                    found == 1 && frames.all { it.bounds.valid }
                )
            }
        } catch (_: RuntimeException) {
            FusionWindowLayerSnapshot(targetWindowId, atMs, emptyList(), false)
        } catch (_: SecurityException) {
            FusionWindowLayerSnapshot(targetWindowId, atMs, emptyList(), false)
        }
    }
}

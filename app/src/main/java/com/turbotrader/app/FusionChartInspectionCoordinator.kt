package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.Looper
import android.os.SystemClock

/** Connects registered real window frames, the inspection sequence and Android
 * gesture adapter. Caller supplies measured ROI/candle/inspection evidence and
 * same-frame OHLC text, holds the diagnostic lease and drives captures/ticks.
 * This coordinator is not yet called by the live scanner. */
internal class FusionChartInspectionCoordinator(
    service: AccessibilityService,
    private val registry: FusionWindowFrameRegistry
) {
    private val brain = FusionChartInspectionBrain()
    private val sequence = FusionInspectionSequence(brain)
    private val gestures = FusionChartInspectionGestureAdapter(service,registry,brain)
    val phase get() = sequence.phase
    val reason get() = sequence.reason
    val physicalPending get() = sequence.physicalPending
    val result get() = sequence.result

    private fun valid(capture: FusionWindowCapture.Result.Image,
                      frame: FusionChartInspectionFrame, now: Long): Boolean =
        !capture.bitmap.isRecycled &&
        capture.packageName == "com.tradingview.tradingviewapp" &&
        capture.frameId == frame.frameId && capture.windowId == frame.windowId &&
        capture.capturedAtMs == frame.capturedAtMs &&
        registry.matchesCapture(FusionCapturedFrame(capture.frameId,capture.packageName,
            capture.windowId,capture.capturedAtMs),now)

    private fun sender(capture: FusionWindowCapture.Result.Image,
                       frame: FusionChartInspectionFrame,
                       authorized: () -> Boolean, overlayClear: () -> Boolean?) =
        { command: FusionChartInspectionCommand ->
            gestures.dispatch(command,capture,frame,authorized,overlayClear) { ok ->
                sequence.gestureFinished(command,ok,SystemClock.elapsedRealtime())
            }
        }

    fun start(capture: FusionWindowCapture.Result.Image, frame: FusionChartInspectionFrame,
              authorized: () -> Boolean, overlayClear: () -> Boolean?): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || !authorized()) return false
        val now = SystemClock.elapsedRealtime()
        if (!valid(capture,frame,now)) return false
        return sequence.start(frame,now,sender(capture,frame,authorized,overlayClear))
    }

    fun observe(capture: FusionWindowCapture.Result.Image, frame: FusionChartInspectionFrame,
                ohlcLabels: List<String>, authorized: () -> Boolean,
                overlayClear: () -> Boolean?) {
        if (Looper.myLooper() != Looper.getMainLooper()) return
        if (!authorized()) { sequence.fail("diagnostic-ownership-lost"); return }
        val now = SystemClock.elapsedRealtime()
        sequence.tick(now)
        if (!valid(capture,frame,now)) return
        sequence.observe(frame,ohlcLabels,now,sender(capture,frame,authorized,overlayClear))
    }

    fun tick() {
        if (Looper.myLooper() == Looper.getMainLooper()) sequence.tick(SystemClock.elapsedRealtime())
    }

    fun cancel(reason: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) sequence.fail(reason)
    }

    fun reset(): Boolean = Looper.myLooper() == Looper.getMainLooper() && sequence.reset()
}

package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer

/** Real post-navigation capture, strict text candidate only. No calibrated
 * header ROI, inspection-mode or current price inference. Result is diagnostic,
 * never an indicator or trade input. Caller retains lease until callback. */
internal class FusionOandaChartTextReader(
    private val service: AccessibilityService,
    private val capture: FusionWindowCapture,
    private val reader: TextRecognizer,
    private val refreshChart: (() -> FusionState?)? = null,
    private val authorized: () -> Boolean
) {
    private val scale by lazy { FusionTradingViewAutoScale(service, capture.frameRegistry) }
    private val handler = Handler(Looper.getMainLooper())

    fun read(target: FusionScanTarget, prior: FusionState, done: (FusionAuditChartObservation?)->Unit) {
        val refresh = refreshChart
        readFrame(target, prior) { original ->
            if (original == null || refresh == null || !scale.enable(original, authorized)) {
                done(original)
                return@readFrame
            }
            // Consume only a new chart observation after an accepted change.
            handler.postDelayed({
                val state = if (authorized()) refresh() else null
                if (state == null) done(null) else readFrame(target, state) { updated ->
                    done(updated?.takeIf {
                        it.frameId > original.frameId && it.windowId == original.windowId &&
                            scale.enabled(it, authorized)
                    }?.copy(autoScaleVerified = true))
                }
            }, 350L)
        }
    }

    private fun readFrame(target: FusionScanTarget, prior: FusionState,
                          done: (FusionAuditChartObservation?) -> Unit) {
        val symbol=target.baseSymbol
        if (!authorized()) { done(null); return }
        capture.capture("com.tradingview.tradingviewapp") { result ->
            if (result !is FusionWindowCapture.Result.Image) { done(null); return@capture }
            val bitmap=result.bitmap
            if (!authorized()) { bitmap.recycle(); done(null); return@capture }
            try {
                reader.process(InputImage.fromBitmap(bitmap,0)).addOnCompleteListener(service.mainExecutor) { task ->
                    val observation=try {
                        val now=SystemClock.elapsedRealtime()
                        val root=service.rootInActiveWindow
                        if (!authorized() || !task.isSuccessful || root == null ||
                            root.packageName?.toString() != result.packageName || root.windowId != result.windowId ||
                            now-result.capturedAtMs !in 0L..1500L ||
                            !capture.frameRegistry.matchesCapture(FusionCapturedFrame(result.frameId,
                                result.packageName,result.windowId,result.capturedAtMs),now)) null
                        else {
                            val detected=task.result.textBlocks.flatMap { it.lines }
                            val lines=detected.map { it.text }
                            val located=detected.map { line ->
                                val b=line.boundingBox
                                FusionLocatedText(line.text,b?.let {
                                    FusionScreenRect(it.left,it.top,it.right,it.bottom)
                                })
                            }
                            val candidate=FusionChartTextProbe.read(symbol,lines)
                            if (candidate != null && candidate.header.timeframe == target.timeframe &&
                                FusionSameFrameUiEvidence.confirm(prior,
                                    FusionEvidence(result.packageName,lines),target,result.frameId,
                                    result.capturedAtMs,now,setOf(symbol)) != null)
                                FusionAuditChartObservation(target,result.frameId,result.capturedAtMs,
                                    FusionIndicatorAuditText.read(lines),
                                    FusionAuditSpatialEvidence.measure(target,bitmap.width,bitmap.height,located),
                                    windowId = result.windowId)
                            else null
                        }
                    } catch (_: RuntimeException) { null }
                    if (observation == null) {
                        bitmap.recycle()
                        done(null)
                    } else {
                        // Native bitmap remains owned until the bounded pixel task
                        // physically finishes; no pixel loop on Accessibility main.
                        try {
                            java.util.concurrent.ForkJoinPool.commonPool().execute {
                                val pixelResult = try {
                                    val started=SystemClock.elapsedRealtime()
                                    if (started-result.capturedAtMs !in 0L..1500L) null
                                    else {
                                        val located=task.result.textBlocks.flatMap { it.lines }.map { line ->
                                            FusionLocatedText(line.text,line.boundingBox?.let {
                                                FusionScreenRect(it.left,it.top,it.right,it.bottom)
                                            })
                                        }
                                        FusionCandleBitmapProbe.read(bitmap,located.mapNotNull { it.bounds },located)
                                    }
                                } catch (_: RuntimeException) { null }
                                finally { bitmap.recycle() }
                                service.mainExecutor.execute {
                                    val now=SystemClock.elapsedRealtime()
                                    val fresh=try {
                                        val root=service.rootInActiveWindow
                                        authorized() && root != null &&
                                            root.packageName?.toString() == result.packageName &&
                                            root.windowId == result.windowId &&
                                            now-result.capturedAtMs in 0L..1500L &&
                                            capture.frameRegistry.matchesCapture(FusionCapturedFrame(
                                                result.frameId,result.packageName,result.windowId,result.capturedAtMs),now)
                                    } catch (_: RuntimeException) { false }
                                    done(if (fresh) observation.copy(pixels=pixelResult) else null)
                                }
                            }
                        } catch (_: RuntimeException) {
                            bitmap.recycle()
                            done(null)
                        }
                    }
                }
            } catch (_: RuntimeException) { bitmap.recycle(); done(null) }
        }
    }
}

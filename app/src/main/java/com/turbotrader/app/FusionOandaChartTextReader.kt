package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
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
    private val authorized: () -> Boolean
) {
    fun read(target: FusionScanTarget, prior: FusionState, done: (Boolean)->Unit) {
        val symbol=target.baseSymbol
        if (!authorized()) { done(false); return }
        capture.capture("com.tradingview.tradingviewapp") { result ->
            if (result !is FusionWindowCapture.Result.Image) { done(false); return@capture }
            val bitmap=result.bitmap
            if (!authorized()) { bitmap.recycle(); done(false); return@capture }
            try {
                reader.process(InputImage.fromBitmap(bitmap,0)).addOnCompleteListener(service.mainExecutor) { task ->
                    val ok=try {
                        val now=SystemClock.elapsedRealtime()
                        val root=service.rootInActiveWindow
                        if (!authorized() || !task.isSuccessful || root == null ||
                            root.packageName?.toString() != result.packageName || root.windowId != result.windowId ||
                            now-result.capturedAtMs !in 0L..1500L ||
                            !capture.frameRegistry.matchesCapture(FusionCapturedFrame(result.frameId,
                                result.packageName,result.windowId,result.capturedAtMs),now)) false
                        else {
                            val lines=task.result.textBlocks.flatMap { it.lines }.map { it.text }
                            val candidate=FusionChartTextProbe.read(symbol,lines)
                            candidate != null && candidate.header.timeframe == target.timeframe &&
                                FusionSameFrameUiEvidence.confirm(prior,
                                FusionEvidence(result.packageName,lines),
                                target,result.frameId,
                                result.capturedAtMs,now,setOf(symbol)) != null
                        }
                    } catch (_: RuntimeException) { false }
                    finally { bitmap.recycle() }
                    done(ok)
                }
            } catch (_: RuntimeException) { bitmap.recycle(); done(false) }
        }
    }
}

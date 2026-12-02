package com.turbotrader.app

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/** Reads the explicit header and legend in one OCR pass on a single window
 * capture. Region geometry and confirmed UI must come from independent
 * measured evidence. This does not navigate or execute trades.
 */
internal class FusionChartOcrCoordinator(
    private val recognizer: TextRecognizer,
    private val executor: Executor,
    private val pipeline: FusionVerifiedScanPipeline
) {
    fun read(capture: FusionWindowCapture.Result.Image,
             header: FusionScreenRect, legend: FusionScreenRect,
             ui: FusionState, periods: FusionIndicatorPeriods,
             callback: (Boolean) -> Unit) {
        val target = pipeline.current()
        val bitmap = capture.bitmap
        val now = SystemClock.elapsedRealtime()
        fun inside(r: FusionScreenRect) = r.valid && r.left >= 0 && r.top >= 0 &&
            r.right <= bitmap.width && r.bottom <= bitmap.height
        val overlap = header.left < legend.right && header.right > legend.left &&
            header.top < legend.bottom && header.bottom > legend.top
        if (target == null || capture.packageName != "com.tradingview.tradingviewapp" ||
            bitmap.isRecycled || !inside(header) || !inside(legend) || overlap ||
            ui.frameId != capture.frameId || ui.observedAtMs != capture.capturedAtMs ||
            !ui.confirmed || ui.reading.app != FusionApp.TRADING_VIEW ||
            ui.reading.screen != FusionScreen.CHART || ui.reading.symbol != target.baseSymbol ||
            now < capture.capturedAtMs || now-capture.capturedAtMs > 1500L) {
            callback(false)
            return
        }
        val left = minOf(header.left,legend.left)
        val top = minOf(header.top,legend.top)
        val right = maxOf(header.right,legend.right)
        val bottom = maxOf(header.bottom,legend.bottom)
        val crop = try {
            val region = Bitmap.createBitmap(bitmap,left,top,right-left,bottom-top)
            if (region === bitmap) bitmap.copy(Bitmap.Config.ARGB_8888,false) else region
        } catch (_: RuntimeException) { null }
        if (crop == null) { callback(false); return }
        val completed = AtomicBoolean(false)
        fun finish(ok: Boolean) {
            if (completed.compareAndSet(false,true)) {
                crop.recycle()
                callback(ok)
            }
        }
        try {
            recognizer.process(InputImage.fromBitmap(crop,0))
                .addOnCompleteListener(executor) { task ->
                    val accepted = try {
                        val received = SystemClock.elapsedRealtime()
                        if (!task.isSuccessful || received < capture.capturedAtMs ||
                            received-capture.capturedAtMs > 1500L) false
                        else {
                            val lines = task.result.textBlocks.flatMap { it.lines }
                            fun labels(r: FusionScreenRect): List<String> =
                                lines.filter { line ->
                                    val b = line.boundingBox
                                    b != null && b.left+left >= r.left && b.right+left <= r.right &&
                                        b.top+top >= r.top && b.bottom+top <= r.bottom
                                }.map { it.text }
                            val h = FusionChartHeaderParser.parse(labels(header),target.baseSymbol)
                            if (h == null || h.timeframe != target.timeframe) false
                            else {
                                val proof = FusionTvChartSourceProof.fromObservedChartLabels(
                                    h.ticker.substringBefore(':'), h.ticker.substringAfter(':'),
                                    capture.frameId,capture.windowId,capture.capturedAtMs,true)
                                val indicators = FusionIndicatorTextParser.parse(labels(legend),
                                    periods,h.timeframe,capture.frameId,capture.capturedAtMs)
                                indicators != null && pipeline.accept(target,indicators,ui,
                                    h.timeframe,proof,received)
                            }
                        }
                    } catch (_: RuntimeException) { false }
                    finish(accepted)
                }
        } catch (_: RuntimeException) { finish(false) }
    }
}

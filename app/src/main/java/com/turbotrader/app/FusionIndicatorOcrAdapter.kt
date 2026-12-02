package com.turbotrader.app

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Read a caller-measured window-local indicator legend, not a whole screen.
 * The caller owns the original capture and recognizer. This adapter owns only
 * its independent cropped copy. It cannot infer chart identity or timeframe.
 */
internal class FusionIndicatorOcrAdapter(
    private val recognizer: TextRecognizer,
    private val callbackExecutor: Executor
) {
    fun read(capture: FusionWindowCapture.Result.Image, roi: FusionScreenRect,
             periods: FusionIndicatorPeriods, timeframe: String,
             callback: (FusionIndicatorSnapshot?) -> Unit) {
        val source = capture.bitmap
        val now = SystemClock.elapsedRealtime()
        if (capture.packageName != "com.tradingview.tradingviewapp" ||
            now < capture.capturedAtMs || now-capture.capturedAtMs > 1500L ||
            source.isRecycled || !roi.valid || roi.left < 0 || roi.top < 0 ||
            roi.right > source.width || roi.bottom > source.height) {
            callback(null)
            return
        }
        val crop = try {
            // createBitmap may return the source itself for a full-size crop.
            // Make an independent copy in that case.
            val region = Bitmap.createBitmap(source,roi.left,roi.top,roi.width,roi.height)
            if (region === source) source.copy(Bitmap.Config.ARGB_8888,false) else region
        } catch (_: RuntimeException) { null }
        if (crop == null) { callback(null); return }
        val finished = AtomicBoolean(false)
        fun finish(value: FusionIndicatorSnapshot?) {
            if (!finished.compareAndSet(false,true)) return
            crop.recycle()
            callback(value)
        }
        try {
            recognizer.process(InputImage.fromBitmap(crop,0))
                .addOnCompleteListener(callbackExecutor) { task ->
                    val received = SystemClock.elapsedRealtime()
                    val snapshot = if (task.isSuccessful &&
                        received >= capture.capturedAtMs &&
                        received-capture.capturedAtMs <= 1500L) {
                        task.result?.let { result ->
                            FusionIndicatorTextParser.parse(
                                result.textBlocks.flatMap { block -> block.lines.map { it.text } },
                                periods,timeframe,capture.frameId,capture.capturedAtMs)
                        }
                    } else null
                    finish(snapshot)
                }
        } catch (_: RuntimeException) { finish(null) }
    }
}

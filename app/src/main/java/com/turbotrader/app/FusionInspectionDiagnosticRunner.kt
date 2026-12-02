package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer

/** Geometry and mode must be measured from this exact window bitmap.
 * A missing/unknown measurement is not a normal chart or a valid candle. */
internal data class FusionInspectionVisualMeasurement(
    val plot: FusionScreenRect,
    val candlePoint: FusionTouchPoint?,
    val inspectionVisible: Boolean?,
    val clearPlot: Boolean,
    val obstructed: List<FusionScreenRect> = emptyList()
)

/** Main-thread, bounded, read-only service diagnostic. Retains the lease
 * through OCR and physical gesture drain even after logical cancellation.
 * The owner must provide a real visual measurement/calibration adapter. */
internal class FusionInspectionDiagnosticRunner(
    private val service: AccessibilityService,
    private val capture: FusionWindowCapture,
    private val reader: TextRecognizer,
    private val target: FusionScanTarget,
    private val header: FusionScreenRect,
    private val ohlc: FusionScreenRect,
    private val measure: (Bitmap) -> FusionInspectionVisualMeasurement?,
    private val ownOverlayClear: () -> Boolean?,
    private val previousUi: () -> FusionState?,
    private val authorized: () -> Boolean,
    private val status: (String) -> Unit,
    private val onResult: (FusionInspectedOhlc?, String) -> Unit,
    private val onDrained: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val executor = service.mainExecutor
    private val coordinator = FusionChartInspectionCoordinator(service,capture.frameRegistry)
    private var capturePending = false
    private var terminal = false
    private var released = false
    private var startedAt = -1L
    private val loop = object : Runnable {
        override fun run() {
            if (released) return
            val now = SystemClock.elapsedRealtime()
            if (!terminal) {
                if (!authorized()) cancel("inspection-ownership-lost")
                else if (now < startedAt || now-startedAt >= 15_000L)
                    cancel("inspection-diagnostic-timeout")
                else {
                    coordinator.tick()
                    when (coordinator.phase) {
                        FusionInspectionSequence.Phase.COMPLETE -> finish(coordinator.result,"inspection-complete")
                        FusionInspectionSequence.Phase.FAILED -> finish(null,coordinator.reason)
                        else -> if (!capturePending && !coordinator.physicalPending) readFrame()
                    }
                }
            }
            drain()
            if (!released) handler.postDelayed(this,200L)
        }
    }

    fun start() {
        check(Looper.myLooper() == Looper.getMainLooper() && startedAt < 0)
        startedAt=SystemClock.elapsedRealtime()
        handler.post(loop)
    }

    fun cancel(reason: String) {
        if (terminal) return
        coordinator.cancel(reason)
        finish(null,reason)
        drain()
    }

    private fun finish(value: FusionInspectedOhlc?, reason: String) {
        if (terminal) return
        terminal=true
        status(if (value == null) reason else "OHLC tasdiqlandi")
        try { onResult(value,reason) } catch (_: RuntimeException) {}
    }

    private fun drain() {
        if (!terminal || capturePending || coordinator.physicalPending || released) return
        released=true
        handler.removeCallbacks(loop)
        onDrained()
    }

    private fun readFrame() {
        val prior = previousUi() ?: return
        if (!prior.confirmed || prior.reading.app != FusionApp.TRADING_VIEW ||
            prior.reading.screen != FusionScreen.CHART ||
            prior.reading.symbol != target.baseSymbol) return
        capturePending=true
        capture.capture("com.tradingview.tradingviewapp",
            onTimeout = { cancel("inspection-native-screenshot-timeout") }) { result ->
            if (result !is FusionWindowCapture.Result.Image) {
                capturePending=false
                if (!terminal) cancel("inspection-capture-"+result.let {
                    (it as FusionWindowCapture.Result.Failure).cause.name })
                drain()
                return@capture
            }
            if (terminal || !authorized()) {
                result.bitmap.recycle(); capturePending=false
                if (!terminal) cancel("inspection-ownership-lost")
                drain()
                return@capture
            }
            val bitmap = result.bitmap
            fun inside(r: FusionScreenRect) = r.valid && r.left >= 0 && r.top >= 0 &&
                r.right <= bitmap.width && r.bottom <= bitmap.height
            val overlaps = header.left < ohlc.right && header.right > ohlc.left &&
                header.top < ohlc.bottom && header.bottom > ohlc.top
            if (!inside(header) || !inside(ohlc) || overlaps) {
                bitmap.recycle(); capturePending=false
                cancel("inspection-roi-invalid"); return@capture
            }
            try {
                reader.process(InputImage.fromBitmap(bitmap,0)).addOnCompleteListener(executor) { task ->
                    try {
                        val now=SystemClock.elapsedRealtime()
                        if (terminal || !authorized() || !task.isSuccessful ||
                            now < result.capturedAtMs || now-result.capturedAtMs > 1500L)
                            return@addOnCompleteListener
                        val root = service.rootInActiveWindow ?: return@addOnCompleteListener
                        if (root.packageName?.toString() != result.packageName ||
                            root.windowId != result.windowId) {
                            cancel("inspection-foreground-changed")
                            return@addOnCompleteListener
                        }
                        val lines=task.result.textBlocks.flatMap { it.lines }
                        fun labels(r: FusionScreenRect) = lines.filter {
                            val b=it.boundingBox
                            b != null && b.left >= r.left && b.right <= r.right &&
                                b.top >= r.top && b.bottom <= r.bottom
                        }.map { it.text }
                        val ui=FusionSameFrameUiEvidence.confirm(prior,
                            FusionEvidence(result.packageName,lines.map { it.text }),
                            target,result.frameId,result.capturedAtMs,now,setOf(target.baseSymbol))
                            ?: return@addOnCompleteListener
                        val h=FusionChartHeaderParser.parse(labels(header),target.baseSymbol)
                            ?: return@addOnCompleteListener
                        if (h.timeframe != target.timeframe) return@addOnCompleteListener
                        val m=measure(bitmap) ?: return@addOnCompleteListener
                        if (!inside(m.plot) || m.inspectionVisible == null) return@addOnCompleteListener
                        val proof=FusionTvChartSourceProof.fromObservedChartLabels(
                            h.ticker.substringBefore(':'),h.ticker.substringAfter(':'),
                            result.frameId,result.windowId,result.capturedAtMs,ui.confirmed)
                        val frame=FusionChartInspectionFrame(FusionApp.TRADING_VIEW,
                            target.baseSymbol,h.timeframe,result.windowId,result.frameId,
                            result.capturedAtMs,m.plot,ui.confirmed,m.clearPlot,m.inspectionVisible,
                            m.candlePoint,proof,m.obstructed)
                        if (coordinator.phase == FusionInspectionSequence.Phase.IDLE)
                            coordinator.start(result,frame,{ !terminal && authorized() },ownOverlayClear)
                        else coordinator.observe(result,frame,labels(ohlc),
                            { !terminal && authorized() },ownOverlayClear)
                    } catch (_: RuntimeException) {
                        if (!terminal) cancel("inspection-ocr-or-measurement-failed")
                    } finally {
                        bitmap.recycle()
                        capturePending=false
                        drain()
                    }
                }
            } catch (_: RuntimeException) {
                bitmap.recycle(); capturePending=false
                cancel("inspection-ocr-dispatch-failed")
            }
        }
    }
}

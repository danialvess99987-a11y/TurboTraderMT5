package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Android 14+ window-only visual capture. The specified TradingView or MT5
 * application window is captured underneath floating Accessibility overlays,
 * avoiding the old hide/show overlay flicker.
 *
 * Deliberately separate from legacy display-based OCR. A window screenshot
 * has its own coordinate origin and MUST NOT be treated as a full-screen
 * screenshot until its bounds are transformed and device-tested.
 *
 * No order, login, or account-type logic. No snapshots are stored or sent.
 */
internal class FusionWindowCapture(private val service: AccessibilityService) {

    internal sealed class Result {
        data class Image(
            val bitmap: Bitmap,
            val windowBoundsOnScreen: Rect,
            val windowId: Int,
            val capturedAtMs: Long,
            /** Generated only on a successful real target-window capture. */
            val frameId: Long,
            val packageName: String,
            /** Window layer evidence, to be compared against measured chart ROI. */
            val windowLayers: FusionWindowLayerSnapshot? = null
        ) : Result()

        data class Failure(
            val cause: Cause,
            val androidErrorCode: Int? = null
        ) : Result()
    }

    internal enum class Cause {
        WRONG_THREAD,
        API_UNSUPPORTED,
        BUSY,
        INVALID_PACKAGE,
        NOT_FOREGROUND,
        NO_MATCHING_WINDOW,
        SCREENSHOT_FAILED,
        EMPTY_BITMAP,
        WINDOW_CHANGED,
        TIMEOUT
    }

    private val inFlight = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    /** Registered exclusively from successful Android target-window captures. */
    val frameRegistry = FusionWindowFrameRegistry()
    private val layerProbe = FusionWindowLayerProbe(service)

    private fun foregroundIdentity(expectedPackage: String): FusionCaptureIdentity? {
        if (service.rootInActiveWindow?.packageName?.toString() != expectedPackage) return null
        val window = service.windows.filter {
            it.type == AccessibilityWindowInfo.TYPE_APPLICATION &&
                (it.isActive || it.isFocused) &&
                it.root?.packageName?.toString() == expectedPackage
        }.singleOrNull() ?: return null
        val bounds = Rect()
        window.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return null
        return FusionCaptureIdentity(expectedPackage, window.id,
            FusionScreenRect(bounds.left, bounds.top, bounds.right, bounds.bottom))
    }

    /** A timeout reports logical failure separately. The result callback
     * is terminal only after Android's physical callback or dispatch rejection.
     * If Android never calls back, the request remains quarantined. */
    fun capture(
        expectedPackage: String,
        onTimeout: () -> Unit = {},
        callback: (Result) -> Unit
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            callback(Result.Failure(Cause.WRONG_THREAD)); return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            callback(Result.Failure(Cause.API_UNSUPPORTED)); return
        }
        if (expectedPackage != TRADING_VIEW && expectedPackage != META_TRADER_5) {
            callback(Result.Failure(Cause.INVALID_PACKAGE)); return
        }
        if (!inFlight.compareAndSet(false,true)) {
            callback(Result.Failure(Cause.BUSY)); return
        }
        val identity = try { foregroundIdentity(expectedPackage) }
            catch (_: RuntimeException) { null }
        if (identity == null) {
            inFlight.set(false)
            callback(Result.Failure(Cause.NO_MATCHING_WINDOW)); return
        }
        val rect = Rect(identity.bounds.left,identity.bounds.top,
            identity.bounds.right,identity.bounds.bottom)
        val requestedAtMs = SystemClock.elapsedRealtime()
        val lifecycle = FusionNativeCaptureLifecycle(requestedAtMs,TIMEOUT_MS)
        val watchdog = Runnable {
            if (lifecycle.timeout()) onTimeout()
            // Never clear inFlight here: Android still owns the request.
        }
        mainHandler.postDelayed(watchdog,TIMEOUT_MS)

        fun terminal(): FusionNativeCaptureLifecycle.Outcome {
            val outcome = lifecycle.complete(SystemClock.elapsedRealtime())
            if (outcome != FusionNativeCaptureLifecycle.Outcome.DUPLICATE) {
                mainHandler.removeCallbacks(watchdog)
                inFlight.set(false)
            }
            return outcome
        }
        fun failure(error: Int? = null) {
            when (terminal()) {
                FusionNativeCaptureLifecycle.Outcome.DUPLICATE -> Unit
                FusionNativeCaptureLifecycle.Outcome.EXPIRED ->
                    callback(Result.Failure(Cause.TIMEOUT))
                FusionNativeCaptureLifecycle.Outcome.ACCEPT ->
                    callback(Result.Failure(Cause.SCREENSHOT_FAILED,error))
            }
        }

        try {
            service.takeScreenshotOfWindow(identity.windowId,service.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        var bitmap: Bitmap? = null
                        try {
                            if (lifecycle.accepting(SystemClock.elapsedRealtime())) {
                                val wrapped = Bitmap.wrapHardwareBuffer(buffer,result.colorSpace)
                                bitmap = try { wrapped?.copy(Bitmap.Config.ARGB_8888,false) }
                                    finally { wrapped?.recycle() }
                            }
                        } catch (_: RuntimeException) {
                            bitmap = null
                        } finally {
                            try { buffer.close() } catch (_: RuntimeException) {}
                        }
                        when (terminal()) {
                            FusionNativeCaptureLifecycle.Outcome.DUPLICATE -> {
                                bitmap?.recycle(); return
                            }
                            FusionNativeCaptureLifecycle.Outcome.EXPIRED -> {
                                bitmap?.recycle()
                                callback(Result.Failure(Cause.TIMEOUT)); return
                            }
                            FusionNativeCaptureLifecycle.Outcome.ACCEPT -> Unit
                        }
                        val image = bitmap
                        if (image == null || image.isRecycled ||
                            image.width <= 0 || image.height <= 0) {
                            image?.recycle()
                            callback(Result.Failure(Cause.EMPTY_BITMAP)); return
                        }
                        val received = SystemClock.elapsedRealtime()
                        val current = try { foregroundIdentity(expectedPackage) }
                            catch (_: RuntimeException) { null }
                        if (!FusionCaptureIdentityPolicy.matches(identity,current,
                                requestedAtMs,received,TIMEOUT_MS)) {
                            image.recycle()
                            callback(Result.Failure(Cause.WINDOW_CHANGED)); return
                        }
                        val id = CAPTURE_FRAME_SEQUENCE.incrementAndGet()
                        if (!frameRegistry.register(FusionCapturedFrame(id,expectedPackage,
                                identity.windowId,requestedAtMs))) {
                            image.recycle()
                            callback(Result.Failure(Cause.SCREENSHOT_FAILED)); return
                        }
                        callback(Result.Image(image,Rect(rect),identity.windowId,
                            requestedAtMs,id,expectedPackage,layerProbe.snapshot(identity.windowId)))
                    }

                    override fun onFailure(errorCode: Int) { failure(errorCode) }
                })
        } catch (_: RuntimeException) { failure() }
    }

    companion object {
        private const val TRADING_VIEW = "com.tradingview.tradingviewapp"
        private const val META_TRADER_5 = "net.metaquotes.metatrader5"
        private const val TIMEOUT_MS = 3_000L
        /** Monotonic within this Android process; old frames never reused. */
        private val CAPTURE_FRAME_SEQUENCE = AtomicLong(0L)
    }
}

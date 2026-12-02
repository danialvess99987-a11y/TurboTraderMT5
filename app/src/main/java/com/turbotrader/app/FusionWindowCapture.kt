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

    /** Captures one explicitly identified target package; no generic screen scrape. */
    fun capture(
        expectedPackage: String,
        callback: (Result) -> Unit
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            callback(Result.Failure(Cause.WRONG_THREAD))
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            callback(Result.Failure(Cause.API_UNSUPPORTED))
            return
        }
        if (expectedPackage != TRADING_VIEW && expectedPackage != META_TRADER_5) {
            callback(Result.Failure(Cause.INVALID_PACKAGE))
            return
        }
        if (!inFlight.compareAndSet(false, true)) {
            callback(Result.Failure(Cause.BUSY))
            return
        }
        try {
            // A system permission/confirmation dialog blocks the target app;
            // never image the app behind it and mistake it for active controls.
            if (service.rootInActiveWindow?.packageName?.toString() != expectedPackage) {
                inFlight.set(false)
                callback(Result.Failure(Cause.NOT_FOREGROUND))
                return
            }
            val identity = foregroundIdentity(expectedPackage)
            if (identity == null) {
                inFlight.set(false)
                callback(Result.Failure(Cause.NO_MATCHING_WINDOW))
                return
            }
            val rect = Rect(identity.bounds.left, identity.bounds.top,
                identity.bounds.right, identity.bounds.bottom)
            val requestedAtMs = SystemClock.elapsedRealtime()
            val completed = AtomicBoolean(false)
            val watchdog = Runnable {
                if (completed.compareAndSet(false, true)) {
                    inFlight.set(false)
                    callback(Result.Failure(Cause.TIMEOUT))
                }
            }
            mainHandler.postDelayed(watchdog, TIMEOUT_MS)

            try {
            service.takeScreenshotOfWindow(
                identity.windowId,
                service.mainExecutor,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val buffer = result.hardwareBuffer
                        var bitmap: Bitmap? = null
                        try {
                            if (completed.get()) return
                            val wrapped = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                            bitmap = try {
                                wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                wrapped?.recycle()
                            }
                        } catch (_: RuntimeException) {
                            bitmap = null
                        } finally {
                            // This buffer MUST be closed, even after timeout.
                            try { buffer.close() } catch (_: RuntimeException) {}
                        }
                        if (!completed.compareAndSet(false, true)) {
                            bitmap?.recycle()
                            return
                        }
                        mainHandler.removeCallbacks(watchdog)
                        inFlight.set(false)
                        val image = bitmap
                        if (image == null || image.isRecycled ||
                            image.width <= 0 || image.height <= 0) {
                            image?.recycle()
                            callback(Result.Failure(Cause.EMPTY_BITMAP))
                        } else {
                            // Caller owns bitmap and must recycle it after analysis.
                            val receivedAtMs = SystemClock.elapsedRealtime()
                            val current = try { foregroundIdentity(expectedPackage) }
                                catch (_: RuntimeException) { null }
                            if (!FusionCaptureIdentityPolicy.matches(identity, current,
                                    requestedAtMs, receivedAtMs, TIMEOUT_MS)) {
                                image.recycle()
                                callback(Result.Failure(Cause.WINDOW_CHANGED))
                                return
                            }
                            // Do not rejuvenate a delayed screenshot by stamping it
                            // with callback time. Request time is conservative.
                            val captureTime = requestedAtMs
                            val id = CAPTURE_FRAME_SEQUENCE.incrementAndGet()
                            if (!frameRegistry.register(FusionCapturedFrame(
                                frameId = id,
                                packageName = expectedPackage,
                                windowId = identity.windowId,
                                capturedAtMs = captureTime
                            ))) {
                                image.recycle()
                                callback(Result.Failure(Cause.SCREENSHOT_FAILED))
                                return
                            }
                            callback(Result.Image(
                                bitmap = image,
                                windowBoundsOnScreen = Rect(rect),
                                windowId = identity.windowId,
                                capturedAtMs = captureTime,
                                frameId = id,
                                packageName = expectedPackage,
                                windowLayers = layerProbe.snapshot(identity.windowId)
                            ))
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        if (!completed.compareAndSet(false, true)) return
                        mainHandler.removeCallbacks(watchdog)
                        inFlight.set(false)
                        callback(Result.Failure(Cause.SCREENSHOT_FAILED, errorCode))
                    }
                }
            )
            } catch (_: SecurityException) {
                if (completed.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(watchdog)
                    inFlight.set(false)
                    callback(Result.Failure(Cause.SCREENSHOT_FAILED))
                }
            } catch (_: RuntimeException) {
                if (completed.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(watchdog)
                    inFlight.set(false)
                    callback(Result.Failure(Cause.SCREENSHOT_FAILED))
                }
            }
        } catch (_: SecurityException) {
            inFlight.set(false)
            callback(Result.Failure(Cause.SCREENSHOT_FAILED))
        } catch (_: RuntimeException) {
            inFlight.set(false)
            callback(Result.Failure(Cause.SCREENSHOT_FAILED))
        }
    }

    companion object {
        private const val TRADING_VIEW = "com.tradingview.tradingviewapp"
        private const val META_TRADER_5 = "net.metaquotes.metatrader5"
        private const val TIMEOUT_MS = 3_000L
        /** Monotonic within this Android process; old frames never reused. */
        private val CAPTURE_FRAME_SEQUENCE = AtomicLong(0L)
    }
}

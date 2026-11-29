package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class Mt5AccessibilityService : AccessibilityService() {

    companion object {
        var instance: Mt5AccessibilityService? = null
        @Volatile var isTurboRunning: Boolean = false
        @Volatile var lastTradeTime: Long = 0L
        var cooldownMs: Long = 15_000L
        @Volatile var tradesExecutedCount: Int = 0
        @Volatile var latestSignal: ExnessSignal? = null
        @Volatile var screenContextLabel: String = "MT5 kutilmoqda"
        @Volatile var accountBalanceInfo: String = "---"
        @Volatile var lastStatusMsg: String = "MT5 grafik (Chart) oynasini oching"
    }

    private var scannerJob: Job? = null
    @Volatile private var isCapturing: Boolean = false
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private val decimalPriceRegex = Regex("""\d{1,7}[.,]\d{1,8}""")
    private val intPriceRegex = Regex("""(?<!\d)\d{4,8}(?!\d)""")
    private val lotRegex = Regex("""(?<!\d)\d{1,2}[.,]\d{2}(?!\d)""")
    private val symbolTfRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b(?:\s*[,.\-•v▼]?\s*(M1|M5|M15|M30|H1|H4|D1)\b)?""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastStatusMsg = "Xizmat ulandi, MT5 kutilmoqda..."
        startScannerLoop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        scannerJob?.cancel()
        try {
            recognizer.close()
        } catch (_: Exception) {
        }
        instance = null
    }

    private fun startScannerLoop() {
        scannerJob?.cancel()
        scannerJob = CoroutineScope(Dispatchers.Default).launch {
            while (isActive) {
                try {
                    scanFullMt5Screen()
                } catch (e: Exception) {
                    isCapturing = false
                    lastStatusMsg = "Sikl xatosi: ${e.message}"
                }
                // Android 11+ takeScreenshot kamida 1000ms interval talab qiladi
                delay(1100)
            }
        }
    }

    private fun scanFullMt5Screen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            lastStatusMsg = "Android 11+ talab qilinadi"
            return
        }

        if (isCapturing) return
        isCapturing = true

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val hb = screenshot.hardwareBuffer
                    val cs = screenshot.colorSpace
                    var softBitmap: Bitmap? = null
                    try {
                        val hwBitmap = Bitmap.wrapHardwareBuffer(hb, cs)
                        if (hwBitmap != null) {
                            // Nusxa olingandan KEYIN hardwareBuffer yopilishi shart
                            softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()
                        }
                    } catch (e: Exception) {
                        lastStatusMsg = "Tasvir xatosi: ${e.message}"
                    } finally {
                        try {
                            hb.close()
                        } catch (_: Exception) {
                        }
                    }

                    if (softBitmap == null) {
                        isCapturing = false
                        lastStatusMsg = "Ekran buferi bo‘sh keldi"
                        return
                    }

                    val w = softBitmap.width
                    val h = softBitmap.height
                    val bmpRef = softBitmap

                    recognizer.process(InputImage.fromBitmap(bmpRef, 0))
                        .addOnSuccessListener { visionText ->
                            analyzeFullScreenVision(visionText, w, h)
                        }
                        .addOnFailureListener { e ->
                            lastStatusMsg = "O‘qish xatosi: ${e.message}"
                        }
                        .addOnCompleteListener {
                            try {
                                bmpRef.recycle()
                            } catch (_: Exception) {
                            }
                            isCapturing = false
                        }
                }

                override fun onFailure(errorCode: Int) {
                    isCapturing = false
                    lastStatusMsg = when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                            "Maxsus imkoniyatlardan ilovani qayta yoqing!"
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                            "Tezlik cheklovi (1s), kutilmoqda..."
                        else ->
                            "Ekran ruxsati xatosi (kod: $errorCode)"
                    }
                }
            }
        )
    }

    private fun analyzeFullScreenVision(vision: Text, screenW: Int, screenH: Int) {
        data class OcrBox(val text: String, val upper: String, val rect: Rect)
        val boxes = mutableListOf<OcrBox>()
        val overlayRect = FloatingOverlayService.overlayBounds

        for (block in vision.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                if (!overlayRect.isEmpty && overlayRect.contains(r.centerX(), r.centerY())) {
                    continue
                }
                val t = line.text.trim()
                if (t.isNotEmpty()) {
                    boxes.add(OcrBox(t, t.uppercase(Locale.US), r))
                }
            }
        }

        val fullScreenText = boxes.joinToString(" ") { it.upper }

        val isMt5Screen = fullScreenText.contains("SELL") ||
            fullScreenText.contains("BUY") ||
            fullScreenText.contains("ЧАРТЫ") ||
            fullScreenText.contains("КОТИРОВКИ") ||
            fullScreenText.contains("ИСТОРИЯ") ||
            fullScreenText.contains("CHARTS") ||
            fullScreenText.contains("QUOTES") ||
            fullScreenText.contains("HISTORY") ||
            fullScreenText.contains("METATRADER")

        if (!isMt5Screen) {
            screenContextLabel = "Boshqa ilova"
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

        if (fullScreenText.contains("ТОЛЬКО ЗАКРЫВАТЬ") ||
            fullScreenText.contains("CLOSE ONLY") ||
            fullScreenText.contains("MARKET CLOSED") ||
            fullScreenText.contains("РЫНОК ЗАКРЫТ")
        ) {
            screenContextLabel = "Bozor yopiq (Close Only)"
            lastStatusMsg = "Bu juftlikda bozor yopiq! BTCUSDm oching"
            return
        }

        if (fullScreenText.contains("BALANCE") || fullScreenText.contains("БАЛАНС") || fullScreenText.contains("EQUITY")) {
            screenContextLabel = "Balans / Bitimlar oynasi"
            for (b in boxes) {
                if (b.upper.contains("BALANCE") || b.upper.contains("БАЛАНС")) {
                    val balNum = parseCleanPrice(b.upper)
                    if (balNum > 0.0) accountBalanceInfo = TurboEngine.formatPrice(balNum)
                }
            }
            lastStatusMsg = "Savdo uchun pastdan Чарты (Grafik) ga o‘ting"
            return
        }

        if (fullScreenText.contains("КОТИРОВКИ") || fullScreenText.contains("QUOTES")) {
            val hasTopBuySell = boxes.any {
                it.rect.top in (screenH * 0.08).toInt()..(screenH * 0.17).toInt() &&
                (it.upper.contains("SELL") || it.upper.contains("BUY"))
            }
            if (!hasTopBuySell) {
                screenContextLabel = "Kotirovki ro‘yxati"
                lastStatusMsg = "Juftlikni tanlab Чарт (Grafik) ni oching"
                return
            }
        }

        var detectedLot = 0.0
        var detectedSymbol: String? = null
        var detectedTf: String? = null
        var sellRect: Rect? = null
        var buyRect: Rect? = null

        val topZoneMinY = (screenH * 0.08).toInt()
        val topZoneMaxY = (screenH * 0.165).toInt()
        val leftMaxX = (screenW * 0.35).toInt()
        val rightMinX = (screenW * 0.65).toInt()

        val sellPieces = mutableListOf<OcrBox>()
        val buyPieces = mutableListOf<OcrBox>()

        for (b in boxes) {
            val cx = b.rect.centerX()

            if (b.rect.top in topZoneMinY..topZoneMaxY) {
                if (cx <= leftMaxX) {
                    if (b.upper.contains("SELL")) sellRect = b.rect
                    sellPieces.add(b)
                } else if (cx >= rightMinX) {
                    if (b.upper.contains("BUY")) buyRect = b.rect
                    buyPieces.add(b)
                } else {
                    val lotMatch = lotRegex.find(b.upper.replace(",", "."))
                    if (lotMatch != null && detectedLot == 0.0) {
                        detectedLot = lotMatch.value.toDoubleOrNull() ?: 0.0
                    }
                }
            }

            if (b.rect.top in (screenH * 0.15).toInt()..(screenH * 0.28).toInt() && cx < screenW * 0.65) {
                if (!b.upper.contains("SELL") && !b.upper.contains("BUY")) {
                    val m = symbolTfRegex.find(b.text)
                    if (m != null && detectedSymbol == null) {
                        detectedSymbol = m.groupValues[1]
                        val tf = m.groupValues[2]
                        if (tf.isNotBlank()) detectedTf = tf
                    }
                }
            }

            if (b.upper.contains("SELL BY MARKET") || b.upper.contains("SELL ПО РЫНКУ")) {
                sellRect = b.rect
            }
            if (b.upper.contains("BUY BY MARKET") || b.upper.contains("BUY ПО РЫНКУ")) {
                buyRect = b.rect
            }
        }

        val sellJoined = sellPieces.sortedBy { it.rect.left }
            .joinToString("") { it.upper.replace("SELL", "") }
        val buyJoined = buyPieces.sortedBy { it.rect.left }
            .joinToString("") { it.upper.replace("BUY", "") }

        var bidPrice = parseCleanPrice(sellJoined)
        var askPrice = parseCleanPrice(buyJoined)

        if (bidPrice > 0.0 && sellRect == null && sellPieces.isNotEmpty()) {
            sellRect = sellPieces.first().rect
        }
        if (askPrice > 0.0 && buyRect == null && buyPieces.isNotEmpty()) {
            buyRect = buyPieces.first().rect
        }

        if (sellRect == null || buyRect == null) {
            screenContextLabel = "Grafik (Tugmalar yopiq)"
            lastStatusMsg = "MT5 tepa o‘ngdan tezkor SELL/BUY tugmasini yoqing"
            return
        }

        screenContextLabel = if (detectedSymbol != null) {
            "$detectedSymbol (${detectedTf ?: "M5"})"
        } else {
            "Grafik (One-Click faol)"
        }

        if (bidPrice <= 0.0) bidPrice = askPrice
        if (askPrice <= 0.0) askPrice = bidPrice

        if (bidPrice <= 0.0 || askPrice <= 0.0) {
            lastStatusMsg = "Narx topilmadi (S:'$sellJoined' B:'$buyJoined')"
            return
        }

        if (askPrice < bidPrice || (askPrice - bidPrice) / bidPrice > 0.05) {
            return
        }

        val signal = TurboEngine.onExnessTick(detectedSymbol, detectedTf, detectedLot, bidPrice, askPrice)
        latestSignal = signal

        if (!isTurboRunning) {
            lastStatusMsg = "Tayyor! START tugmasini bosing"
            return
        }

        if (signal.action == "WARMING" || signal.action == "SPREAD_HIGH" || signal.action == "LOT_BLOCKED") {
            lastStatusMsg = signal.reasoning
            return
        }

        if (signal.action == "BUY" || signal.action == "SELL") {
            val now = System.currentTimeMillis()
            val leftSec = (cooldownMs - (now - lastTradeTime)) / 1000
            if (leftSec > 0) {
                lastStatusMsg = "Kutish (${leftSec}s) | ${signal.reasoning}"
            } else if (TurboEngine.brainMode == BrainMode.SIGNAL_ONLY) {
                lastTradeTime = now
                playSignalBeep()
                lastStatusMsg = "SIGNAL -> ${signal.reasoning}"
            } else {
                val targetRect = if (signal.action == "BUY") buyRect else sellRect
                val clickX = if (signal.action == "BUY") max(targetRect.centerX().toFloat(), screenW * 0.83f)
                             else min(targetRect.centerX().toFloat(), screenW * 0.17f)
                val clickY = targetRect.centerY().toFloat()

                if (clickAt(clickX, clickY)) {
                    lastTradeTime = now
                    tradesExecutedCount++
                    playSignalBeep()
                    val execPrice = if (signal.action == "BUY") askPrice else bidPrice
                    lastStatusMsg = "OCHILDI #${tradesExecutedCount}: ${signal.action} @ ${TurboEngine.formatPrice(execPrice)}"
                } else {
                    lastStatusMsg = "SIGNAL: ${signal.action} (Tugma bosilmadi)"
                }
            }
        } else {
            lastStatusMsg = signal.reasoning
        }
    }

    private fun parseCleanPrice(raw: String): Double {
        val clean = raw.replace("\n", "")
            .replace(" ", "")
            .replace(",", ".")
            .replace("O", "0")
            .replace("I", "1")
            .replace("L", "1")
            .trim()
        if (clean.isEmpty()) return 0.0

        val decMatch = decimalPriceRegex.find(clean)
        if (decMatch != null) return decMatch.value.toDoubleOrNull() ?: 0.0

        val intMatch = intPriceRegex.find(clean)
        if (intMatch != null) return intMatch.value.toDoubleOrNull() ?: 0.0

        return 0.0
    }

    private fun clickAt(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        if (x <= 0f || y <= 0f) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun playSignalBeep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP, 180)
        } catch (_: Exception) {
        }
    }
}

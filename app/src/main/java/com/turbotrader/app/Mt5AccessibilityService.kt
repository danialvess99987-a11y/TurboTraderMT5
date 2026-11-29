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
import android.view.accessibility.AccessibilityNodeInfo
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.util.Locale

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
    private val intPriceRegex = Regex("""\b\d{4,8}\b""")
    private val lotRegex = Regex("""\b\d{1,2}[.,]\d{2}\b""")
    private val symbolTfRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\s*[,.\-]?\s*(M1|M5|M15|M30|H1|H4|D1)?\b""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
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
                } catch (_: Exception) {
                    isCapturing = false
                }
                delay(450)
            }
        }
    }

    private fun scanFullMt5Screen() {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != "net.metaquotes.metatrader5") {
            screenContextLabel = "Boshqa ilova"
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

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
                    try {
                        val hb = screenshot.hardwareBuffer
                        val cs = screenshot.colorSpace
                        val hwBitmap = Bitmap.wrapHardwareBuffer(hb, cs)
                        hb.close()

                        if (hwBitmap != null) {
                            val softBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                            hwBitmap.recycle()
                            if (softBitmap != null) {
                                val w = softBitmap.width
                                val h = softBitmap.height
                                recognizer.process(InputImage.fromBitmap(softBitmap, 0))
                                    .addOnSuccessListener { visionText ->
                                        analyzeFullScreenVision(visionText, w, h)
                                    }
                                    .addOnCompleteListener {
                                        softBitmap.recycle()
                                        isCapturing = false
                                    }
                                return
                            }
                        }
                        isCapturing = false
                    } catch (_: Exception) {
                        isCapturing = false
                    }
                }

                override fun onFailure(errorCode: Int) {
                    isCapturing = false
                    if (errorCode == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                        lastStatusMsg = "Maxsus imkoniyatlardan ilovani qayta yoqing!"
                    }
                }
            }
        )
    }

    private fun analyzeFullScreenVision(vision: Text, screenW: Int, screenH: Int) {
        data class OcrBox(val text: String, val upper: String, val rect: Rect)
        val boxes = mutableListOf<OcrBox>()

        for (block in vision.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                val t = line.text.trim()
                if (t.isNotEmpty()) {
                    boxes.add(OcrBox(t, t.uppercase(Locale.US), r))
                }
            }
        }

        val fullScreenText = vision.text.uppercase(Locale.US)

        // 1. Bozor yopiqligi xabarini tekshirish
        if (fullScreenText.contains("ТОЛЬКО ЗАКРЫВАТЬ") ||
            fullScreenText.contains("CLOSE ONLY") ||
            fullScreenText.contains("MARKET CLOSED") ||
            fullScreenText.contains("РЫНОК ЗАКРЫТ")
        ) {
            screenContextLabel = "Bozor yopiq (Close Only)"
            lastStatusMsg = "Bu juftlikda bozor yopiq! BTCUSDm oching"
            return
        }

        // 2. Balans / Ochiq bitimlar oynasini tekshirish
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

        // 3. Kotirovki ro'yxati oynasini tekshirish
        if (fullScreenText.contains("КОТИРОВКИ") || fullScreenText.contains("QUOTES")) {
            val hasTopBuySell = boxes.any { it.rect.top < screenH * 0.16 && (it.upper.contains("SELL") || it.upper.contains("BUY")) }
            if (!hasTopBuySell) {
                screenContextLabel = "Kotirovki ro‘yxati"
                lastStatusMsg = "Juftlikni tanlab Чарт (Grafik) ni oching"
                return
            }
        }

        // 4. Grafik yoki Yangi Order oynasidan SELL (Bid), BUY (Ask), Lot, Symbol va Timeframe o'qish
        var bidPrice = 0.0
        var askPrice = 0.0
        var detectedLot = 0.0
        var detectedSymbol: String? = null
        var detectedTf: String? = null
        var sellRect: Rect? = null
        var buyRect: Rect? = null

        val topZoneMaxY = (screenH * 0.18).toInt()
        val leftMaxX = (screenW * 0.36).toInt()
        val rightMinX = (screenW * 0.64).toInt()

        for (b in boxes) {
            val cx = b.rect.centerX()
            val cy = b.rect.centerY()

            // Yuqori tezkor savdo paneli (SELL | 0.01 | BUY)
            if (b.rect.top <= topZoneMaxY) {
                if (cx <= leftMaxX) {
                    if (b.upper.contains("SELL")) sellRect = b.rect
                    val p = parseCleanPrice(b.upper.replace("SELL", ""))
                    if (p > 0.0 && bidPrice == 0.0) {
                        bidPrice = p
                        if (sellRect == null) sellRect = b.rect
                    }
                } else if (cx >= rightMinX) {
                    if (b.upper.contains("BUY")) buyRect = b.rect
                    val p = parseCleanPrice(b.upper.replace("BUY", ""))
                    if (p > 0.0 && askPrice == 0.0) {
                        askPrice = p
                        if (buyRect == null) buyRect = b.rect
                    }
                } else {
                    // O'rta hudud: Lot hajmi (masalan 0.01)
                    val lotMatch = lotRegex.find(b.upper.replace(",", "."))
                    if (lotMatch != null && detectedLot == 0.0) {
                        detectedLot = lotMatch.value.toDoubleOrNull() ?: 0.0
                    }
                }
            }

            // Grafik yuqori chap burchagidagi Aktiv va Taymfreyim (masalan: ETHBTCm, M5)
            if (b.rect.top in (screenH * 0.10).toInt()..(screenH * 0.28).toInt() && cx < screenW * 0.65) {
                if (!b.upper.contains("SELL") && !b.upper.contains("BUY")) {
                    val m = symbolTfRegex.find(b.text)
                    if (m != null && detectedSymbol == null) {
                        detectedSymbol = m.groupValues[1]
                        val tf = m.groupValues[2]
                        if (tf.isNotBlank()) detectedTf = tf
                    }
                }
            }

            // Yangi Order oynasi (SELL BY MARKET / BUY BY MARKET)
            if (b.upper.contains("SELL BY MARKET") || b.upper.contains("SELL ПО РЫНКУ")) {
                sellRect = b.rect
            }
            if (b.upper.contains("BUY BY MARKET") || b.upper.contains("BUY ПО РЫНКУ")) {
                buyRect = b.rect
            }
        }

        // Agar SELL/BUY tugmalari yoqilmagan bo'lsa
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
            lastStatusMsg = "Exness narxlari o‘qilmoqda..."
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
                // Tugmaning markaziy nuqtasini bosish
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

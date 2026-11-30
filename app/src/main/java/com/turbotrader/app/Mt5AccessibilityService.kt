package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class Mt5AccessibilityService : AccessibilityService() {

    companion object {
        var instance: Mt5AccessibilityService? = null
        @Volatile var isTurboRunning = false
        @Volatile var lastTradeTime = 0L
        var cooldownMs = 15_000L
        var ordersPerSignal = 3

        @Volatile var autoCloseEnabled = true
        @Volatile var takeProfitUsd = 0.50
        @Volatile var stopLossUsd = 2.00
        @Volatile var autoReturnToChart = true
        @Volatile var waitUntilPositionsClosed = true
        @Volatile var knownAccountBalance = 0.0

        @Volatile var tradesExecutedCount = 0
        @Volatile var tpClosedCount = 0
        @Volatile var slClosedCount = 0
        @Volatile var sessionNetPnlUsd = 0.0

        @Volatile var latestSignal: ExnessSignal? = null
        @Volatile var screenContextLabel = "MT5 kutilmoqda"
        @Volatile var liveFloatingPnl = ""
        @Volatile var liveFloatingPnlValue: Double? = null
        @Volatile var lastStatusMsg = "MT5 grafik (Chart) oynasini oching"
    }

    private enum class CloseStage { IDLE, TO_TRADE, TAP_BULK_DOTS, TAP_CLOSE_ALL, VERIFY_CLOSED, TO_CHART }
    private data class PosRow(val sym: String, val pnl: Double, val rect: Rect)
    private data class OcrBox(val text: String, val upper: String, val rect: Rect)

    private var scannerJob: Job? = null
    private val isCapturing = AtomicBoolean(false)
    @Volatile private var needXRayNextScan = false
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private val uiHandler = Handler(Looper.getMainLooper())

    private var closeStage = CloseStage.IDLE
    private var closeStartedAt = 0L
    private var closeRetries = 0
    private var closeReason = ""
    private var closePnl = 0.0
    private var lastTabSwitchTime = 0L

    private val decRegex = Regex("""\d{1,7}[.,]\d{1,8}""")
    private val intRegex = Regex("""(?<!\d)\d{4,8}(?!\d)""")
    private val lotRegex = Regex("""(?<!\d)\d{1,2}[.,]\d{2}(?!\d)""")
    private val signedPnlRegex = Regex("""([+-]?\d{1,6}\.\d{2})""")
    private val chartPnlRegex = Regex("""(?:BUY|SELL)\s+\d+[.,]\d+\s*,\s*([+-−–]?\s*\d+[.,]\d{2})\s*USD""", RegexOption.IGNORE_CASE)
    private val posRowRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\s*,\s*(BUY|SELL)\b""", RegexOption.IGNORE_CASE)
    private val pureSymRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b""")
    private val symTfRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b(?:\s*[,.\-•v▼]?\s*(M1|M5|M15|M30|H1|H4|D1)\b)?""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastStatusMsg = "APEX v7.6 ulandi (TP: +$${fmt2(takeProfitUsd)} / SL: -$${fmt2(stopLossUsd)})"
        scannerJob?.cancel()
        scannerJob = CoroutineScope(Dispatchers.Default).launch {
            while (isActive) {
                try { captureScreen() } catch (_: Exception) { isCapturing.set(false) }
                delay(if (closeStage != CloseStage.IDLE) 600L else 1020L)
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        scannerJob?.cancel()
        try { recognizer.close() } catch (_: Exception) {}
        instance = null
    }

    private fun captureScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || !isCapturing.compareAndSet(false, true)) return

        val useXRay = needXRayNextScan || closeStage != CloseStage.IDLE
        if (useXRay) {
            FloatingOverlayService.setXRayMode(true)
            Thread.sleep(45L)
        }

        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(res: ScreenshotResult) {
                val hb = res.hardwareBuffer
                var softBmp: Bitmap? = null
                try {
                    Bitmap.wrapHardwareBuffer(hb, res.colorSpace)?.let { hw ->
                        softBmp = hw.copy(Bitmap.Config.ARGB_8888, false)
                        hw.recycle()
                    }
                } catch (_: Exception) {
                } finally {
                    try { hb.close() } catch (_: Exception) {}
                    if (useXRay) FloatingOverlayService.setXRayMode(false)
                }

                val raw = softBmp ?: run { isCapturing.set(false); return }
                CoroutineScope(Dispatchers.Default).launch {
                    val ow = raw.width
                    val oh = raw.height
                    val scale = if (ow > 720) 720f / ow else 1f
                    val bmp = if (scale < 1f) {
                        Bitmap.createScaledBitmap(raw, (ow * scale).toInt(), (oh * scale).toInt(), true).also { raw.recycle() }
                    } else raw

                    recognizer.process(InputImage.fromBitmap(bmp, 0))
                        .addOnSuccessListener { analyzeVision(it, ow, oh, scale, useXRay) }
                        .addOnCompleteListener {
                            try { bmp.recycle() } catch (_: Exception) {}
                            isCapturing.set(false)
                        }
                }
            }
            override fun onFailure(code: Int) {
                if (useXRay) FloatingOverlayService.setXRayMode(false)
                isCapturing.set(false)
                if (code == ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS) {
                    lastStatusMsg = "Maxsus imkoniyatlardan ilovani qayta yoqing!"
                }
            }
        })
    }

    private fun resetClose() {
        closeStage = CloseStage.IDLE
        closeStartedAt = 0L
        closeRetries = 0
    }

    private fun isTradeScreenDetected(boxes: List<OcrBox>, full: String, h: Int, hasTopBtns: Boolean, symCount: Int): Boolean {
        if (hasTopBtns) return false
        if (posRowRegex.containsMatchIn(full)) return true
        val hasTopUsd = boxes.any { it.rect.top < (h * 0.16).toInt() && it.upper.contains("USD") }
        val hasQuotesRange = full.contains("L:") || full.contains("H:")
        return hasTopUsd && !hasQuotesRange && symCount <= 1
    }

    private fun analyzeVision(vision: Text, w: Int, h: Int, scale: Float, wasXRay: Boolean) {
        val boxes = mutableListOf<OcrBox>()
        val overlay = FloatingOverlayService.overlayBounds
        val inv = if (scale > 0f) 1f / scale else 1f

        for (block in vision.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                val rr = Rect((r.left * inv).toInt(), (r.top * inv).toInt(), (r.right * inv).toInt(), (r.bottom * inv).toInt())
                if (!wasXRay && !overlay.isEmpty && overlay.contains(rr.centerX(), rr.centerY())) continue
                val t = line.text.trim()
                if (t.isNotEmpty()) boxes.add(OcrBox(t, t.uppercase(Locale.US), rr))
            }
        }

        val full = boxes.joinToString(" ") { it.upper }
        val symMatches = pureSymRegex.findAll(boxes.joinToString(" ") { it.text })
            .map { it.groupValues[1] }
            .filter { it != "METATRADER" && it != "CLOSE" && it != "MARKET" }
            .toList()

        val isMt5 = listOf(
            "SELL", "BUY", "USD", "EUR", "BTC", "ETH", "XAU", "L:", "H:",
            "CHARTS", "QUOTES", "TRADE", "CLOSE", "METATRADER"
        ).any { full.contains(it) } || symMatches.isNotEmpty()

        if (!isMt5) {
            needXRayNextScan = false
            screenContextLabel = "Boshqa ilova"
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

        if (closeStage != CloseStage.IDLE && System.currentTimeMillis() - closeStartedAt > 10_000L) resetClose()
        if (closeStage != CloseStage.IDLE) {
            needXRayNextScan = true
            runBulkCloseFlow(boxes, full, w, h, symMatches.size)
            return
        }

        if (listOf("ТОЛЬКО ЗАКРЫВАТЬ", "CLOSE ONLY", "MARKET CLOSED", "РЫНОК ЗАКРЫТ").any { full.contains(it) }) {
            needXRayNextScan = false
            screenContextLabel = "Bozor yopiq"
            lastStatusMsg = "Bu juftlikda bozor yopiq! Boshqa aktiv oching"
            return
        }

        val hasTopBtns = boxes.any {
            it.rect.top in (h * 0.08).toInt()..(h * 0.17).toInt() && (it.upper.contains("SELL") || it.upper.contains("BUY"))
        }

        // 1. TORGOVLYA OYNASI (Ochiq bitimlar nazorati va Guruhli Yopish)
        if (isTradeScreenDetected(boxes, full, h, hasTopBtns, symMatches.size)) {
            needXRayNextScan = true
            screenContextLabel = "TORGOVLYA (TP/SL)"

            for (b in boxes) {
                if (b.rect.top in (h * 0.11).toInt()..(h * 0.25).toInt() && b.rect.centerX() > w * 0.50) {
                    val balVal = parsePnl(b.upper)
                    if (balVal != null && balVal > 50.0) {
                        knownAccountBalance = balVal
                        break
                    }
                }
            }

            val positions = scanPositions(boxes, w, h)
            val topPnl = boxes.firstOrNull { it.rect.top < (h * 0.16).toInt() && it.upper.contains("USD") }?.let { parsePnl(it.upper) }
                ?: positions.sumOf { it.pnl }.takeIf { positions.isNotEmpty() }

            liveFloatingPnlValue = topPnl
            liveFloatingPnl = topPnl?.let { fmtUsd(it) } ?: ""

            if (autoCloseEnabled && positions.isNotEmpty()) {
                pickTargetPos(positions)?.let { target ->
                    val totalPnl = topPnl ?: positions.sumOf { it.pnl }
                    startClose(if (target.pnl >= takeProfitUsd) "TP" else "SL", totalPnl, CloseStage.TAP_BULK_DOTS)
                    runBulkCloseFlow(boxes, full, w, h, symMatches.size)
                    return
                }
            }
            lastStatusMsg = if (positions.isEmpty()) "Ochiq bitim yo‘q — Чарты ga o‘ting"
            else "${positions.size} ta bitim kuzatilmoqda (TP:+${fmt2(takeProfitUsd)}$ SL:-${fmt2(stopLossUsd)}$)"
            return
        }

        // 2. KOTIROVKI RADAR
        if (!hasTopBtns && (full.contains("QUOTES") || full.contains("L:") || full.contains("H:") || symMatches.size >= 2)) {
            needXRayNextScan = true
            screenContextLabel = "KOTIROVKI RADAR"
            val top = TurboEngine.updateQuotesScan(scanQuotes(boxes, w, h)).firstOrNull()
            lastStatusMsg = if (top != null) {
                "Tavsiya: ${top.symbol} (${top.score}%) — grafikni oching!"
            } else {
                "Aktivlar skanerlanmoqda..."
            }
            return
        }

        // 3. GRAFIK OYNASI: Haqiqiy suzuvchi PnL ni tekshirish
        val (triggerPnl, displayPnl) = extractChartPnl(boxes, full, w, h)
        liveFloatingPnlValue = displayPnl
        liveFloatingPnl = displayPnl?.let { fmtUsd(it) } ?: ""

        if (autoCloseEnabled && triggerPnl != null && (triggerPnl >= takeProfitUsd || triggerPnl <= -stopLossUsd)) {
            val now = System.currentTimeMillis()
            if (now - lastTabSwitchTime > 4000L) {
                lastTabSwitchTime = now
                needXRayNextScan = true
                startClose(if (triggerPnl >= takeProfitUsd) "TP" else "SL", displayPnl ?: triggerPnl, CloseStage.TO_TRADE)
                runBulkCloseFlow(boxes, full, w, h, symMatches.size)
                return
            }
        }

        // 4. Narxlar, Lot va Aktivni o'qish
        var lot = 0.0
        var sym: String? = null
        var tf: String? = null
        var sellRect: Rect? = null
        var buyRect: Rect? = null
        val sellParts = mutableListOf<OcrBox>()
        val buyParts = mutableListOf<OcrBox>()

        for (b in boxes) {
            val cx = b.rect.centerX()
            if (b.rect.top in (h * 0.08).toInt()..(h * 0.165).toInt()) {
                when {
                    cx <= w * 0.35 -> { if (b.upper.contains("SELL")) sellRect = b.rect; sellParts.add(b) }
                    cx >= w * 0.65 -> { if (b.upper.contains("BUY")) buyRect = b.rect; buyParts.add(b) }
                    lot == 0.0 -> lotRegex.find(b.upper.replace(",", "."))?.let { lot = it.value.toDoubleOrNull() ?: 0.0 }
                }
            }
            if (sym == null && b.rect.top in (h * 0.15).toInt()..(h * 0.28).toInt() && cx < w * 0.65 && !b.upper.contains("SELL") && !b.upper.contains("BUY")) {
                symTfRegex.find(b.text)?.let {
                    sym = it.groupValues[1]
                    if (it.groupValues[2].isNotBlank()) tf = it.groupValues[2]
                }
            }
            if (b.upper.contains("SELL BY MARKET") || b.upper.contains("SELL ПО РЫНКУ")) sellRect = b.rect
            if (b.upper.contains("BUY BY MARKET") || b.upper.contains("BUY ПО РЫНКУ")) buyRect = b.rect
        }

        val sJoin = sellParts.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("SELL", "") }
        val bJoin = buyParts.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("BUY", "") }
        var bid = parsePrice(sJoin)
        var ask = parsePrice(bJoin)
        if (bid > 0.0 && sellRect == null) sellRect = sellParts.firstOrNull()?.rect
        if (ask > 0.0 && buyRect == null) buyRect = buyParts.firstOrNull()?.rect

        if (sellRect == null || buyRect == null) {
            needXRayNextScan = true
            screenContextLabel = "Grafik (Rentgen skaner)"
            lastStatusMsg = "Tugmalar tekshirilmoqda..."
            return
        }

        needXRayNextScan = false
        screenContextLabel = if (sym != null) "$sym (${tf ?: "M5"}) [X$ordersPerSignal]" else "Grafik [X$ordersPerSignal]"
        if (bid <= 0.0) bid = ask
        if (ask <= 0.0) ask = bid
        if (bid <= 0.0 || ask < bid || (ask - bid) / bid > 0.05) return

        val sig = TurboEngine.onExnessTick(sym, tf, lot, bid, ask)
        latestSignal = sig

        if (!isTurboRunning) { lastStatusMsg = "Tayyor (X$ordersPerSignal)! START bosing"; return }
        if (sig.action in listOf("WARMING", "SPREAD_HIGH", "LOT_BLOCKED")) { lastStatusMsg = sig.reasoning; return }

        if (waitUntilPositionsClosed && displayPnl != null) {
            lastStatusMsg = "Faol bitim (${fmtUsd(displayPnl)}) yopilishi kutilmoqda..."
            return
        }

        if (sig.action == "BUY" || sig.action == "SELL") {
            val now = System.currentTimeMillis()
            val left = (cooldownMs - (now - lastTradeTime)) / 1000
            if (left > 0) {
                lastStatusMsg = "Kutish (${left}s) | ${sig.reasoning}"
            } else if (TurboEngine.brainMode == BrainMode.SIGNAL_ONLY) {
                lastTradeTime = now
                beep(true)
                lastStatusMsg = "SIGNAL -> ${sig.reasoning}"
            } else {
                val cnt = ordersPerSignal.coerceIn(1, 5)
                if (lot > 0.0 && lot * cnt > TurboEngine.maxAllowedLot + 0.0001) {
                    lastStatusMsg = "XAVF: Jami lot ${fmt2(lot * cnt)} limitdan (${fmt2(TurboEngine.maxAllowedLot)}) katta!"
                    return
                }
                lastTradeTime = now
                val rect = if (sig.action == "BUY") buyRect else sellRect
                val cx = if (sig.action == "BUY") max(rect.centerX().toFloat(), w * 0.83f) else min(rect.centerX().toFloat(), w * 0.17f)
                val cy = rect.centerY().toFloat()
                val priceStr = TurboEngine.formatPrice(if (sig.action == "BUY") ask else bid)
                val side = sig.action

                CoroutineScope(Dispatchers.Main).launch {
                    var opened = 0
                    for (i in 1..cnt) {
                        if (!isTurboRunning) break
                        if (tap(cx, cy)) {
                            opened++
                            tradesExecutedCount++
                            lastStatusMsg = "OCHILDI ($opened/$cnt): $side @ $priceStr"
                        }
                        if (i < cnt) delay(230)
                    }
                    if (opened > 0) beep(true)
                }
            }
        } else {
            lastStatusMsg = sig.reasoning
        }
    }

    private fun startClose(reason: String, pnl: Double, stage: CloseStage) {
        closeStage = stage
        closeStartedAt = System.currentTimeMillis()
        closeRetries = 0
        closeReason = reason
        closePnl = pnl
    }

    // Позиции -> ... -> Закрыть все позиции orqali barchasini tezkor yopish
    private fun runBulkCloseFlow(boxes: List<OcrBox>, full: String, w: Int, h: Int, symCount: Int) {
        screenContextLabel = "GURUHLI YOPISH ($closeReason)"
        val label = if (closeReason == "TP") "TP (${fmtUsd(closePnl)})" else "SL (${fmtUsd(closePnl)})"

        // 1. "Закрыть все позиции" / "Close all positions" tugmasi ko'rinsa — darhol bosish
        val closeAllBtn = boxes.firstOrNull {
            listOf("ЗАКРЫТЬ ВСЕ", "CLOSE ALL").any { k -> it.upper.contains(k) }
        }
        if (closeAllBtn != null) {
            lastStatusMsg = "$label -> 'Закрыть все позиции' bosilmoqda..."
            if (tap(closeAllBtn.rect.centerX().toFloat(), closeAllBtn.rect.centerY().toFloat())) {
                closeStage = CloseStage.VERIFY_CLOSED
                closeStartedAt = System.currentTimeMillis()
            }
            return
        }

        // 2. Agar "Групповые операции" oynasi ochilgan bo'lsa — birinchi bandni (y = 82.8%) bosish
        if (full.contains("ГРУППОВЫЕ") || full.contains("BULK OPERATIONS") || full.contains("GROUP OPERATIONS")) {
            lastStatusMsg = "$label -> Barcha bitimlar yopilmoqda..."
            tap(w * 0.38f, h * 0.828f)
            closeStage = CloseStage.VERIFY_CLOSED
            closeStartedAt = System.currentTimeMillis()
            return
        }

        val onTradeScreen = isTradeScreenDetected(boxes, full, h, false, symCount)

        when (closeStage) {
            CloseStage.TO_TRADE -> {
                if (onTradeScreen) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runBulkCloseFlow(boxes, full, w, h, symCount)
                } else {
                    lastStatusMsg = "$label -> Торговля oynasiga o‘tilmoqda..."
                    tap(w * 0.50f, h * 0.89f)
                    if (++closeRetries >= 3) resetClose()
                }
            }

            CloseStage.TAP_BULK_DOTS -> {
                val positions = scanPositions(boxes, w, h)
                if (positions.isEmpty()) {
                    closeStage = CloseStage.TO_CHART
                    return
                }
                closePnl = positions.sumOf { it.pnl }

                // "Позиции" sarlavha qatorini topib, o'ng chetidagi "..." tugmasini (x = 93.3%) bosish
                val posHeader = boxes.firstOrNull {
                    it.rect.top in (h * 0.25).toInt()..(h * 0.38).toInt() &&
                    it.rect.centerX() < w * 0.45 &&
                    (it.upper.contains("ПОЗИЦ") || it.upper.contains("POSITIONS"))
                }
                val headerY = posHeader?.rect?.centerY()?.toFloat() ?: (h * 0.312f)
                val dotsBox = boxes.firstOrNull {
                    it.rect.centerX() > w * 0.84 && abs(it.rect.centerY() - headerY) <= (h * 0.03f)
                }
                val dotsX = dotsBox?.rect?.centerX()?.toFloat() ?: (w * 0.933f)

                lastStatusMsg = "$label -> Позиции (...) ochilmoqda..."
                tap(dotsX, headerY)
                closeStage = CloseStage.TAP_CLOSE_ALL
                closeStartedAt = System.currentTimeMillis()
            }

            CloseStage.TAP_CLOSE_ALL -> {
                if (++closeRetries <= 3) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runBulkCloseFlow(boxes, full, w, h, symCount)
                } else {
                    resetClose()
                }
            }

            CloseStage.VERIFY_CLOSED -> {
                val confirmDialogBtn = boxes.firstOrNull {
                    it.rect.top in (h * 0.45).toInt()..(h * 0.82).toInt() &&
                    listOf("ОК", "OK", "ДА", "YES", "ЗАКРЫТЬ", "CLOSE").contains(it.upper.trim())
                }
                if (confirmDialogBtn != null) {
                    tap(confirmDialogBtn.rect.centerX().toFloat(), confirmDialogBtn.rect.centerY().toFloat())
                    return
                }

                val remaining = scanPositions(boxes, w, h)
                if (remaining.isEmpty()) {
                    if (closeReason == "TP") tpClosedCount++ else slClosedCount++
                    sessionNetPnlUsd += closePnl
                    beep(closeReason == "TP")
                    lastStatusMsg = "YOPILDI ($closeReason): ${fmtUsd(closePnl)}"
                    closeStage = CloseStage.TO_CHART
                    closeStartedAt = System.currentTimeMillis()
                } else if (++closeRetries <= 4) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                } else {
                    resetClose()
                }
            }

            CloseStage.TO_CHART -> {
                if (autoReturnToChart && isTurboRunning) {
                    lastStatusMsg = "Barchasi yopildi! Grafikga qaytilmoqda..."
                    tap(w * 0.30f, h * 0.89f)
                }
                resetClose()
            }

            CloseStage.IDLE -> {}
        }
    }

    private fun pickTargetPos(list: List<PosRow>): PosRow? =
        list.firstOrNull { it.pnl <= -stopLossUsd } ?: list.firstOrNull { it.pnl >= takeProfitUsd }

    private fun scanPositions(boxes: List<OcrBox>, w: Int, h: Int): List<PosRow> {
        val tol = (h * 0.035).toInt()
        return boxes.filter { it.rect.top in (h * 0.24).toInt()..(h * 0.84).toInt() && it.rect.centerX() < w * 0.65 }
            .mapNotNull { b -> posRowRegex.find(b.text)?.let { Pair(it.groupValues[1], b.rect) } }
            .mapNotNull { (sym, rect) ->
                val right = boxes.filter { it.rect.centerX() >= w * 0.65 && abs(it.rect.centerY() - rect.centerY()) <= tol }
                    .minByOrNull { abs(it.rect.centerY() - rect.centerY()) }
                right?.let { parsePnl(it.upper) }?.let { PosRow(sym, it, rect) }
            }
    }

    private fun extractChartPnl(boxes: List<OcrBox>, full: String, w: Int, h: Int): Pair<Double?, Double?> {
        val orderPnls = chartPnlRegex.findAll(full).mapNotNull { parsePnl(it.groupValues[1]) }.toList()
        if (orderPnls.isNotEmpty()) {
            val hit = orderPnls.firstOrNull { it <= -stopLossUsd } ?: orderPnls.firstOrNull { it >= takeProfitUsd }
            val sum = orderPnls.sum()
            return Pair(hit ?: sum, sum)
        }

        val tabBox = boxes.firstOrNull {
            it.rect.centerX() in (w * 0.39).toInt()..(w * 0.61).toInt() && it.rect.top >= (h * 0.84).toInt()
        }
        val tabVal = tabBox?.let { parsePnl(it.upper) }
        if (tabVal != null) {
            if (knownAccountBalance > 0.0 && abs(tabVal - knownAccountBalance) < 5.0) return Pair(null, null)
            if (tabVal > 150.0) { knownAccountBalance = tabVal; return Pair(null, null) }
            val divisor = ordersPerSignal.coerceIn(1, 5)
            val perOrderEst = tabVal / divisor
            return Pair(perOrderEst, tabVal)
        }

        return Pair(null, null)
    }

    private fun scanQuotes(boxes: List<OcrBox>, w: Int, h: Int): List<QuoteRawItem> {
        val tol = (h * 0.045).toInt()
        val syms = boxes.filter { it.rect.top in (h * 0.12).toInt()..(h * 0.88).toInt() && it.rect.centerX() < w * 0.44 }
            .mapNotNull { b ->
                val m = pureSymRegex.find(b.text)
                if (m != null && m.groupValues[1] != "METATRADER") Pair(m.groupValues[1], b.rect) else null
            }

        return syms.mapNotNull { (sym, rect) ->
            var low = 0.0; var high = 0.0
            val prices = mutableListOf<Pair<Int, Double>>()
            for (rb in boxes.filter { it.rect.centerX() >= w * 0.44 && abs(it.rect.centerY() - rect.centerY()) <= tol }) {
                if (rb.upper.contains("L:") || rb.upper.contains("H:")) {
                    val p = rb.upper.split("H:")
                    low = parsePrice(p[0].replace("L:", ""))
                    if (p.size > 1) high = parsePrice(p[1])
                } else {
                    val v = parsePrice(rb.upper)
                    if (v > 0.0) prices.add(Pair(rb.rect.left, v))
                }
            }
            val sorted = prices.sortedBy { it.first }
            val bid = sorted.getOrNull(0)?.second ?: 0.0
            val ask = sorted.getOrNull(1)?.second ?: bid
            if (bid > 0.0 && ask >= bid) QuoteRawItem(sym, bid, ask, low, high) else null
        }
    }

    private fun parsePnl(raw: String): Double? {
        val clean = raw.replace("−", "-").replace("–", "-").replace("—", "-").replace(",", ".")
            .replace(Regex("""([+-])\s+"""), "$1").replace(" ", "").trim()
        return signedPnlRegex.find(clean)?.value?.toDoubleOrNull()
    }

    private fun parsePrice(raw: String): Double {
        val clean = raw.replace("\n", "").replace(" ", "").replace(",", ".").replace("O", "0").replace("I", "1").replace("L", "1").trim()
        return decRegex.find(clean)?.value?.toDoubleOrNull() ?: intRegex.find(clean)?.value?.toDoubleOrNull() ?: 0.0
    }

    private fun fmt2(v: Double) = String.format(Locale.US, "%.2f", v)
    private fun fmtUsd(v: Double) = String.format(Locale.US, "%s%.2f$", if (v > 0.0001) "+" else "", v)

    private fun tap(x: Float, y: Float): Boolean = gesture(Path().apply { moveTo(x, y) }, 65L, x.toInt(), y.toInt())

    private fun gesture(path: Path, dur: Long, tx: Int, ty: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val ob = FloatingOverlayService.overlayBounds
        val passThrough = !ob.isEmpty && ob.contains(tx, ty)
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, dur)).build()
        if (passThrough) {
            FloatingOverlayService.setXRayMode(true)
            uiHandler.postDelayed({ dispatchGesture(g, null, null) }, 35L)
            uiHandler.postDelayed({ FloatingOverlayService.setXRayMode(false) }, dur + 125L)
            return true
        }
        return dispatchGesture(g, null, null)
    }

    private fun beep(ok: Boolean) {
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85).startTone(if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 200) } catch (_: Exception) {}
    }
}

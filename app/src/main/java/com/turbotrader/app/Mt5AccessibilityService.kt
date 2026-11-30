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
import android.view.accessibility.AccessibilityNodeInfo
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
    @Volatile private var positionsLockedInMemory = false
    private var noPositionScansCount = 0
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
        lastStatusMsg = "APEX v9.0 ulandi (TP: +$${fmt2(takeProfitUsd)} / SL: -$${fmt2(stopLossUsd)})"
        scannerJob?.cancel()
        scannerJob = CoroutineScope(Dispatchers.Default).launch {
            while (isActive) {
                try { captureScreen() } catch (_: Exception) { isCapturing.set(false) }
                delay(if (closeStage != CloseStage.IDLE) 600L else 1000L)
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
            Thread.sleep(50L)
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
                    if (useXRay && closeStage == CloseStage.IDLE) {
                        FloatingOverlayService.setXRayMode(false)
                    }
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
        FloatingOverlayService.setXRayMode(false)
    }

    private fun isSubScreen(boxes: List<OcrBox>, full: String, h: Int): Boolean {
        val hasBottomNav = boxes.any { it.rect.top >= (h * 0.85).toInt() }
        val subKeywords = listOf("INDICATORS", "MAIN CHART", "HISTORY", "MESSAGES", "SETTINGS", "MAILBOX", "NEWS")
        return !hasBottomNav || subKeywords.any { full.contains(it) }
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
            .filter { it !in listOf("METATRADER", "CLOSE", "MARKET", "CHART", "TRADE", "QUOTES", "HISTORY") }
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

        val hasTopBtns = boxes.any {
            it.rect.top in (h * 0.08).toInt()..(h * 0.17).toInt() && (it.upper.contains("SELL") || it.upper.contains("BUY"))
        }
        val onTradeScreen = isTradeScreenDetected(boxes, full, h, hasTopBtns, symMatches.size)
        val subScreen = !hasTopBtns && !onTradeScreen && isSubScreen(boxes, full, h)

        // Agar yopish jarayoni 8 soniyadan oshsa, toza holatga qaytarish
        if (closeStage != CloseStage.IDLE && System.currentTimeMillis() - closeStartedAt > 8_000L) resetClose()
        if (closeStage != CloseStage.IDLE) {
            needXRayNextScan = true
            runBulkCloseFlow(boxes, full, w, h, onTradeScreen, hasTopBtns, subScreen)
            return
        }

        if (listOf("ТОЛЬКО ЗАКРЫВАТЬ", "CLOSE ONLY", "MARKET CLOSED", "РЫНОК ЗАКРЫТ").any { full.contains(it) }) {
            needXRayNextScan = false
            screenContextLabel = "Bozor yopiq"
            lastStatusMsg = "Bu juftlikda bozor yopiq! Boshqa aktiv oching"
            return
        }

        // 0. AGAR KERAKSIZ ICHKI MENYU (Индикаторы va h.k.) OCHILGAN BO'LSA — ORQAGA QAYTISH
        if (subScreen) {
            needXRayNextScan = false
            screenContextLabel = "MT5 (Ichki menyu)"
            if (isTurboRunning) {
                lastStatusMsg = "Grafik oynasiga qaytilmoqda..."
                performGlobalAction(GLOBAL_ACTION_BACK)
            } else {
                lastStatusMsg = "Grafik (Чарты) oynasiga qayting"
            }
            return
        }

        // 1. TORGOVLYA OYNASI
        if (onTradeScreen) {
            needXRayNextScan = true
            screenContextLabel = "TORGOVLYA (TP/SL)"

            for (b in boxes) {
                if (b.rect.top in (h * 0.125).toInt()..(h * 0.160).toInt() && b.rect.centerX() > w * 0.50) {
                    val balVal = parsePnl(b.upper)
                    if (balVal != null && balVal > 50.0) {
                        knownAccountBalance = balVal
                        break
                    }
                }
            }

            val positions = scanPositions(boxes, w, h)
            positionsLockedInMemory = positions.isNotEmpty()
            val topPnl = boxes.firstOrNull { it.rect.top < (h * 0.15).toInt() && it.upper.contains("USD") }?.let { parsePnl(it.upper) }
                ?: positions.sumOf { it.pnl }.takeIf { positions.isNotEmpty() }

            liveFloatingPnlValue = topPnl
            liveFloatingPnl = topPnl?.let { fmtUsd(it) } ?: ""

            if (autoCloseEnabled && topPnl != null && (positions.isNotEmpty() || posRowRegex.containsMatchIn(full))) {
                if (topPnl >= takeProfitUsd || topPnl <= -stopLossUsd) {
                    startClose(if (topPnl >= takeProfitUsd) "TP" else "SL", topPnl, CloseStage.TAP_BULK_DOTS)
                    runBulkCloseFlow(boxes, full, w, h, true, false, false)
                    return
                }
            }
            lastStatusMsg = if (positions.isEmpty()) "Ochiq bitim yo‘q — Чарты ga o‘ting"
            else "${positions.size} ta bitim (${liveFloatingPnl}) | TP:+${fmt2(takeProfitUsd)}$ SL:-${fmt2(stopLossUsd)}$"
            return
        }

        // 2. KOTIROVKI RADAR (Faqat haqiqiy Kotirovki oynasida ishlaydi — Grafikda hech qachon ishlamaydi!)
        if (!hasTopBtns && (full.contains("QUOTES") || full.contains("L:") || full.contains("H:"))) {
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

        // 3. GRAFIK OYNASI: BUY va SELL pozitsiyalarining jami PnL ini bir xil aniqlikda tekshirish
        val totalChartPnl = extractTotalChartPnl(boxes, full, w, h)
        liveFloatingPnlValue = totalChartPnl
        liveFloatingPnl = totalChartPnl?.let { fmtUsd(it) } ?: ""

        if (totalChartPnl != null) {
            positionsLockedInMemory = true
            noPositionScansCount = 0
        } else {
            if (++noPositionScansCount >= 3) {
                positionsLockedInMemory = false
            }
        }

        if (autoCloseEnabled && totalChartPnl != null && (totalChartPnl >= takeProfitUsd || totalChartPnl <= -stopLossUsd)) {
            val now = System.currentTimeMillis()
            if (now - lastTabSwitchTime > 3000L) {
                lastTabSwitchTime = now
                needXRayNextScan = true
                startClose(if (totalChartPnl >= takeProfitUsd) "TP" else "SL", totalChartPnl, CloseStage.TO_TRADE)
                runBulkCloseFlow(boxes, full, w, h, false, hasTopBtns, false)
                return
            }
        }

        // 4. Faqat yuqori paneldagi SELL / BUY tugmalarini va Lotni o'qish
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

        if (waitUntilPositionsClosed && (totalChartPnl != null || positionsLockedInMemory)) {
            val pnlTxt = totalChartPnl?.let { " (${fmtUsd(it)})" } ?: ""
            lastStatusMsg = "Faol bitim$pnlTxt yopilishi kutilmoqda..."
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
                if (lot <= 0.0) {
                    needXRayNextScan = true
                    lastStatusMsg = "Himoya: MT5 lot hajmi tekshirilmoqda..."
                    return
                }
                val cnt = ordersPerSignal.coerceIn(1, 5)
                if (lot * cnt > TurboEngine.maxAllowedLot + 0.0001) {
                    lastStatusMsg = "XAVF: Jami lot ${fmt2(lot * cnt)} limitdan (${fmt2(TurboEngine.maxAllowedLot)}) katta!"
                    return
                }

                lastTradeTime = now
                positionsLockedInMemory = true
                noPositionScansCount = 0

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
        FloatingOverlayService.setXRayMode(true)
    }

    // QAT'IY QOIDA: "..." va "Закрыть все позиции" FAQAT Торговля oynasida bosiladi!
    private fun runBulkCloseFlow(
        boxes: List<OcrBox>,
        full: String,
        w: Int,
        h: Int,
        onTradeScreen: Boolean,
        hasTopBtns: Boolean,
        subScreen: Boolean
    ) {
        val label = if (closeReason == "TP") "TP (${fmtUsd(closePnl)})" else "SL (${fmtUsd(closePnl)})"

        if (subScreen) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            closeStage = CloseStage.TO_TRADE
            return
        }

        when (closeStage) {
            CloseStage.TO_TRADE -> {
                if (onTradeScreen) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runBulkCloseFlow(boxes, full, w, h, true, false, false)
                } else {
                    lastStatusMsg = "$label -> Торговля oynasiga o‘tilmoqda..."
                    tap(w * 0.50f, h * 0.89f)
                    if (++closeRetries >= 3) resetClose()
                }
            }

            CloseStage.TAP_BULK_DOTS -> {
                // Agar Торговля oynasida bo'lmasak — hech qachon grafik ustiga bosmaslik!
                if (!onTradeScreen) {
                    closeStage = CloseStage.TO_TRADE
                    return
                }

                val positions = scanPositions(boxes, w, h)
                if (positions.isEmpty() && !posRowRegex.containsMatchIn(full)) {
                    positionsLockedInMemory = false
                    closeStage = CloseStage.TO_CHART
                    return
                }

                if (!clickPositionsDotsNode(w)) {
                    tap(w * 0.933f, h * 0.312f)
                }

                lastStatusMsg = "$label -> Позиции (...) bosildi"
                closeStage = CloseStage.TAP_CLOSE_ALL
                closeStartedAt = System.currentTimeMillis()
            }

            CloseStage.TAP_CLOSE_ALL -> {
                if (!onTradeScreen) {
                    closeStage = CloseStage.TO_TRADE
                    return
                }

                if (!clickCloseAllNode()) {
                    tap(w * 0.40f, h * 0.828f)
                }
                lastStatusMsg = "$label -> Barcha bitimlar yopilmoqda..."
                closeStage = CloseStage.VERIFY_CLOSED
                closeStartedAt = System.currentTimeMillis()
            }

            CloseStage.VERIFY_CLOSED -> {
                if (hasTopBtns) {
                    // MT5 allaqachon Grafik oynasiga qaytgan bo'lsa
                    positionsLockedInMemory = false
                    resetClose()
                    return
                }

                val remaining = scanPositions(boxes, w, h)
                if (remaining.isEmpty() && !posRowRegex.containsMatchIn(full)) {
                    positionsLockedInMemory = false
                    if (closeReason == "TP") tpClosedCount++ else slClosedCount++
                    sessionNetPnlUsd += closePnl
                    beep(closeReason == "TP")
                    lastStatusMsg = "YOPILDI ($closeReason): ${fmtUsd(closePnl)}"
                    closeStage = CloseStage.TO_CHART
                    closeStartedAt = System.currentTimeMillis()
                } else if (++closeRetries <= 2) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                } else {
                    resetClose()
                }
            }

            CloseStage.TO_CHART -> {
                if (hasTopBtns) {
                    resetClose()
                    return
                }
                if (onTradeScreen && autoReturnToChart && isTurboRunning) {
                    lastStatusMsg = "Barchasi yopildi! Grafikga qaytilmoqda..."
                    tap(w * 0.30f, h * 0.89f)
                }
                resetClose()
            }

            CloseStage.IDLE -> {}
        }
    }

    private fun clickPositionsDotsNode(screenW: Int): Boolean {
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val txt = node.text?.toString() ?: ""
            if (txt.equals("Позиции", ignoreCase = true) || txt.equals("Positions", ignoreCase = true)) {
                val parent = node.parent
                if (parent != null) {
                    for (i in 0 until parent.childCount) {
                        val sibling = parent.getChild(i) ?: continue
                        val r = Rect()
                        sibling.getBoundsInScreen(r)
                        if (r.centerX() > screenW * 0.80) {
                            if (sibling.isClickable && sibling.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                            return tap(r.centerX().toFloat(), r.centerY().toFloat())
                        }
                    }
                }
                val rowRect = Rect()
                node.getBoundsInScreen(rowRect)
                if (!rowRect.isEmpty) {
                    return tap(screenW * 0.933f, rowRect.centerY().toFloat())
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    private fun clickCloseAllNode(): Boolean {
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val txt = node.text?.toString() ?: ""
            if (txt.contains("Закрыть все", ignoreCase = true) || txt.contains("Close all", ignoreCase = true)) {
                if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                var p = node.parent
                while (p != null) {
                    if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    p = p.parent
                }
                val r = Rect()
                node.getBoundsInScreen(r)
                if (!r.isEmpty) return tap(r.centerX().toFloat(), r.centerY().toFloat())
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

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

    private fun extractTotalChartPnl(boxes: List<OcrBox>, full: String, w: Int, h: Int): Double? {
        val orderPnls = chartPnlRegex.findAll(full).mapNotNull { parsePnl(it.groupValues[1]) }.toList()
        if (orderPnls.isNotEmpty()) return orderPnls.sum()

        val tabBox = boxes.firstOrNull {
            it.rect.centerX() in (w * 0.39).toInt()..(w * 0.61).toInt() && it.rect.top >= (h * 0.84).toInt()
        }
        val tabVal = tabBox?.let { parsePnl(it.upper) }
        if (tabVal != null) {
            if (knownAccountBalance > 0.0 && abs(tabVal - knownAccountBalance) < 1.5) return null
            if (knownAccountBalance <= 0.0 && tabVal > 500.0) {
                knownAccountBalance = tabVal
                return null
            }
            return tabVal
        }

        return null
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
        val passThrough = closeStage != CloseStage.IDLE || (!ob.isEmpty && ob.contains(tx, ty))
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, dur)).build()
        if (passThrough) {
            FloatingOverlayService.setXRayMode(true)
            uiHandler.postDelayed({ dispatchGesture(g, null, null) }, 35L)
            if (closeStage == CloseStage.IDLE) {
                uiHandler.postDelayed({ FloatingOverlayService.setXRayMode(false) }, dur + 125L)
            }
            return true
        }
        return dispatchGesture(g, null, null)
    }

    private fun beep(ok: Boolean) {
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85).startTone(if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 200) } catch (_: Exception) {}
    }
}

package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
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
        @Volatile var lastStatusMsg = "APEX v13.0 tayyor — ▶ START bosing"
    }

    private enum class Mt5Screen { OTHER_APP, CHART, TRADE, QUOTES, SUBSCREEN }
    private enum class CloseStage { IDLE, TO_TRADE, TAP_BULK_DOTS, TAP_CLOSE_ALL, VERIFY_CLOSED, TO_CHART }
    private enum class PillColor { GRAY, BLUE, RED, UNKNOWN }
    private data class PosRow(val sym: String, val pnl: Double, val rect: Rect)
    private data class OcrBox(val text: String, val upper: String, val rect: Rect)
    private data class NodeInfo(val text: String, val upper: String, val rect: Rect)

    private var scannerJob: Job? = null
    private val isCapturing = AtomicBoolean(false)
    @Volatile private var needXRayNextScan = false
    @Volatile private var positionsLockedInMemory = false
    @Volatile private var xrayHoldUntilMs = 0L
    private var noPositionScansCount = 0
    private var lastBackActionTime = 0L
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
    private val lotRegex = Regex("""(?:^|\s)(\d{1,2}(?:[.,]\d{1,2})?)(?:\s|$)""")
    private val signedPnlRegex = Regex("""([+-]?\d{1,6}\.\d{2})""")
    private val chartPnlRegex = Regex("""(?:BUY|SELL)\s+\d+(?:[.,]\d+)?\s*,\s*([+-−–]?\s*\d+[.,]\d{2})\s*USD""", RegexOption.IGNORE_CASE)
    private val posRowRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\s*,\s*(BUY|SELL)\b""", RegexOption.IGNORE_CASE)
    private val pureSymRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b""")
    private val symTfRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b(?:\s*[,.\-•v▼]?\s*(M1|M5|M15|M30|H1|H4|D1)\b)?""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastStatusMsg = "APEX v13.0 tayyor — ▶ START bosing"
        scannerJob?.cancel()
        scannerJob = CoroutineScope(Dispatchers.Default).launch {
            while (isActive) {
                try { captureScreen() } catch (_: Exception) { isCapturing.set(false) }
                // Yopish jarayonida 380ms (2x tezroq), oddiy kuzatuvda 950ms
                delay(if (isTurboRunning && closeStage != CloseStage.IDLE) 380L else 950L)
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

        if (!isTurboRunning && closeStage != CloseStage.IDLE) {
            resetClose()
        }

        val useXRay = isTurboRunning && (needXRayNextScan || closeStage != CloseStage.IDLE)
        if (useXRay) {
            FloatingOverlayService.setXRayMode(true)
            Thread.sleep(75L)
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
                    if (useXRay && closeStage == CloseStage.IDLE && System.currentTimeMillis() >= xrayHoldUntilMs) {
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
                        .addOnSuccessListener { analyzeVision(it, bmp, ow, oh, scale, useXRay) }
                        .addOnCompleteListener {
                            try { bmp.recycle() } catch (_: Exception) {}
                            isCapturing.set(false)
                        }
                }
            }
            override fun onFailure(code: Int) {
                if (useXRay && System.currentTimeMillis() >= xrayHoldUntilMs) {
                    FloatingOverlayService.setXRayMode(false)
                }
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
        xrayHoldUntilMs = 0L
        FloatingOverlayService.setXRayMode(false)
    }

    // Piksel rangi orqali PnL (KO'K=foyda, QIZIL=zarar) va Balans (KULRANG) ni 100% aniq ajratish
    private fun detectRectTextColor(bmp: Bitmap, origRect: Rect, scale: Float): PillColor {
        if (bmp.isRecycled || origRect.isEmpty) return PillColor.UNKNOWN
        val x1 = (origRect.left * scale).toInt().coerceIn(0, bmp.width - 1)
        val y1 = (origRect.top * scale).toInt().coerceIn(0, bmp.height - 1)
        val x2 = (origRect.right * scale).toInt().coerceIn(x1, bmp.width - 1)
        val y2 = (origRect.bottom * scale).toInt().coerceIn(y1, bmp.height - 1)

        var blueCnt = 0
        var redCnt = 0
        var y = y1
        while (y <= y2) {
            var x = x1
            while (x <= x2) {
                val px = bmp.getPixel(x, y)
                val r = Color.red(px)
                val b = Color.blue(px)
                if (b - r >= 35 && b >= 110) blueCnt++
                else if (r - b >= 35 && r >= 110) redCnt++
                x += 2
            }
            y += 2
        }
        return when {
            redCnt >= 6 && redCnt > blueCnt * 1.4 -> PillColor.RED
            blueCnt >= 6 && blueCnt > redCnt * 1.4 -> PillColor.BLUE
            else -> PillColor.GRAY
        }
    }

    private fun collectVisibleNodes(w: Int, h: Int): Pair<String, List<NodeInfo>> {
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return Pair("", emptyList())
        val pkg = root.packageName?.toString() ?: ""
        val list = mutableListOf<NodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        while (queue.isNotEmpty() && guard++ < 250) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.isEmpty || r.right <= 10 || r.left >= w - 10 || r.bottom <= 10 || r.top >= h - 10) continue

            val t = node.text?.toString()?.trim() ?: ""
            if (t.isNotEmpty()) {
                list.add(NodeInfo(t, t.uppercase(Locale.US), r))
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return Pair(pkg, list)
    }

    // Grafikdagi SELL/BUY panelini 100% aniq tanish (Торговля bilan hech qachon adashmaydi)
    private fun hasChartTradeBar(boxes: List<OcrBox>, w: Int, h: Int): Boolean {
        val topBand = boxes.filter { it.rect.top in (h * 0.085).toInt()..(h * 0.168).toInt() }
        val leftBoxes = topBand.filter { it.rect.centerX() <= w * 0.36 && !it.upper.contains("USD") }
        val rightBoxes = topBand.filter { it.rect.centerX() >= w * 0.64 && !it.upper.contains("USD") }
        if (leftBoxes.isEmpty() || rightBoxes.isEmpty()) return false

        val hasWords = leftBoxes.any { it.upper.contains("SELL") } && rightBoxes.any { it.upper.contains("BUY") }
        if (hasWords) return true

        val lPrice = parsePrice(leftBoxes.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("SELL", "") })
        val rPrice = parsePrice(rightBoxes.sortedBy { it.rect.left }.joinToString("") { it.upper.replace("BUY", "") })
        val yDiff = abs(leftBoxes.first().rect.centerY() - rightBoxes.first().rect.centerY())

        return lPrice > 0.0 && rPrice >= lPrice && (rPrice - lPrice) / lPrice < 0.03 && yDiff < (h * 0.045).toInt()
    }

    private fun detectMt5Screen(
        pkg: String,
        nodes: List<NodeInfo>,
        boxes: List<OcrBox>,
        fullOcr: String,
        h: Int,
        hasTopBtns: Boolean,
        symCount: Int
    ): Mt5Screen {
        val visibleText = (nodes.joinToString(" ") { it.upper } + " " + fullOcr)
        val isMt5Pkg = pkg.contains("metatrader5", ignoreCase = true) ||
            listOf("ТОРГОВЛЯ", "ЧАРТЫ", "КОТИРОВКИ", "БАЛАНС", "СРЕДСТВА", "SELL", "BUY", "CHARTS", "QUOTES", "TRADE", "METATRADER")
                .any { visibleText.contains(it) } || symCount > 0

        if (!isMt5Pkg) return Mt5Screen.OTHER_APP
        if (hasTopBtns) return Mt5Screen.CHART

        val hasBalanceWord = listOf("БАЛАНС", "BALANCE", "СРЕДСТВА", "EQUITY", "МАРЖА", "MARGIN", "ПОЗИЦИИ", "POSITIONS")
            .any { visibleText.contains(it) }
        val topHeaderTrade = nodes.any {
            it.rect.top < (h * 0.12).toInt() && (it.upper.contains("ТОРГОВЛЯ") || it.upper.contains("TRADE"))
        }
        if (hasBalanceWord || topHeaderTrade || posRowRegex.containsMatchIn(visibleText)) {
            return Mt5Screen.TRADE
        }

        val topHeaderQuotes = nodes.any {
            it.rect.top < (h * 0.12).toInt() && (it.upper.contains("КОТИРОВКИ") || it.upper.contains("QUOTES"))
        }
        if (topHeaderQuotes || fullOcr.contains("L:") || fullOcr.contains("H:") || symCount >= 2) {
            return Mt5Screen.QUOTES
        }

        val hasBottomBar = boxes.any { it.rect.top >= (h * 0.84).toInt() } ||
            nodes.any { it.rect.top >= (h * 0.84).toInt() }

        if (!hasBottomBar || listOf("ИНДИКАТОРЫ", "INDICATORS", "ГЛАВНЫЙ ГРАФИК", "MAIN CHART").any { visibleText.contains(it) }) {
            return Mt5Screen.SUBSCREEN
        }

        return Mt5Screen.CHART
    }

    private fun analyzeVision(vision: Text, bmp: Bitmap, w: Int, h: Int, scale: Float, wasXRay: Boolean) {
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

        val (pkg, nodes) = collectVisibleNodes(w, h)
        val full = boxes.joinToString(" ") { it.upper }
        val symMatches = pureSymRegex.findAll(boxes.joinToString(" ") { it.text })
            .map { it.groupValues[1] }
            .filter { it !in listOf("METATRADER", "CLOSE", "MARKET", "CHART", "TRADE", "QUOTES", "HISTORY") }
            .toList()

        val hasTopBtns = hasChartTradeBar(boxes, w, h)
        val screen = detectMt5Screen(pkg, nodes, boxes, full, h, hasTopBtns, symMatches.size)

        if (screen == Mt5Screen.OTHER_APP) {
            needXRayNextScan = false
            resetClose()
            screenContextLabel = "Boshqa ilova"
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

        if (!isTurboRunning && closeStage != CloseStage.IDLE) {
            resetClose()
        }

        if (closeStage != CloseStage.IDLE && System.currentTimeMillis() - closeStartedAt > 7_500L) {
            resetClose()
        }
        if (isTurboRunning && closeStage != CloseStage.IDLE) {
            needXRayNextScan = true
            runBulkCloseFlow(bmp, scale, nodes, boxes, full, w, h, screen, hasTopBtns)
            return
        }

        if (listOf("ТОЛЬКО ЗАКРЫВАТЬ", "CLOSE ONLY", "MARKET CLOSED", "РЫНОК ЗАКРЫТ").any { full.contains(it) }) {
            needXRayNextScan = false
            screenContextLabel = "Bozor yopiq"
            lastStatusMsg = "Bu juftlikda bozor yopiq! Boshqa aktiv oching"
            return
        }

        if (screen == Mt5Screen.SUBSCREEN) {
            needXRayNextScan = false
            screenContextLabel = "MT5 (Ichki menyu)"
            if (isTurboRunning) {
                val now = System.currentTimeMillis()
                if (now - lastBackActionTime > 1800L) {
                    lastBackActionTime = now
                    lastStatusMsg = "Grafik oynasiga qaytilmoqda..."
                    performGlobalAction(GLOBAL_ACTION_BACK)
                }
            } else {
                lastStatusMsg = "Kuzatuv: Grafik (Чарты) ga qayting"
            }
            return
        }

        // 1. TORGOVLYA OYNASI
        if (screen == Mt5Screen.TRADE) {
            needXRayNextScan = isTurboRunning
            screenContextLabel = "TORGOVLYA"

            updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)

            val positions = scanPositions(bmp, scale, nodes, boxes, w, h)
            val hasOpenPos = positions.isNotEmpty() || posRowRegex.containsMatchIn(full)
            positionsLockedInMemory = hasOpenPos

            val topPnlBox = boxes.firstOrNull { it.rect.top < (h * 0.14).toInt() && it.upper.contains("USD") }
            val topPnl = if (hasOpenPos) {
                val parsed = topPnlBox?.let { b ->
                    parsePnl(b.upper)?.let { v -> applyColorSign(v, detectRectTextColor(bmp, b.rect, scale)) }
                }
                parsed ?: positions.sumOf { it.pnl }.takeIf { positions.isNotEmpty() }
            } else null

            liveFloatingPnlValue = topPnl
            liveFloatingPnl = topPnl?.let { fmtUsd(it) } ?: ""

            if (!isTurboRunning) {
                lastStatusMsg = if (hasOpenPos) "${positions.size} ta bitim (${liveFloatingPnl}) — ▶ START bosing"
                else "Balans: ${fmt2(knownAccountBalance)}$ | Savdo uchun Чарты ga o‘ting"
                return
            }

            if (autoCloseEnabled && hasOpenPos && topPnl != null) {
                if (topPnl >= takeProfitUsd || topPnl <= -stopLossUsd) {
                    startClose(if (topPnl >= takeProfitUsd) "TP" else "SL", topPnl, CloseStage.TAP_BULK_DOTS)
                    runBulkCloseFlow(bmp, scale, nodes, boxes, full, w, h, screen, false)
                    return
                }
            }
            lastStatusMsg = if (!hasOpenPos) "Ochiq bitim yo‘q — Чарты ga o‘ting"
            else "${positions.size} ta bitim (${liveFloatingPnl}) | TP:+${fmt2(takeProfitUsd)}$ SL:-${fmt2(stopLossUsd)}$"
            return
        }

        // 2. KOTIROVKI RADAR
        if (screen == Mt5Screen.QUOTES) {
            needXRayNextScan = isTurboRunning
            screenContextLabel = "KOTIROVKI RADAR"
            val top = TurboEngine.updateQuotesScan(scanQuotes(boxes, w, h)).firstOrNull()
            lastStatusMsg = if (top != null) {
                "Tavsiya: ${top.symbol} (${top.score}%) — grafikni oching!"
            } else {
                "Aktivlar skanerlanmoqda..."
            }
            return
        }

        // 3. GRAFIK (CHART) OYNASI: Piksel rangi orqali 100% aniq PnL / Balans farqlash
        val totalChartPnl = extractTotalChartPnl(bmp, scale, nodes, boxes, full, w, h)
        liveFloatingPnlValue = totalChartPnl
        liveFloatingPnl = totalChartPnl?.let { fmtUsd(it) } ?: ""

        if (totalChartPnl != null) {
            positionsLockedInMemory = true
            noPositionScansCount = 0
        } else {
            if (++noPositionScansCount >= 4) {
                positionsLockedInMemory = false
            }
        }

        if (isTurboRunning && autoCloseEnabled && totalChartPnl != null && (totalChartPnl >= takeProfitUsd || totalChartPnl <= -stopLossUsd)) {
            val now = System.currentTimeMillis()
            if (now - lastTabSwitchTime > 2200L) {
                lastTabSwitchTime = now
                needXRayNextScan = true
                startClose(if (totalChartPnl >= takeProfitUsd) "TP" else "SL", totalChartPnl, CloseStage.TO_TRADE)
                runBulkCloseFlow(bmp, scale, nodes, boxes, full, w, h, screen, hasTopBtns)
                return
            }
        }

        // 4. SELL / BUY tugmalari va Lot ni aniq o'qish
        var sym: String? = null
        var tf: String? = null
        var sellRect: Rect? = null
        var buyRect: Rect? = null
        val sellParts = mutableListOf<OcrBox>()
        val buyParts = mutableListOf<OcrBox>()

        for (b in boxes) {
            val cx = b.rect.centerX()
            if (b.rect.top in (h * 0.085).toInt()..(h * 0.168).toInt()) {
                when {
                    cx <= w * 0.36 -> { if (b.upper.contains("SELL")) sellRect = b.rect; sellParts.add(b) }
                    cx >= w * 0.64 -> { if (b.upper.contains("BUY")) buyRect = b.rect; buyParts.add(b) }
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
            needXRayNextScan = isTurboRunning
            screenContextLabel = "Grafik (Tugmalar kutilmoqda)"
            lastStatusMsg = if (isTurboRunning) "Tugmalar tekshirilmoqda..." else "Kuzatuv rejimi — ▶ START bosing"
            return
        }

        // Lot ni aniq SELL/BUY balandligidan (avval Native EditText, keyin OCR) o'qish
        val barTop = min(sellRect.top, buyRect.top) - 18
        val barBot = max(sellRect.bottom, buyRect.bottom) + 18
        val lot = extractLotValue(nodes, boxes, w, barTop, barBot)

        needXRayNextScan = false
        screenContextLabel = if (sym != null) "$sym (${tf ?: "M5"}) [X$ordersPerSignal]" else "Grafik [X$ordersPerSignal]"
        if (bid <= 0.0) bid = ask
        if (ask <= 0.0) ask = bid
        if (bid <= 0.0 || ask < bid || (ask - bid) / bid > 0.05) return

        val sig = TurboEngine.onExnessTick(sym, tf, lot, bid, ask)
        latestSignal = sig

        if (!isTurboRunning) {
            lastStatusMsg = "APEX v13.0 (${sig.confidence}%) — ▶ START bosing"
            return
        }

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
                    lastStatusMsg = "Himoya: MT5 lot hajmi o‘qilmoqda..."
                    return
                }
                val cnt = ordersPerSignal.coerceIn(1, 5)
                if (lot * cnt > TurboEngine.maxAllowedLot + 0.0001) {
                    lastStatusMsg = "XAVF: MT5 lot=${fmt2(lot)} (Jami ${fmt2(lot * cnt)} > ${fmt2(TurboEngine.maxAllowedLot)})! 0.01 qo‘ying!"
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
                        if (i < cnt) delay(210)
                    }
                    if (opened > 0) beep(true)
                }
            }
        } else {
            lastStatusMsg = sig.reasoning
        }
    }

    private fun extractLotValue(nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, barTop: Int, barBot: Int): Double {
        val xMin = (w * 0.37).toInt()
        val xMax = (w * 0.63).toInt()

        for (n in nodes) {
            if (n.rect.centerX() in xMin..xMax && n.rect.centerY() in barTop..barBot) {
                val clean = n.upper.replace(",", ".").trim()
                lotRegex.find(clean)?.groupValues?.get(1)?.toDoubleOrNull()?.let { if (it in 0.01..99.0) return it }
            }
        }
        for (b in boxes) {
            if (b.rect.centerX() in xMin..xMax && b.rect.centerY() in barTop..barBot) {
                val clean = b.upper.replace(",", ".").trim()
                lotRegex.find(clean)?.groupValues?.get(1)?.toDoubleOrNull()?.let { if (it in 0.01..99.0) return it }
            }
        }
        return 0.0
    }

    private fun updateKnownBalanceFromTradeScreen(nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int) {
        val balLabel = nodes.firstOrNull { it.upper.contains("БАЛАНС") || it.upper.contains("BALANCE") }
        if (balLabel != null) {
            val rightNode = nodes.filter {
                it.rect.centerX() > w * 0.50 && abs(it.rect.centerY() - balLabel.rect.centerY()) <= (h * 0.03).toInt()
            }.minByOrNull { abs(it.rect.centerY() - balLabel.rect.centerY()) }
            val v = rightNode?.let { parsePnl(it.upper) }
            if (v != null && v > 0.0) {
                knownAccountBalance = v
                return
            }
        }
        for (b in boxes) {
            if (b.rect.top in (h * 0.12).toInt()..(h * 0.165).toInt() && b.rect.centerX() > w * 0.50) {
                val v = parsePnl(b.upper)
                if (v != null && v > 0.0) {
                    knownAccountBalance = v
                    return
                }
            }
        }
    }

    private fun startClose(reason: String, pnl: Double, stage: CloseStage) {
        if (!isTurboRunning) return
        closeStage = stage
        closeStartedAt = System.currentTimeMillis()
        closeRetries = 0
        closeReason = reason
        closePnl = pnl
        xrayHoldUntilMs = System.currentTimeMillis() + 5000L
        FloatingOverlayService.setXRayMode(true)
    }

    private fun runBulkCloseFlow(
        bmp: Bitmap,
        scale: Float,
        nodes: List<NodeInfo>,
        boxes: List<OcrBox>,
        full: String,
        w: Int,
        h: Int,
        screen: Mt5Screen,
        hasTopBtns: Boolean
    ) {
        if (!isTurboRunning) {
            resetClose()
            return
        }
        val label = if (closeReason == "TP") "TP (${fmtUsd(closePnl)})" else "SL (${fmtUsd(closePnl)})"

        if (screen == Mt5Screen.SUBSCREEN) {
            performGlobalAction(GLOBAL_ACTION_BACK)
            resetClose()
            return
        }

        when (closeStage) {
            CloseStage.TO_TRADE -> {
                if (screen == Mt5Screen.TRADE) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runBulkCloseFlow(bmp, scale, nodes, boxes, full, w, h, screen, false)
                } else if (screen == Mt5Screen.CHART) {
                    lastStatusMsg = "$label -> Торговля oynasiga o‘tilmoqda..."
                    tap(w * 0.50f, h * 0.89f)
                    if (++closeRetries >= 3) resetClose()
                } else {
                    resetClose()
                }
            }

            CloseStage.TAP_BULK_DOTS -> {
                if (screen != Mt5Screen.TRADE) {
                    resetClose()
                    return
                }
                updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)

                val positions = scanPositions(bmp, scale, nodes, boxes, w, h)
                if (positions.isEmpty() && !posRowRegex.containsMatchIn(full)) {
                    positionsLockedInMemory = false
                    resetClose()
                    return
                }

                // 3 bosqichli dinamik "..." nishoni: 1) Native node -> 2) 1-bitim tepasidan -3.2% -> 3) 31.2%
                if (!clickPositionsDotsNode(w)) {
                    val firstRowTop = positions.minOfOrNull { it.rect.top }
                    val dotsY = if (firstRowTop != null) {
                        (firstRowTop - h * 0.032f).coerceIn(h * 0.27f, h * 0.36f)
                    } else {
                        h * 0.312f
                    }
                    tap(w * 0.933f, dotsY)
                }

                lastStatusMsg = "$label -> Позиции (...) bosildi"
                closeStage = CloseStage.TAP_CLOSE_ALL
                closeStartedAt = System.currentTimeMillis()
            }

            CloseStage.TAP_CLOSE_ALL -> {
                if (screen != Mt5Screen.TRADE) {
                    resetClose()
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
                if (hasTopBtns || screen == Mt5Screen.CHART) {
                    positionsLockedInMemory = false
                    resetClose()
                    return
                }
                if (screen == Mt5Screen.TRADE) {
                    updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)
                }

                val remaining = scanPositions(bmp, scale, nodes, boxes, w, h)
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
                if (screen == Mt5Screen.TRADE && autoReturnToChart && isTurboRunning) {
                    updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)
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
            if (!node.isVisibleToUser) continue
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

    private fun scanPositions(bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int): List<PosRow> {
        val tol = (h * 0.035).toInt()
        val combined = mutableListOf<OcrBox>()
        nodes.forEach { combined.add(OcrBox(it.text, it.upper, it.rect)) }
        boxes.forEach { combined.add(it) }

        return combined.filter { it.rect.top in (h * 0.24).toInt()..(h * 0.84).toInt() && it.rect.centerX() < w * 0.65 }
            .mapNotNull { b -> posRowRegex.find(b.text)?.let { Pair(it.groupValues[1], b.rect) } }
            .distinctBy { it.second.centerY() / 25 }
            .mapNotNull { (sym, rect) ->
                val right = combined.filter { it.rect.centerX() >= w * 0.65 && abs(it.rect.centerY() - rect.centerY()) <= tol }
                    .minByOrNull { abs(it.rect.centerY() - rect.centerY()) }
                right?.let { rb ->
                    parsePnl(rb.upper)?.let { v ->
                        val signed = applyColorSign(v, detectRectTextColor(bmp, rb.rect, scale))
                        PosRow(sym, signed, rect)
                    }
                }
            }
    }

    private fun extractTotalChartPnl(bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, full: String, w: Int, h: Int): Double? {
        // 1. Pastki o'rta tugma + PIKSEL RANGI tekshiruvi (eng aniq manba!)
        val tabNode = nodes.firstOrNull {
            it.rect.centerX() in (w * 0.39).toInt()..(w * 0.61).toInt() && it.rect.top >= (h * 0.84).toInt()
        }
        val tabBox = boxes.firstOrNull {
            it.rect.centerX() in (w * 0.39).toInt()..(w * 0.61).toInt() && it.rect.top >= (h * 0.84).toInt()
        }
        val tabRect = tabBox?.rect ?: tabNode?.rect
        val rawTab = (tabNode?.upper ?: tabBox?.upper)?.trim()

        if (tabRect != null && rawTab != null) {
            val tabVal = parsePnl(rawTab)
            if (tabVal != null) {
                val color = detectRectTextColor(bmp, tabRect, scale)
                when (color) {
                    PillColor.GRAY -> {
                        // Kulrang = 100% Balans (ochiq bitim yo'q!)
                        knownAccountBalance = abs(tabVal)
                        return null
                    }
                    PillColor.BLUE -> return abs(tabVal)   // Ko'k = 100% musbat foyda
                    PillColor.RED -> return -abs(tabVal)   // Qizil = 100% manfiy zarar
                    PillColor.UNKNOWN -> {}
                }
            }
        }

        // 2. Zaxira: grafik ustidagi chiziq yozuvi ("SELL 0.01, +1.09 USD")
        val allText = nodes.joinToString(" ") { it.text } + " " + full
        val orderPnls = chartPnlRegex.findAll(allText).mapNotNull { parsePnl(it.groupValues[1]) }.toList()
        if (orderPnls.isNotEmpty()) return orderPnls.sum()

        return null
    }

    private fun applyColorSign(v: Double, color: PillColor): Double = when (color) {
        PillColor.RED -> -abs(v)
        PillColor.BLUE -> abs(v)
        else -> v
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

    private fun tap(x: Float, y: Float): Boolean {
        if (!isTurboRunning) return false
        return gesture(Path().apply { moveTo(x, y) }, 60L, x.toInt(), y.toInt())
    }

    private fun gesture(path: Path, dur: Long, tx: Int, ty: Int): Boolean {
        if (!isTurboRunning || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val ob = FloatingOverlayService.overlayBounds
        val passThrough = closeStage != CloseStage.IDLE || (!ob.isEmpty && ob.contains(tx, ty))
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, dur)).build()
        if (passThrough) {
            val releaseAt = System.currentTimeMillis() + dur + 160L
            if (releaseAt > xrayHoldUntilMs) xrayHoldUntilMs = releaseAt
            FloatingOverlayService.setXRayMode(true)
            uiHandler.postDelayed({ if (isTurboRunning) dispatchGesture(g, null, null) }, 40L)
            if (closeStage == CloseStage.IDLE) {
                uiHandler.postDelayed({
                    if (closeStage == CloseStage.IDLE && System.currentTimeMillis() >= xrayHoldUntilMs - 10L) {
                        FloatingOverlayService.setXRayMode(false)
                    }
                }, dur + 170L)
            }
            return true
        }
        return dispatchGesture(g, null, null)
    }

    private fun beep(ok: Boolean) {
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85).startTone(if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 200) } catch (_: Exception) {}
    }
}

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
        @Volatile var screenInsightLine = ""
        @Volatile var liveFloatingPnl = ""
        @Volatile var liveFloatingPnlValue: Double? = null
        @Volatile var lastStatusMsg = "APEX v15.0 LIVE INTEL — ▶ START bosing"
    }

    private enum class Mt5Screen {
        OTHER_APP, CHART, TRADE, QUOTES, HISTORY, MESSAGES, INDICATORS, ORDER_SCREEN, SIDE_MENU, BULK_MENU, MT5_OTHER
    }
    private enum class CloseStage { IDLE, TO_TRADE, TAP_BULK_DOTS, WAIT_BULK_MENU, VERIFY_CLOSED, TO_CHART }
    private enum class PillColor { GRAY, BLUE, RED, UNKNOWN }
    private data class PosRow(val sym: String, val pnl: Double, val rect: Rect)
    private data class OcrBox(val text: String, val upper: String, val rect: Rect)
    private data class NodeInfo(val text: String, val upper: String, val rect: Rect)

    private var scannerJob: Job? = null
    private val isCapturing = AtomicBoolean(false)
    @Volatile private var currentScreen = Mt5Screen.OTHER_APP
    @Volatile private var needXRayNextScan = false
    @Volatile private var positionsLockedInMemory = false
    @Volatile private var positionLockUntilMs = 0L
    @Volatile private var xrayHoldUntilMs = 0L
    private var noPositionScansCount = 0

    private var closeConfirmStreak = 0
    private var lastCloseDir = ""
    private var openSignalStreak = 0
    private var lastOpenSignalAction = ""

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
        ordersPerSignal = 3
        MarketIntelEngine.start()
        lastStatusMsg = "APEX v15.0 LIVE INTEL — ▶ START bosing"
        scannerJob?.cancel()
        scannerJob = CoroutineScope(Dispatchers.Default).launch {
            while (isActive) {
                try { captureScreen() } catch (_: Exception) { isCapturing.set(false) }
                delay(if (isTurboRunning && closeStage != CloseStage.IDLE) 720L else 950L)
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
        closeConfirmStreak = 0
        lastCloseDir = ""
        xrayHoldUntilMs = 0L
        FloatingOverlayService.setXRayMode(false)
    }

    private fun isMetaTraderPkg(pkg: String): Boolean {
        val p = pkg.lowercase(Locale.US)
        return p.contains("metatrader5") || p.contains("metaquotes")
    }

    private fun detectRectTextColor(bmp: Bitmap, origRect: Rect, scale: Float): PillColor {
        if (bmp.isRecycled || origRect.isEmpty) return PillColor.UNKNOWN
        val x1 = (origRect.left * scale).toInt().coerceIn(0, bmp.width - 1)
        val y1 = (origRect.top * scale).toInt().coerceIn(0, bmp.height - 1)
        val x2 = (origRect.right * scale).toInt().coerceIn(x1, bmp.width - 1)
        val y2 = (origRect.bottom * scale).toInt().coerceIn(y1, bmp.height - 1)

        var blueCnt = 0
        var redCnt = 0
        for (y in y1..y2) {
            for (x in x1..x2) {
                val px = bmp.getPixel(x, y)
                val r = Color.red(px)
                val b = Color.blue(px)
                if (b - r >= 38 && b >= 115) blueCnt++
                else if (r - b >= 38 && r >= 115) redCnt++
            }
        }
        return when {
            redCnt >= 10 && redCnt > blueCnt * 1.6 -> PillColor.RED
            blueCnt >= 10 && blueCnt > redCnt * 1.6 -> PillColor.BLUE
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
        while (queue.isNotEmpty() && guard++ < 280) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.isEmpty || r.right <= 5 || r.left >= w - 5 || r.bottom <= 5 || r.top >= h - 5) continue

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

    // MT5 dagi BARCHA bo'limlarni aniq farqlash (Чарты, Торговля, Котировки, История, Сообщения, Индикаторы, Order, Menyu)
    private fun detectMt5Screen(
        pkg: String,
        nodes: List<NodeInfo>,
        boxes: List<OcrBox>,
        fullOcr: String,
        h: Int,
        hasTopBtns: Boolean
    ): Mt5Screen {
        if (!isMetaTraderPkg(pkg)) return Mt5Screen.OTHER_APP

        val nodeText = nodes.joinToString(" ") { it.upper }
        val visibleText = "$nodeText $fullOcr"
        val topHeaderText = nodes.filter { it.rect.top < (h * 0.13).toInt() }.joinToString(" ") { it.upper }

        // 1. Guruhli yopish menyusi
        val hasBulkMenu = nodes.any {
            listOf("ГРУППОВЫЕ", "ЗАКРЫТЬ ВСЕ", "BULK OPERATIONS", "CLOSE ALL").any { k -> it.upper.contains(k) }
        } || boxes.any {
            it.rect.top >= (h * 0.65).toInt() &&
                listOf("ГРУППОВЫЕ", "ЗАКРЫТЬ ВСЕ", "BULK OPERATIONS", "CLOSE ALL").any { k -> it.upper.contains(k) }
        }
        if (hasBulkMenu) return Mt5Screen.BULK_MENU

        // 2. Order kiritish / Pozitsiyani o'zgartirish oynasi
        if (listOf("НОВЫЙ ОРДЕР", "NEW ORDER", "ИЗМЕНИТЬ ПОЗИЦ", "MODIFY POS", "ИСПОЛНЕНИЕ ПО РЫНКУ", "MARKET EXECUTION", "SELL BY MARKET", "BUY BY MARKET")
                .any { visibleText.contains(it) }) {
            return Mt5Screen.ORDER_SCREEN
        }

        // 3. Indikatorlar oynasi
        if (listOf("ИНДИКАТОРЫ", "INDICATORS", "ГЛАВНЫЙ ГРАФИК", "MAIN CHART").any { visibleText.contains(it) }) {
            return Mt5Screen.INDICATORS
        }

        // 4. Yon menyu / Hisoblar / Sozlamalar / Jurnal
        if (listOf("УПРАВЛЕНИЕ СЧЕТАМИ", "MANAGE ACCOUNTS", "НАСТРОЙКИ", "SETTINGS", "ЖУРНАЛ", "JOURNAL", "О ПРОГРАММЕ", "ABOUT")
                .any { topHeaderText.contains(it) || nodeText.contains("УПРАВЛЕНИЕ СЧЕТАМИ") || nodeText.contains("MANAGE ACCOUNTS") }) {
            return Mt5Screen.SIDE_MENU
        }

        // 5. Grafik (Чарты) — yuqori SELL/BUY paneli orqali 100% aniq
        if (hasTopBtns) return Mt5Screen.CHART

        // 6. Tarix (История) — Торговля dan OLDIN tekshiriladi, chunki ikkalasida ham "Баланс" so'zi bor!
        val isHistory = topHeaderText.contains("ИСТОРИЯ") || topHeaderText.contains("HISTORY") ||
            (listOf("ПРИБЫЛЬ", "PROFIT", "ДЕПОЗИТ", "DEPOSIT", "СДЕЛКИ", "DEALS").any { nodeText.contains(it) } &&
                !nodeText.contains("СВОБОДНАЯ МАРЖА") && !nodeText.contains("FREE MARGIN"))
        if (isHistory) return Mt5Screen.HISTORY

        // 7. Xabarlar / Yangiliklar / Pochta
        if (listOf("СООБЩЕНИЯ", "MESSAGES", "ПОЧТА", "MAILBOX", "НОВОСТИ", "NEWS", "MQL5").any { topHeaderText.contains(it) }) {
            return Mt5Screen.MESSAGES
        }

        // 8. Торговля (Trade)
        val isTrade = topHeaderText.contains("ТОРГОВЛЯ") || topHeaderText.contains("TRADE") ||
            listOf("СРЕДСТВА", "EQUITY", "СВОБОДНАЯ МАРЖА", "FREE MARGIN", "УРОВЕНЬ МАРЖИ", "MARGIN LEVEL").any { nodeText.contains(it) } ||
            posRowRegex.containsMatchIn(visibleText)
        if (isTrade) return Mt5Screen.TRADE

        // 9. Котировки (Quotes)
        if (topHeaderText.contains("КОТИРОВКИ") || topHeaderText.contains("QUOTES") || (fullOcr.contains("L:") && fullOcr.contains("H:"))) {
            return Mt5Screen.QUOTES
        }

        return Mt5Screen.MT5_OTHER
    }

    private fun analyzeVision(vision: Text, bmp: Bitmap, w: Int, h: Int, scale: Float, wasXRay: Boolean) {
        val (pkg, nodes) = collectVisibleNodes(w, h)

        if (pkg.isBlank() || pkg.contains("turbotrader", ignoreCase = true) || pkg.contains("systemui", ignoreCase = true)) {
            return
        }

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
        val hasTopBtns = hasChartTradeBar(boxes, w, h)
        val screen = detectMt5Screen(pkg, nodes, boxes, full, h, hasTopBtns)
        currentScreen = screen

        if (screen == Mt5Screen.OTHER_APP) {
            needXRayNextScan = false
            resetClose()
            openSignalStreak = 0
            screenContextLabel = "Boshqa ilova"
            screenInsightLine = "Tizim kutish holatida (MT5 tashqarisida)"
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

        if (!isTurboRunning) {
            if (closeStage != CloseStage.IDLE) resetClose()
            openSignalStreak = 0
        }

        if (closeStage != CloseStage.IDLE && System.currentTimeMillis() - closeStartedAt > 10_000L) {
            resetClose()
        }
        if (isTurboRunning && closeStage != CloseStage.IDLE) {
            needXRayNextScan = true
            runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
            return
        }

        if (listOf("ТОЛЬКО ЗАКРЫВАТЬ", "CLOSE ONLY", "MARKET CLOSED", "РЫНОК ЗАКРЫТ").any { full.contains(it) }) {
            needXRayNextScan = false
            openSignalStreak = 0
            screenContextLabel = "Bozor yopiq"
            screenInsightLine = "Bu aktivda savdo to‘xtatilgan"
            lastStatusMsg = "Tavsiyadagi faol aktivga o‘ting"
            return
        }

        // --- ONGLI BO'LIM TAHLILLARI (Hech qanday tugma bosmasdan real tahlil!) ---
        when (screen) {
            Mt5Screen.HISTORY -> {
                needXRayNextScan = false
                openSignalStreak = 0
                analyzeHistoryScreen(bmp, scale, nodes, boxes, w, h)
                return
            }
            Mt5Screen.INDICATORS -> {
                needXRayNextScan = false
                openSignalStreak = 0
                analyzeIndicatorsScreen(nodes, boxes, h)
                return
            }
            Mt5Screen.MESSAGES -> {
                needXRayNextScan = false
                openSignalStreak = 0
                val title = extractHeaderTitle(nodes, boxes, h, "Xabarlar / Yangilik")
                screenContextLabel = "XABARLAR"
                screenInsightLine = "Bo‘lim: $title | Internet radar faol"
                lastStatusMsg = "Xabarlar ko‘rib chiqilmoqda (savdo uchun Чарты ga o‘ting)"
                return
            }
            Mt5Screen.ORDER_SCREEN -> {
                needXRayNextScan = false
                openSignalStreak = 0
                val sym = pureSymRegex.find(nodes.joinToString(" ") { it.text } + " " + full)?.groupValues?.get(1) ?: "Aktiv"
                screenContextLabel = "ORDER OYNASI ($sym)"
                screenInsightLine = "Qo‘lda order / SL-TP boshqaruvi aniqlandi"
                lastStatusMsg = "Robot aralashmaydi — amalni yakunlab Чарты ga qayting"
                return
            }
            Mt5Screen.SIDE_MENU -> {
                needXRayNextScan = false
                openSignalStreak = 0
                val title = extractHeaderTitle(nodes, boxes, h, "Sozlamalar / Hisob")
                screenContextLabel = "SOZLAMALAR"
                screenInsightLine = "Bo‘lim: $title | Balans: ${fmt2(knownAccountBalance)}$"
                lastStatusMsg = "Hisob/sozlamalar kuzatilmoqda (robot aralashmaydi)"
                return
            }
            Mt5Screen.BULK_MENU -> {
                needXRayNextScan = false
                openSignalStreak = 0
                screenContextLabel = "GURUHLI MENYU"
                screenInsightLine = "Qo‘lda ochilgan guruhli yopish menyusi"
                lastStatusMsg = "Menyu kuzatilmoqda — robot ruxsatsiz bosmaydi"
                return
            }
            Mt5Screen.MT5_OTHER -> {
                needXRayNextScan = false
                openSignalStreak = 0
                val title = extractHeaderTitle(nodes, boxes, h, "MT5 ichki bo‘limi")
                screenContextLabel = "MT5: ${title.take(18)}"
                screenInsightLine = "Bo‘lim aniqlandi: $title | Intizom: FAOL"
                lastStatusMsg = "Bo‘lim tahlil qilinmoqda (savdo uchun Чарты ga o‘ting)"
                return
            }
            else -> {}
        }

        // 1. TORGOVLYA OYNASI
        if (screen == Mt5Screen.TRADE) {
            needXRayNextScan = isTurboRunning
            openSignalStreak = 0
            screenContextLabel = "TORGOVLYA"

            updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)

            val positions = scanPositions(bmp, scale, nodes, boxes, w, h)
            val hasOpenPos = positions.isNotEmpty() || posRowRegex.containsMatchIn(full)
            positionsLockedInMemory = hasOpenPos
            if (!hasOpenPos) positionLockUntilMs = 0L

            val verifiedPnl = readVerifiedTradePnl(bmp, scale, nodes, boxes, positions, h)
            liveFloatingPnlValue = verifiedPnl
            liveFloatingPnl = verifiedPnl?.let { fmtUsd(it) } ?: ""

            val equity = readRightValueByLabel(nodes, listOf("СРЕДСТВА", "EQUITY"), w, h)
            screenInsightLine = if (hasOpenPos) {
                "Ochiq: ${positions.size} ta | Balans: ${fmt2(knownAccountBalance)}$" + (equity?.let { " | Mablag‘: ${fmt2(it)}$" } ?: "")
            } else {
                "Ochiq bitim yo‘q | Balans: ${fmt2(knownAccountBalance)}$"
            }

            if (!isTurboRunning) {
                lastStatusMsg = if (hasOpenPos) "${positions.size} ta bitim (${liveFloatingPnl}) — ▶ START bosing"
                else "Balans: ${fmt2(knownAccountBalance)}$ | Savdo uchun Чарты ga o‘ting"
                return
            }

            if (autoCloseEnabled && hasOpenPos && verifiedPnl != null) {
                val hitTp = verifiedPnl >= takeProfitUsd
                val hitSl = verifiedPnl <= -stopLossUsd
                if (hitTp || hitSl) {
                    val dir = if (hitTp) "TP" else "SL"
                    closeConfirmStreak = if (lastCloseDir == dir) closeConfirmStreak + 1 else 1
                    lastCloseDir = dir
                    if (closeConfirmStreak >= 2) {
                        startClose(dir, verifiedPnl, CloseStage.TAP_BULK_DOTS)
                        runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                        return
                    }
                    lastStatusMsg = "Tasdiqlanmoqda ($dir ${fmtUsd(verifiedPnl)})..."
                    return
                }
            }
            closeConfirmStreak = 0
            lastCloseDir = ""
            lastStatusMsg = if (!hasOpenPos) "Ochiq bitim yo‘q — Чарты ga o‘ting"
            else "${positions.size} ta bitim (${liveFloatingPnl}) | TP:+${fmt2(takeProfitUsd)}$ SL:-${fmt2(stopLossUsd)}$"
            return
        }

        // 2. KOTIROVKI RADAR
        if (screen == Mt5Screen.QUOTES) {
            needXRayNextScan = false
            openSignalStreak = 0
            closeConfirmStreak = 0
            screenContextLabel = "KOTIROVKI RADAR"
            val scanned = TurboEngine.updateQuotesScan(scanQuotes(boxes, w, h))
            val topLocal = scanned.firstOrNull()
            screenInsightLine = if (topLocal != null) {
                "MT5 spred/impuls: ${topLocal.symbol} (${topLocal.score}%) | ${scanned.size} juftlik"
            } else {
                "MT5 kotirovkalari va Internet radar tahlil qilinmoqda..."
            }
            lastStatusMsg = if (MarketIntelEngine.topWebSymbol.isNotEmpty()) {
                "Tavsiya: ${MarketIntelEngine.topWebSymbol} grafigini oching!"
            } else if (topLocal != null) {
                "Tavsiya: ${topLocal.symbol} (${topLocal.score}%) — grafikni oching!"
            } else {
                "Aktivlar skanerlanmoqda..."
            }
            return
        }

        // 3. GRAFIK (CHART) OYNASI
        val (totalChartPnl, hasOpenPosOnChart) = extractChartPnlStrict(bmp, scale, nodes, boxes, w, h)
        liveFloatingPnlValue = totalChartPnl
        liveFloatingPnl = totalChartPnl?.let { fmtUsd(it) } ?: ""

        if (hasOpenPosOnChart) {
            positionsLockedInMemory = true
            noPositionScansCount = 0
        } else {
            if (System.currentTimeMillis() >= positionLockUntilMs && ++noPositionScansCount >= 5) {
                positionsLockedInMemory = false
            }
        }

        if (isTurboRunning && autoCloseEnabled && hasOpenPosOnChart && totalChartPnl != null) {
            val hitTp = totalChartPnl >= takeProfitUsd
            val hitSl = totalChartPnl <= -stopLossUsd
            if (hitTp || hitSl) {
                val dir = if (hitTp) "TP" else "SL"
                closeConfirmStreak = if (lastCloseDir == dir) closeConfirmStreak + 1 else 1
                lastCloseDir = dir
                if (closeConfirmStreak >= 2) {
                    val now = System.currentTimeMillis()
                    if (now - lastTabSwitchTime > 3000L) {
                        lastTabSwitchTime = now
                        needXRayNextScan = true
                        startClose(dir, totalChartPnl, CloseStage.TO_TRADE)
                        runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                        return
                    }
                } else {
                    lastStatusMsg = "Chegara tekshirilmoqda ($dir: ${fmtUsd(totalChartPnl)})..."
                    return
                }
            } else {
                closeConfirmStreak = 0
                lastCloseDir = ""
            }
        } else {
            closeConfirmStreak = 0
            lastCloseDir = ""
        }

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
            openSignalStreak = 0
            screenContextLabel = "Grafik (Tugmalar kutilmoqda)"
            lastStatusMsg = if (isTurboRunning) "Tugmalar tekshirilmoqda..." else "APEX v15.0 — ▶ START bosing"
            return
        }

        val barTop = min(sellRect.top, buyRect.top) - 18
        val barBot = max(sellRect.bottom, buyRect.bottom) + 18
        val lot = extractLotValue(nodes, boxes, w, barTop, barBot)

        needXRayNextScan = false
        screenContextLabel = if (sym != null) "$sym (${tf ?: "M5"}) [X3]" else "Grafik [X3]"
        if (bid <= 0.0) bid = ask
        if (ask <= 0.0) ask = bid
        if (bid <= 0.0 || ask < bid || (ask - bid) / bid > 0.05) return

        val sig = TurboEngine.onExnessTick(sym, tf, lot, bid, ask)
        latestSignal = sig

        if (!isTurboRunning) {
            openSignalStreak = 0
            lastStatusMsg = "APEX v15.0 (${sig.confidence}%) — ▶ START bosing"
            return
        }

        if (sig.action in listOf("WARMING", "SPREAD_HIGH", "LOT_BLOCKED")) {
            openSignalStreak = 0
            lastStatusMsg = sig.reasoning
            return
        }

        val lockedNow = hasOpenPosOnChart || positionsLockedInMemory || System.currentTimeMillis() < positionLockUntilMs
        if (waitUntilPositionsClosed && lockedNow) {
            openSignalStreak = 0
            val pnlTxt = totalChartPnl?.let { " (${fmtUsd(it)})" } ?: ""
            lastStatusMsg = "Faol bitim$pnlTxt yopilishi kutilmoqda..."
            return
        }

        if (sig.action == "BUY" || sig.action == "SELL") {
            openSignalStreak = if (lastOpenSignalAction == sig.action) openSignalStreak + 1 else 1
            lastOpenSignalAction = sig.action
            if (openSignalStreak < 2) {
                lastStatusMsg = "Signal tasdiqlanmoqda: ${sig.action} X3 (${sig.confidence}%)..."
                return
            }

            val now = System.currentTimeMillis()
            val left = (cooldownMs - (now - lastTradeTime)) / 1000
            if (left > 0) {
                lastStatusMsg = "Kutish (${left}s) | ${sig.reasoning}"
            } else if (TurboEngine.brainMode == BrainMode.SIGNAL_ONLY) {
                lastTradeTime = now
                openSignalStreak = 0
                beep(true)
                lastStatusMsg = "SIGNAL -> ${sig.reasoning}"
            } else {
                if (lot <= 0.0) {
                    needXRayNextScan = true
                    lastStatusMsg = "Himoya: MT5 lot hajmi o‘qilmoqda..."
                    return
                }
                // HAR DOIM 3 TA BITIM (X3)
                val cnt = 3
                if (lot * cnt > TurboEngine.maxAllowedLot + 0.0001) {
                    lastStatusMsg = "XAVF: 3x${fmt2(lot)} = ${fmt2(lot * cnt)} > limit (${fmt2(TurboEngine.maxAllowedLot)})! 0.01 qo‘ying!"
                    return
                }

                lastTradeTime = now
                openSignalStreak = 0
                positionsLockedInMemory = true
                positionLockUntilMs = now + 15_000L
                noPositionScansCount = 0

                val rect = if (sig.action == "BUY") buyRect else sellRect
                val cx = if (sig.action == "BUY") max(rect.centerX().toFloat(), w * 0.83f) else min(rect.centerX().toFloat(), w * 0.17f)
                val cy = rect.centerY().toFloat()
                val priceStr = TurboEngine.formatPrice(if (sig.action == "BUY") ask else bid)

                executeThreeOrdersBurst(cx, cy, sig.action, priceStr)
            }
        } else {
            openSignalStreak = 0
            lastOpenSignalAction = ""
            lastStatusMsg = sig.reasoning
        }
    }

    // Har bir aktivda kafolatlangan 3 ta bitim ochish (panel xalaqit bermasdan ketma-ket 3 tap)
    private fun executeThreeOrdersBurst(cx: Float, cy: Float, side: String, priceStr: String) {
        val cnt = 3
        val ob = FloatingOverlayService.overlayBounds
        val needPass = !ob.isEmpty && ob.contains(cx.toInt(), cy.toInt())
        if (needPass) {
            val holdMs = cnt * 320L + 350L
            xrayHoldUntilMs = max(xrayHoldUntilMs, System.currentTimeMillis() + holdMs)
            FloatingOverlayService.setXRayMode(true)
        }
        CoroutineScope(Dispatchers.Main).launch {
            if (needPass) delay(60L)
            var opened = 0
            for (i in 1..cnt) {
                if (!isTurboRunning || currentScreen != Mt5Screen.CHART || closeStage != CloseStage.IDLE) break
                if (dispatchDirectTap(cx, cy)) {
                    opened++
                    tradesExecutedCount++
                    lastStatusMsg = "OCHILDI ($opened/$cnt): $side @ $priceStr"
                }
                if (i < cnt) delay(280L)
            }
            if (needPass && closeStage == CloseStage.IDLE) {
                delay(150L)
                if (closeStage == CloseStage.IDLE && System.currentTimeMillis() >= xrayHoldUntilMs - 20L) {
                    FloatingOverlayService.setXRayMode(false)
                }
            }
            if (opened > 0) beep(true)
        }
    }

    private fun analyzeHistoryScreen(bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int) {
        val profit = readRightValueByLabel(nodes, listOf("ПРИБЫЛЬ", "PROFIT"), w, h)
        val bal = readRightValueByLabel(nodes, listOf("БАЛАНС", "BALANCE"), w, h)
        if (bal != null && bal > 10.0) knownAccountBalance = bal

        val closedRows = scanPositions(bmp, scale, nodes, boxes, w, h)
        val wins = closedRows.count { it.pnl > 0.001 }
        val losses = closedRows.count { it.pnl < -0.001 }

        screenContextLabel = "TARIX (TAHLIL)"
        val profStr = profit?.let { fmtUsd(it) } ?: "--"
        val balStr = bal?.let { "${fmt2(it)}$" } ?: "${fmt2(knownAccountBalance)}$"
        screenInsightLine = "Tarix foyda: $profStr | Balans: $balStr"
        lastStatusMsg = if (closedRows.isNotEmpty()) {
            "Ko‘ringan bitimlar: $wins yutuq / $losses zarar (Чарты ga o‘ting)"
        } else {
            "Tarix bo‘limi tahlil qilinmoqda (savdo uchun Чарты ga o‘ting)"
        }
    }

    private fun analyzeIndicatorsScreen(nodes: List<NodeInfo>, boxes: List<OcrBox>, h: Int) {
        val header = extractHeaderTitle(nodes, boxes, h, "Indikatorlar")
        val indNames = nodes.filter {
            it.rect.top in (h * 0.17).toInt()..(h * 0.80).toInt() &&
                !it.upper.contains("ГЛАВНЫЙ ГРАФИК") && !it.upper.contains("MAIN CHART") &&
                it.text.length >= 3
        }.map { it.text }.distinct().take(3)

        screenContextLabel = "INDIKATORLAR"
        screenInsightLine = if (indNames.isNotEmpty()) {
            "Faol: ${indNames.joinToString(", ")}"
        } else {
            "$header | Qo‘shimcha indikator yo‘q"
        }
        lastStatusMsg = "Indikatorlar oynasi tahlil qilindi (robot aralashmaydi)"
    }

    private fun extractHeaderTitle(nodes: List<NodeInfo>, boxes: List<OcrBox>, h: Int, fallback: String): String {
        val n = nodes.firstOrNull {
            it.rect.top in (h * 0.04).toInt()..(h * 0.13).toInt() && it.text.length >= 3 && !it.text.contains(":")
        }
        if (n != null) return n.text
        val b = boxes.firstOrNull {
            it.rect.top in (h * 0.04).toInt()..(h * 0.13).toInt() && it.text.length >= 3 && !it.text.contains(":")
        }
        return b?.text ?: fallback
    }

    private fun readRightValueByLabel(nodes: List<NodeInfo>, labels: List<String>, w: Int, h: Int): Double? {
        val lbl = nodes.firstOrNull { n -> labels.any { k -> n.upper.contains(k) } } ?: return null
        val right = nodes.filter {
            it.rect.centerX() > w * 0.50 && abs(it.rect.centerY() - lbl.rect.centerY()) <= (h * 0.032).toInt()
        }.minByOrNull { abs(it.rect.centerY() - lbl.rect.centerY()) }
        return right?.let { parsePnl(it.upper) }
    }

    private fun readVerifiedTradePnl(
        bmp: Bitmap,
        scale: Float,
        nodes: List<NodeInfo>,
        boxes: List<OcrBox>,
        positions: List<PosRow>,
        h: Int
    ): Double? {
        val topBox = boxes.firstOrNull { it.rect.top < (h * 0.14).toInt() && it.upper.contains("USD") }
        if (topBox != null) {
            val v = parsePnl(topBox.upper)
            if (v != null) return applyColorSign(v, detectRectTextColor(bmp, topBox.rect, scale))
        }
        val topNode = nodes.firstOrNull { it.rect.top < (h * 0.14).toInt() && it.upper.contains("USD") }
        if (topNode != null) {
            val v = parsePnl(topNode.upper)
            if (v != null) return applyColorSign(v, detectRectTextColor(bmp, topNode.rect, scale))
        }
        return positions.sumOf { it.pnl }.takeIf { positions.isNotEmpty() }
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
        readRightValueByLabel(nodes, listOf("БАЛАНС", "BALANCE"), w, h)?.let {
            if (it > 0.0) { knownAccountBalance = it; return }
        }
        for (b in boxes) {
            if (b.rect.top in (h * 0.12).toInt()..(h * 0.165).toInt() && b.rect.centerX() > w * 0.50) {
                val v = parsePnl(b.upper)
                if (v != null && v > 0.0) { knownAccountBalance = v; return }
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
        xrayHoldUntilMs = System.currentTimeMillis() + 5500L
        FloatingOverlayService.setXRayMode(true)
    }

    private fun runStrictBulkClose(
        bmp: Bitmap,
        scale: Float,
        nodes: List<NodeInfo>,
        boxes: List<OcrBox>,
        full: String,
        w: Int,
        h: Int,
        screen: Mt5Screen
    ) {
        if (!isTurboRunning) {
            resetClose()
            return
        }
        val label = if (closeReason == "TP") "TP (${fmtUsd(closePnl)})" else "SL (${fmtUsd(closePnl)})"

        if (screen == Mt5Screen.BULK_MENU) {
            val clicked = clickCloseAllNode() || clickCloseAllByOcr(boxes, w, h)
            if (clicked) {
                lastStatusMsg = "$label -> 'Закрыть все позиции' bosildi"
                closeStage = CloseStage.VERIFY_CLOSED
                closeStartedAt = System.currentTimeMillis()
            } else {
                resetClose()
            }
            return
        }

        if (screen != Mt5Screen.CHART && screen != Mt5Screen.TRADE) {
            resetClose()
            return
        }

        when (closeStage) {
            CloseStage.TO_TRADE -> {
                if (screen == Mt5Screen.TRADE) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                } else if (screen == Mt5Screen.CHART) {
                    lastStatusMsg = "$label -> Торговля oynasiga o‘tilmoqda..."
                    if (!clickBottomTabNode(isTrade = true, w = w, h = h)) {
                        tap(w * 0.50f, h * 0.89f)
                    }
                    if (++closeRetries >= 2) resetClose()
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
                    positionLockUntilMs = 0L
                    resetClose()
                    return
                }

                val realPnl = readVerifiedTradePnl(bmp, scale, nodes, boxes, positions, h)
                if (realPnl == null || (realPnl < takeProfitUsd && realPnl > -stopLossUsd)) {
                    lastStatusMsg = "Yopish bekor: haqiqiy PnL (${realPnl?.let { fmtUsd(it) } ?: "--"}) chegarada emas"
                    resetClose()
                    return
                }
                closePnl = realPnl
                closeReason = if (realPnl >= takeProfitUsd) "TP" else "SL"

                val tappedDots = clickPositionsDotsNode(w) || run {
                    val firstRowTop = positions.minOfOrNull { it.rect.top }
                    if (firstRowTop != null) {
                        val dotsY = (firstRowTop - h * 0.032f).coerceIn(h * 0.27f, h * 0.35f)
                        tap(w * 0.933f, dotsY)
                    } else false
                }

                if (tappedDots) {
                    lastStatusMsg = "$label -> Позиции (...) bosildi, menyu kutilmoqda..."
                    closeStage = CloseStage.WAIT_BULK_MENU
                    closeStartedAt = System.currentTimeMillis()
                } else {
                    resetClose()
                }
            }

            CloseStage.WAIT_BULK_MENU -> {
                if (screen == Mt5Screen.TRADE && ++closeRetries <= 1) {
                    closeStage = CloseStage.TAP_BULK_DOTS
                    runStrictBulkClose(bmp, scale, nodes, boxes, full, w, h, screen)
                } else {
                    lastStatusMsg = "Menyu ochilmadi — toza bekor qilindi"
                    resetClose()
                }
            }

            CloseStage.VERIFY_CLOSED -> {
                if (screen == Mt5Screen.CHART) {
                    resetClose()
                    return
                }
                if (screen == Mt5Screen.TRADE) {
                    updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)
                    val remaining = scanPositions(bmp, scale, nodes, boxes, w, h)
                    if (remaining.isEmpty() && !posRowRegex.containsMatchIn(full)) {
                        positionsLockedInMemory = false
                        positionLockUntilMs = 0L
                        if (closeReason == "TP") tpClosedCount++ else slClosedCount++
                        sessionNetPnlUsd += closePnl
                        beep(closeReason == "TP")
                        lastStatusMsg = "YOPILDI ($closeReason): ${fmtUsd(closePnl)}"
                        closeStage = CloseStage.TO_CHART
                        closeStartedAt = System.currentTimeMillis()
                    } else if (++closeRetries >= 3) {
                        resetClose()
                    }
                } else {
                    resetClose()
                }
            }

            CloseStage.TO_CHART -> {
                if (screen == Mt5Screen.TRADE && autoReturnToChart && isTurboRunning) {
                    updateKnownBalanceFromTradeScreen(nodes, boxes, w, h)
                    lastStatusMsg = "Barchasi yopildi! Grafikga qaytilmoqda..."
                    if (!clickBottomTabNode(isTrade = false, w = w, h = h)) {
                        tap(w * 0.30f, h * 0.89f)
                    }
                }
                resetClose()
            }

            CloseStage.IDLE -> {}
        }
    }

    private fun clickBottomTabNode(isTrade: Boolean, w: Int, h: Int): Boolean {
        if (!isTurboRunning) return false
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val keys = if (isTrade) listOf("Торговля", "Trade") else listOf("Чарты", "Charts")
        val targetXMin = if (isTrade) (w * 0.40).toInt() else (w * 0.20).toInt()
        val targetXMax = if (isTrade) (w * 0.60).toInt() else (w * 0.40).toInt()

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
            val r = Rect()
            node.getBoundsInScreen(r)
            if (r.top >= (h * 0.83).toInt() && r.centerX() in targetXMin..targetXMax) {
                val txt = node.text?.toString() ?: ""
                val desc = node.contentDescription?.toString() ?: ""
                if (keys.any { k -> txt.contains(k, ignoreCase = true) || desc.contains(k, ignoreCase = true) }) {
                    if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                    var p = node.parent
                    while (p != null) {
                        if (p.isClickable && p.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                        p = p.parent
                    }
                    return tap(r.centerX().toFloat(), r.centerY().toFloat())
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return false
    }

    private fun clickPositionsDotsNode(screenW: Int): Boolean {
        if (!isTurboRunning) return false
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
        if (!isTurboRunning) return false
        val root = try { rootInActiveWindow } catch (_: Exception) { null } ?: return false
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            if (!node.isVisibleToUser) continue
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

    private fun clickCloseAllByOcr(boxes: List<OcrBox>, w: Int, h: Int): Boolean {
        if (!isTurboRunning) return false
        val btn = boxes.firstOrNull {
            it.rect.top in (h * 0.75).toInt()..(h * 0.88).toInt() &&
                it.rect.centerX() < w * 0.70 &&
                listOf("ЗАКРЫТЬ ВСЕ", "CLOSE ALL").any { k -> it.upper.contains(k) }
        } ?: return false
        return tap(btn.rect.centerX().toFloat(), btn.rect.centerY().toFloat())
    }

    private fun scanPositions(bmp: Bitmap, scale: Float, nodes: List<NodeInfo>, boxes: List<OcrBox>, w: Int, h: Int): List<PosRow> {
        val tol = (h * 0.035).toInt()
        val combined = mutableListOf<OcrBox>()
        nodes.forEach { combined.add(OcrBox(it.text, it.upper, it.rect)) }
        boxes.forEach { combined.add(it) }

        return combined.filter { it.rect.top in (h * 0.24).toInt()..(h * 0.84).toInt() && it.rect.centerX() < w * 0.65 }
            .mapNotNull { b -> posRowRegex.find(b.text)?.let { Pair(it.groupValues[1], b.rect) } }
            .distinctBy { it.second.centerY() / 28 }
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

    private fun extractChartPnlStrict(
        bmp: Bitmap,
        scale: Float,
        nodes: List<NodeInfo>,
        boxes: List<OcrBox>,
        w: Int,
        h: Int
    ): Pair<Double?, Boolean> {
        val linePnls = boxes
            .filter { it.rect.top in (h * 0.17).toInt()..(h * 0.83).toInt() }
            .mapNotNull { b -> chartPnlRegex.find(b.text)?.let { m -> parsePnl(m.groupValues[1])?.let { Pair(b.rect.centerY(), it) } } }
            .distinctBy { it.first / 30 }
            .map { it.second }

        val hasLineOrder = linePnls.isNotEmpty()

        val tabBox = boxes.firstOrNull {
            it.rect.centerX() in (w * 0.41).toInt()..(w * 0.59).toInt() &&
                it.rect.top >= (h * 0.875).toInt() &&
                it.rect.bottom <= (h * 0.935).toInt()
        }
        val tabVal = tabBox?.let { parsePnl(it.upper) }

        if (tabBox != null && tabVal != null) {
            val color = detectRectTextColor(bmp, tabBox.rect, scale)
            val rawStr = tabBox.upper.trim()
            val hasExplicitSign = rawStr.startsWith("+") || rawStr.startsWith("-") || rawStr.startsWith("−")

            val looksLikeKnownBalance = !hasExplicitSign && !hasLineOrder &&
                knownAccountBalance > 50.0 && abs(tabVal) > 50.0 &&
                abs(abs(tabVal) - knownAccountBalance) / knownAccountBalance < 0.08

            if (color == PillColor.GRAY || looksLikeKnownBalance) {
                if (!hasLineOrder) {
                    knownAccountBalance = abs(tabVal)
                    return Pair(null, false)
                }
                return Pair(linePnls.sum(), true)
            }
            if (color == PillColor.BLUE) return Pair(abs(tabVal), true)
            if (color == PillColor.RED) return Pair(-abs(tabVal), true)
        }

        if (hasLineOrder) return Pair(linePnls.sum(), true)
        return Pair(null, false)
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

    private fun dispatchDirectTap(x: Float, y: Float): Boolean {
        if (!isTurboRunning || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0L, 60L))
            .build()
        return dispatchGesture(g, null, null)
    }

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
            val releaseAt = System.currentTimeMillis() + dur + 180L
            if (releaseAt > xrayHoldUntilMs) xrayHoldUntilMs = releaseAt
            FloatingOverlayService.setXRayMode(true)
            uiHandler.postDelayed({ if (isTurboRunning) dispatchGesture(g, null, null) }, 45L)
            if (closeStage == CloseStage.IDLE) {
                uiHandler.postDelayed({
                    if (closeStage == CloseStage.IDLE && System.currentTimeMillis() >= xrayHoldUntilMs - 10L) {
                        FloatingOverlayService.setXRayMode(false)
                    }
                }, dur + 190L)
            }
            return true
        }
        return dispatchGesture(g, null, null)
    }

    private fun beep(ok: Boolean) {
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85).startTone(if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 200) } catch (_: Exception) {}
    }
}

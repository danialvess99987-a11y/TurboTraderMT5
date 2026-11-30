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

    private enum class CloseStage { IDLE, TO_TRADE, OPEN_MENU, CLICK_MENU, CONFIRM, TO_CHART }
    private data class PosRow(val sym: String, val pnl: Double, val rect: Rect)
    private data class OcrBox(val text: String, val upper: String, val rect: Rect)

    private var scannerJob: Job? = null
    private val isCapturing = AtomicBoolean(false)
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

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
    private val chartPnlRegex = Regex("""(?:BUY|SELL)\s+\d+[.,]\d+\s*,\s*([+-−–]?\s*\d+[.,]\d{2})\s*USD""")
    private val posRowRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\s*,\s*(BUY|SELL)\b""")
    private val pureSymRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b""")
    private val symTfRegex = Regex("""\b([A-Z]{5,10}[a-z0-9]{0,3})\b(?:\s*[,.\-•v▼]?\s*(M1|M5|M15|M30|H1|H4|D1)\b)?""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        lastStatusMsg = "APEX v7.1 ulandi (TP: +$${fmt2(takeProfitUsd)} / SL: -$${fmt2(stopLossUsd)})"
        scannerJob?.cancel()
        scannerJob = CoroutineScope(Dispatchers.Default).launch {
            while (isActive) {
                try { captureScreen() } catch (_: Exception) { isCapturing.set(false) }
                delay(if (closeStage != CloseStage.IDLE) 750L else 1020L)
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
                        .addOnSuccessListener { analyzeVision(it, ow, oh, scale) }
                        .addOnCompleteListener {
                            try { bmp.recycle() } catch (_: Exception) {}
                            isCapturing.set(false)
                        }
                }
            }
            override fun onFailure(code: Int) {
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

    private fun analyzeVision(vision: Text, w: Int, h: Int, scale: Float) {
        val boxes = mutableListOf<OcrBox>()
        val overlay = FloatingOverlayService.overlayBounds
        val inv = if (scale > 0f) 1f / scale else 1f

        for (block in vision.textBlocks) {
            for (line in block.lines) {
                val r = line.boundingBox ?: continue
                val rr = Rect((r.left * inv).toInt(), (r.top * inv).toInt(), (r.right * inv).toInt(), (r.bottom * inv).toInt())
                if (!overlay.isEmpty && overlay.contains(rr.centerX(), rr.centerY())) continue
                val t = line.text.trim()
                if (t.isNotEmpty()) boxes.add(OcrBox(t, t.uppercase(Locale.US), rr))
            }
        }

        val full = boxes.joinToString(" ") { it.upper }
        val isMt5 = listOf("SELL", "BUY", "ЧАРТЫ", "КОТИРОВКИ", "ТОРГОВЛЯ", "ЗАКРЫТЬ", "CHARTS", "QUOTES", "TRADE", "CLOSE", "METATRADER").any { full.contains(it) }
        if (!isMt5) {
            screenContextLabel = "Boshqa ilova"
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

        if (closeStage != CloseStage.IDLE && System.currentTimeMillis() - closeStartedAt > 8500L) resetClose()
        if (closeStage != CloseStage.IDLE) {
            runCloseFlow(boxes, full, w, h)
            return
        }

        if (listOf("ТОЛЬКО ЗАКРЫВАТЬ", "CLOSE ONLY", "MARKET CLOSED", "РЫНОК ЗАКРЫТ").any { full.contains(it) }) {
            screenContextLabel = "Bozor yopiq"
            lastStatusMsg = "Bu juftlikda bozor yopiq! Boshqa aktiv oching"
            return
        }

        // 1. TORGOVLYA OYNASI (Balansni eslab qolish va ochiq bitimlarni TP/SL bo'yicha yopish)
        if (listOf("BALANCE", "БАЛАНС", "EQUITY", "СРЕДСТВА").any { full.contains(it) }) {
            screenContextLabel = "TORGOVLYA (TP/SL)"

            // Hisob balansini eslab qolish (masalan: "БАЛАНС: 2 999.62")
            for (b in boxes) {
                if (b.upper.contains("БАЛАНС") || b.upper.contains("BALANCE")) {
                    val balRowRight = boxes.filter {
                        it.rect.centerX() > w * 0.50 && abs(it.rect.centerY() - b.rect.centerY()) <= (h * 0.03).toInt()
                    }.minByOrNull { abs(it.rect.centerY() - b.rect.centerY()) }
                    val balVal = balRowRight?.let { parsePnl(it.upper) } ?: parsePnl(b.upper)
                    if (balVal != null && balVal > 0.0) knownAccountBalance = balVal
                }
            }

            val positions = scanPositions(boxes, w, h)
            val topPnl = boxes.firstOrNull { it.rect.top < h * 0.16 && it.upper.contains("USD") }?.let { parsePnl(it.upper) }
                ?: positions.sumOf { it.pnl }.takeIf { positions.isNotEmpty() }

            liveFloatingPnlValue = topPnl
            liveFloatingPnl = topPnl?.let { fmtUsd(it) } ?: ""

            if (autoCloseEnabled && positions.isNotEmpty()) {
                pickTargetPos(positions)?.let { target ->
                    startClose(if (target.pnl >= takeProfitUsd) "TP" else "SL", target.pnl, CloseStage.OPEN_MENU)
                    runCloseFlow(boxes, full, w, h)
                    return
                }
            }
            lastStatusMsg = if (positions.isEmpty()) "Ochiq bitim yo‘q — Чарты ga o‘ting"
            else "${positions.size} ta bitim kuzatilmoqda (TP:+${fmt2(takeProfitUsd)}$ SL:-${fmt2(stopLossUsd)}$)"
            return
        }

        // 2. KOTIROVKI RADAR
        if (full.contains("КОТИРОВКИ") || full.contains("QUOTES")) {
            val hasTopBtns = boxes.any { it.rect.top in (h * 0.08).toInt()..(h * 0.17).toInt() && (it.upper.contains("SELL") || it.upper.contains("BUY")) }
            if (!hasTopBtns) {
                screenContextLabel = "KOTIROVKI RADAR"
                val top = TurboEngine.updateQuotesScan(scanQuotes(boxes, w, h)).firstOrNull()
                lastStatusMsg = if (top != null) "Tavsiya: ${top.symbol} (${top.score}%) — grafikni oching!" else "Aktivlar skanerlanmoqda..."
                return
            }
        }

        // 3. GRAFIK OYNASI: Haqiqiy suzuvchi PnL ni Balansdan ajratib tekshirish
        val (triggerPnl, displayPnl) = extractChartPnl(boxes, full, w, h)
        liveFloatingPnlValue = displayPnl
        liveFloatingPnl = displayPnl?.let { fmtUsd(it) } ?: ""

        if (autoCloseEnabled && triggerPnl != null && (triggerPnl >= takeProfitUsd || triggerPnl <= -stopLossUsd)) {
            val now = System.currentTimeMillis()
            if (now - lastTabSwitchTime > 4500L) {
                lastTabSwitchTime = now
                startClose(if (triggerPnl >= takeProfitUsd) "TP" else "SL", triggerPnl, CloseStage.TO_TRADE)
                runCloseFlow(boxes, full, w, h)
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
            screenContextLabel = "Grafik (Tugmalar yopiq)"
            lastStatusMsg = "MT5 tepa o‘ngdan SELL/BUY tugmasini yoqing"
            return
        }

        screenContextLabel = if (sym != null) "$sym (${tf ?: "M5"}) [X$ordersPerSignal]" else "Grafik [X$ordersPerSignal]"
        if (bid <= 0.0) bid = ask
        if (ask <= 0.0) ask = bid
        if (bid <= 0.0 || ask < bid || (ask - bid) / bid > 0.05) return

        val sig = TurboEngine.onExnessTick(sym, tf, lot, bid, ask)
        latestSignal = sig

        if (!isTurboRunning) { lastStatusMsg = "Tayyor (X$ordersPerSignal)! START bosing"; return }
        if (sig.action in listOf("WARMING", "SPREAD_HIGH", "LOT_BLOCKED")) { lastStatusMsg = sig.reasoning; return }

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

    private fun runCloseFlow(boxes: List<OcrBox>, full: String, w: Int, h: Int) {
        screenContextLabel = "AVTO YOPISH ($closeReason)"
        val label = if (closeReason == "TP") "TP (${fmtUsd(closePnl)})" else "SL (${fmtUsd(closePnl)})"

        val confirmBtn = boxes.firstOrNull {
            (it.upper.contains("ЗАКРЫТЬ С") || it.upper.contains("CLOSE WITH") ||
            (it.rect.top > h * 0.72 && (it.upper.contains("ЗАКРЫТЬ") || it.upper.contains("CLOSE")))) &&
            !it.upper.contains("ТОЛЬКО ЗАКРЫВАТЬ")
        }
        if (confirmBtn != null) {
            if (tap(confirmBtn.rect.centerX().toFloat(), confirmBtn.rect.centerY().toFloat())) {
                if (closeReason == "TP") tpClosedCount++ else slClosedCount++
                sessionNetPnlUsd += closePnl
                beep(closeReason == "TP")
                lastStatusMsg = "YOPILDI ($closeReason): ${fmtUsd(closePnl)}"
                closeStage = CloseStage.TO_CHART
                closeStartedAt = System.currentTimeMillis()
            }
            return
        }

        val menuItem = boxes.firstOrNull {
            listOf("ЗАКРЫТЬ ПОЗИЦИЮ", "CLOSE POSITION", "ЗАКРЫТЬ ОРДЕР", "CLOSE ORDER").any { k -> it.upper.contains(k) }
        }
        if (menuItem != null) {
            lastStatusMsg = "$label -> Yopish bosilmoqda..."
            tap(menuItem.rect.centerX().toFloat(), menuItem.rect.centerY().toFloat())
            closeStage = CloseStage.CONFIRM
            closeStartedAt = System.currentTimeMillis()
            return
        }

        when (closeStage) {
            CloseStage.TO_TRADE -> {
                if (listOf("BALANCE", "БАЛАНС", "ПОЗИЦИИ", "POSITIONS").any { full.contains(it) }) {
                    closeStage = CloseStage.OPEN_MENU
                    runCloseFlow(boxes, full, w, h)
                } else {
                    lastStatusMsg = "$label -> Торговля oynasiga o‘tilmoqda..."
                    tap(w * 0.50f, h * 0.885f)
                    if (++closeRetries >= 3) resetClose()
                }
            }
            CloseStage.OPEN_MENU -> {
                val target = pickTargetPos(scanPositions(boxes, w, h))
                if (target == null) { closeStage = CloseStage.TO_CHART; return }
                closePnl = target.pnl
                closeReason = if (target.pnl >= takeProfitUsd) "TP" else "SL"
                val y = target.rect.centerY().toFloat()
                if (closeRetries < 2) {
                    lastStatusMsg = "$label -> ${target.sym} menyusi ochilmoqda..."
                    longPress(w * 0.45f, y)
                    closeRetries++
                    closeStage = CloseStage.CLICK_MENU
                } else {
                    swipeLeft(w * 0.85f, w * 0.30f, y)
                    if (++closeRetries >= 4) resetClose()
                }
            }
            CloseStage.CLICK_MENU -> closeStage = CloseStage.OPEN_MENU
            CloseStage.CONFIRM -> if (++closeRetries >= 4) resetClose()
            CloseStage.TO_CHART -> {
                if (autoCloseEnabled && pickTargetPos(scanPositions(boxes, w, h)) != null) {
                    closeRetries = 0
                    closeStage = CloseStage.OPEN_MENU
                    return
                }
                if (autoReturnToChart && isTurboRunning) {
                    lastStatusMsg = "Grafikga qaytilmoqda..."
                    tap(w * 0.30f, h * 0.885f)
                }
                resetClose()
            }
            CloseStage.IDLE -> {}
        }
    }

    private fun pickTargetPos(list: List<PosRow>): PosRow? =
        list.firstOrNull { it.pnl <= -stopLossUsd } ?: list.firstOrNull { it.pnl >= takeProfitUsd }

    private fun scanPositions(boxes: List<OcrBox>, w: Int, h: Int): List<PosRow> {
        val tol = (h * 0.032).toInt()
        return boxes.filter { it.rect.top in (h * 0.24).toInt()..(h * 0.84).toInt() && it.rect.centerX() < w * 0.65 }
            .mapNotNull { b -> posRowRegex.find(b.text)?.let { Pair(it.groupValues[1], b.rect) } }
            .mapNotNull { (sym, rect) ->
                val right = boxes.filter { it.rect.centerX() >= w * 0.65 && abs(it.rect.centerY() - rect.centerY()) <= tol }
                    .minByOrNull { abs(it.rect.centerY() - rect.centerY()) }
                right?.let { parsePnl(it.upper) }?.let { PosRow(sym, it, rect) }
            }
    }

    // Qaytaradi: Pair(TP/SL ni ishga tushiruvchi bitta bitim PnL, Ekranda ko'rsatiladigan jami PnL)
    private fun extractChartPnl(boxes: List<OcrBox>, full: String, w: Int, h: Int): Pair<Double?, Double?> {
        // 1. Grafikdagi barcha ochiq order chiziqlarini o'qish (masalan: "SELL 0.01, -0.38 USD")
        val orderPnls = chartPnlRegex.findAll(full).mapNotNull { parsePnl(it.groupValues[1]) }.toList()
        if (orderPnls.isNotEmpty()) {
            val hit = orderPnls.firstOrNull { it <= -stopLossUsd } ?: orderPnls.firstOrNull { it >= takeProfitUsd }
            val sum = orderPnls.sum()
            return Pair(hit ?: sum, sum)
        }

        // 2. Pastki o'rtadagi Торговля tabidagi raqamni tekshirish (Balans bilan adashtirmaslik!)
        val tabBox = boxes.firstOrNull {
            it.rect.centerX() in (w * 0.39).toInt()..(w * 0.61).toInt() && it.rect.top >= (h * 0.84).toInt()
        }
        val tabVal = tabBox?.let { parsePnl(it.upper) }
        if (tabVal != null) {
            // Agar raqam hisob balansiga teng bo'lsa yoki 150$ dan katta bo'lsa — bu Balans, ochiq bitim yo'q!
            if (knownAccountBalance > 0.0 && abs(tabVal - knownAccountBalance) < 5.0) {
                return Pair(null, null)
            }
            if (tabVal > 150.0) {
                knownAccountBalance = tabVal
                return Pair(null, null)
            }
            return Pair(tabVal, tabVal)
        }

        return Pair(null, null)
    }

    private fun scanQuotes(boxes: List<OcrBox>, w: Int, h: Int): List<QuoteRawItem> {
        val tol = (h * 0.045).toInt()
        val syms = boxes.filter { it.rect.top in (h * 0.14).toInt()..(h * 0.88).toInt() && it.rect.centerX() < w * 0.44 }
            .mapNotNull { b -> if (!b.upper.contains("КОТИРОВКИ") && !b.upper.contains("QUOTES")) pureSymRegex.find(b.text)?.let { Pair(it.groupValues[1], b.rect) } else null }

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

    private fun tap(x: Float, y: Float): Boolean = gesture(Path().apply { moveTo(x, y) }, 65L)
    private fun longPress(x: Float, y: Float): Boolean = gesture(Path().apply { moveTo(x, y) }, 650L)
    private fun swipeLeft(x1: Float, x2: Float, y: Float): Boolean = gesture(Path().apply { moveTo(x1, y); lineTo(x2, y) }, 260L)

    private fun gesture(path: Path, dur: Long): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, dur)).build(), null, null)
    }

    private fun beep(ok: Boolean) {
        try { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85).startTone(if (ok) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_NACK, 200) } catch (_: Exception) {}
    }
}

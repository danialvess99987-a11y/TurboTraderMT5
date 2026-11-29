package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.abs

class Mt5AccessibilityService : AccessibilityService() {

    companion object {
        var instance: Mt5AccessibilityService? = null
        @Volatile var isTurboRunning: Boolean = false
        @Volatile var lastTradeTime: Long = 0L
        var cooldownMs: Long = 15_000L
        @Volatile var tradesExecutedCount: Int = 0
        @Volatile var latestSignal: ExnessSignal? = null
        @Volatile var lastStatusMsg: String = "MT5 grafik (Chart) oynasini oching"
    }

    private data class ScreenNode(
        val text: String,
        val rect: Rect,
        val node: AccessibilityNodeInfo
    )

    private var scannerJob: Job? = null
    private val decimalPriceRegex = Regex("""\d{1,7}[.,]\d{1,8}""")
    private val intPriceRegex = Regex("""\b\d{4,8}\b""")
    private val symbolRegex = Regex("""\b[A-Z]{6,10}[a-z0-9]{0,3}\b""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        startScannerLoop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName?.toString() == "net.metaquotes.metatrader5") {
            scanMt5Window()
        }
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        scannerJob?.cancel()
        instance = null
    }

    private fun startScannerLoop() {
        scannerJob?.cancel()
        scannerJob = CoroutineScope(Dispatchers.Default).launch {
            while (isActive) {
                try {
                    scanMt5Window()
                } catch (_: Exception) {
                }
                delay(200)
            }
        }
    }

    private fun scanMt5Window() {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != "net.metaquotes.metatrader5") {
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

        val screenWidth = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val screenHeight = resources.displayMetrics.heightPixels.coerceAtLeast(1)

        val allNodes = mutableListOf<ScreenNode>()
        collectAllNodes(root, allNodes)

        // 1. SELL va BUY tugmalarining ekran koordinatalarini topish
        val sellNode = findOrderNode(allNodes, "SELL")
        val buyNode = findOrderNode(allNodes, "BUY")

        if (sellNode == null || buyNode == null) {
            lastStatusMsg = "MT5 da SELL/BUY tezkor tugmasini yoqing!"
            return
        }

        var bidPrice = 0.0
        var askPrice = 0.0

        // 2. Yuqori paneldagi SELL (chap) va BUY (o'ng) hududlaridan narxlarni o'qish (o'rtadagi 0.01 lotga tegmaydi)
        val topBarLimit = (screenHeight * 0.28).toInt()
        val leftZoneLimit = (screenWidth * 0.34).toInt()
        val rightZoneStart = (screenWidth * 0.66).toInt()

        for (item in allNodes) {
            if (item.rect.top > topBarLimit) continue
            val upper = item.text.uppercase(Locale.US)
            if (upper == "SELL" || upper == "BUY") continue

            val cleaned = upper.replace("SELL", "").replace("BUY", "").trim()
            val price = parsePrice(cleaned)
            if (price <= 0.0) continue

            val cx = item.rect.centerX()
            if (cx <= leftZoneLimit && bidPrice == 0.0) {
                bidPrice = price
            } else if (cx >= rightZoneStart && askPrice == 0.0) {
                askPrice = price
            }
        }

        // 3. Zaxira usul: agar tugma ichidagi narx rasm (Canvas) bo'lsa, o'ng shkaladagi qizil/yashil joriy narxdan olish
        if (bidPrice <= 0.0 || askPrice <= 0.0) {
            val scaleLeft = (screenWidth * 0.74).toInt()
            val scaleTop = (screenHeight * 0.14).toInt()
            val scaleBottom = (screenHeight * 0.85).toInt()

            val scalePrices = allNodes
                .filter { it.rect.left >= scaleLeft && it.rect.top >= scaleTop && it.rect.bottom <= scaleBottom }
                .mapNotNull { parsePrice(it.text).takeIf { p -> p > 0.0 } }
                .distinct()
                .sortedDescending()

            if (scalePrices.size >= 5) {
                val diffs = mutableListOf<Double>()
                for (i in 0 until scalePrices.size - 1) {
                    diffs.add(scalePrices[i] - scalePrices[i + 1])
                }
                val sortedDiffs = diffs.sorted()
                val normalStep = sortedDiffs[sortedDiffs.size / 2]

                val currentMarkers = mutableListOf<Double>()
                for (i in 1 until scalePrices.size - 1) {
                    val d1 = scalePrices[i - 1] - scalePrices[i]
                    val d2 = scalePrices[i] - scalePrices[i + 1]
                    if (abs(d1 - normalStep) > normalStep * 0.15 && abs(d2 - normalStep) > normalStep * 0.15) {
                        currentMarkers.add(scalePrices[i])
                    }
                }

                if (currentMarkers.size >= 2) {
                    askPrice = currentMarkers.max()
                    bidPrice = currentMarkers.min()
                } else if (currentMarkers.size == 1) {
                    bidPrice = currentMarkers[0]
                    askPrice = currentMarkers[0]
                } else {
                    val midIdx = scalePrices.size / 2
                    bidPrice = scalePrices[midIdx]
                    askPrice = scalePrices[midIdx]
                }
            }
        }

        if (bidPrice <= 0.0) bidPrice = askPrice
        if (askPrice <= 0.0) askPrice = bidPrice

        if (bidPrice <= 0.0 || askPrice <= 0.0) {
            lastStatusMsg = "Exness jonli narx kutilmoqda..."
            return
        }

        // 4. Juftlik nomini aniqlash (masalan: ETHBTCm, BTCUSDm, XAUUSDm)
        var detectedSymbol: String? = null
        for (item in allNodes) {
            val upper = item.text.uppercase(Locale.US)
            if (upper.contains("SELL") || upper.contains("BUY")) continue
            val match = symbolRegex.find(item.text)
            if (match != null) {
                detectedSymbol = match.value
                break
            }
        }

        val signal = TurboEngine.onExnessTick(detectedSymbol, bidPrice, askPrice)
        latestSignal = signal

        if (!isTurboRunning) {
            lastStatusMsg = "Tayyor (${signal.strategyName})! START bosing"
            return
        }

        if (signal.action == "WARMING") {
            lastStatusMsg = "Tahlil yig‘ilmoqda: ${signal.tickCount}/${signal.minTicksRequired} tik"
            return
        }

        if (signal.action == "SPREAD_HIGH") {
            lastStatusMsg = "Kutilmoqda: Exness Spread yuqori!"
            return
        }

        if (signal.action == "BUY" || signal.action == "SELL") {
            val now = System.currentTimeMillis()
            val leftSec = (cooldownMs - (now - lastTradeTime)) / 1000
            if (leftSec > 0) {
                lastStatusMsg = "Kutish (Cooldown): ${leftSec}s | Kuch: ${signal.confluenceScore}%"
            } else {
                val target = if (signal.action == "BUY") buyNode else sellNode
                val clicked = triggerOrderClick(target)
                if (clicked) {
                    lastTradeTime = now
                    tradesExecutedCount++
                    val execPrice = if (signal.action == "BUY") askPrice else bidPrice
                    lastStatusMsg = "OCHILDI #${tradesExecutedCount}: ${signal.action} @ ${TurboEngine.formatPrice(execPrice)}"
                } else {
                    lastStatusMsg = "SIGNAL: ${signal.action} (Tugma bosilmadi)"
                }
            }
        } else {
            lastStatusMsg = "Kuzatuv: Kuch ${signal.confluenceScore}% | RSI ${String.format(Locale.US, "%.0f", signal.rsi)}"
        }
    }

    private fun findOrderNode(nodes: List<ScreenNode>, side: String): ScreenNode? {
        for (item in nodes) {
            val upper = item.text.uppercase(Locale.US)
            if (upper.contains(side) &&
                !upper.contains("LIMIT") &&
                !upper.contains("STOP") &&
                !upper.contains("CLOSE") &&
                item.rect.width() > 15 &&
                item.rect.height() > 15
            ) {
                return item
            }
        }
        return null
    }

    private fun triggerOrderClick(target: ScreenNode): Boolean {
        // 1-usul: Standart klik
        var current: AccessibilityNodeInfo? = target.node
        while (current != null) {
            if (current.isClickable) {
                if (current.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            current = current.parent
        }
        // 2-usul: Tugma markaziga to'g'ridan-to'g'ri barmoq gesti (MT5 tezkor paneli uchun 100% ishlaydi)
        val cx = target.rect.centerX().toFloat()
        val cy = target.rect.centerY().toFloat()
        if (cx > 0f && cy > 0f) {
            return clickAt(cx, cy)
        }
        return false
    }

    private fun clickAt(x: Float, y: Float): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    private fun parsePrice(raw: String): Double {
        val clean = raw.replace(" ", "").replace(",", ".").trim()
        if (clean.isEmpty()) return 0.0
        val decMatch = decimalPriceRegex.find(clean)
        if (decMatch != null) {
            return decMatch.value.toDoubleOrNull() ?: 0.0
        }
        val intMatch = intPriceRegex.find(clean)
        if (intMatch != null) {
            return intMatch.value.toDoubleOrNull() ?: 0.0
        }
        return 0.0
    }

    private fun collectAllNodes(node: AccessibilityNodeInfo?, out: MutableList<ScreenNode>) {
        if (node == null) return
        val txt = node.text?.toString()?.takeIf { it.isNotBlank() }
            ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        if (txt != null) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            out.add(ScreenNode(txt, rect, node))
        }
        for (i in 0 until node.childCount) {
            collectAllNodes(node.getChild(i), out)
        }
    }
}

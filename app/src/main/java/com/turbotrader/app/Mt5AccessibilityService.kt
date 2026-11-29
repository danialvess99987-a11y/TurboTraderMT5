package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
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
        @Volatile var lastStatusMsg: String = "MT5 grafik (Chart) oynasini oching"
    }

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
                delay(200) // Ultra-Turbo: har 0.2 soniyada Exness MT5 narxini tahlil qilish
            }
        }
    }

    private fun scanMt5Window() {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != "net.metaquotes.metatrader5") {
            lastStatusMsg = "MetaTrader 5 oynasiga o‘ting"
            return
        }

        // 1. Ekranda SELL va BUY tugmalarini qat'iy topish (Kotirovki / Istoriya oynalarida savdo qilmaslik uchun)
        val sellBtn = findOrderButtonContainer(root, "SELL")
        val buyBtn = findOrderButtonContainer(root, "BUY")

        if (sellBtn == null || buyBtn == null) {
            lastStatusMsg = "Grafik (Chart) oynasini oching!"
            return
        }

        // 2. Faqat SELL va BUY tugmalari ichidagi haqiqiy Bid va Ask narxlarini olish (0.01 lotga adashmaydi)
        val bidPrice = extractPriceFromButton(sellBtn, "SELL")
        val askPrice = extractPriceFromButton(buyBtn, "BUY")

        if (bidPrice <= 0.0 || askPrice <= 0.0) {
            lastStatusMsg = "Exness narxi kutilmoqda..."
            return
        }

        // Spread mantiqiy tekshiruvi (noto'g'ri raqam o'qilishini 100% to'sadi)
        if (askPrice < bidPrice || (askPrice - bidPrice) / bidPrice > 0.05) {
            return
        }

        // 3. Aktiv grafik juftligini aniqlash (masalan: BTCUSDm, XAUUSDm, ETHBTCm)
        val allTexts = mutableListOf<String>()
        collectTexts(root, allTexts)
        var detectedSymbol: String? = null
        for (t in allTexts) {
            val upper = t.uppercase(Locale.US)
            if (upper.contains("SELL") || upper.contains("BUY")) continue
            val match = symbolRegex.find(t)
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
                val targetBtn = if (signal.action == "BUY") buyBtn else sellBtn
                val clicked = targetBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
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

    private fun findOrderButtonContainer(root: AccessibilityNodeInfo, side: String): AccessibilityNodeInfo? {
        val nodes = root.findAccessibilityNodeInfosByText(side)
        for (node in nodes) {
            var current: AccessibilityNodeInfo? = node
            while (current != null) {
                if (current.isClickable) {
                    val texts = mutableListOf<String>()
                    collectTexts(current, texts)
                    val joined = texts.joinToString(" ").uppercase(Locale.US)
                    // Limit/Stop order yoki boshqa tugmalarni chiqarib tashlash
                    if (joined.contains(side) &&
                        !joined.contains("LIMIT") &&
                        !joined.contains("STOP") &&
                        !joined.contains("CLOSE")
                    ) {
                        return current
                    }
                    break
                }
                current = current.parent
            }
        }
        return null
    }

    private fun extractPriceFromButton(btnNode: AccessibilityNodeInfo, side: String): Double {
        val texts = mutableListOf<String>()
        collectTexts(btnNode, texts)
        for (raw in texts) {
            val cleaned = raw.uppercase(Locale.US)
                .replace(side, "")
                .replace("BY MARKET", "")
                .replace(" ", "")
                .replace(",", ".")
                .trim()
            if (cleaned.isEmpty()) continue

            val decMatch = decimalPriceRegex.find(cleaned)
            if (decMatch != null) {
                val v = decMatch.value.toDoubleOrNull()
                if (v != null && v > 0.0) return v
            }

            val intMatch = intPriceRegex.find(cleaned)
            if (intMatch != null) {
                val v = intMatch.value.toDoubleOrNull()
                if (v != null && v > 0.0) return v
            }
        }
        return 0.0
    }

    private fun collectTexts(node: AccessibilityNodeInfo?, out: MutableList<String>) {
        if (node == null) return
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        for (i in 0 until node.childCount) {
            collectTexts(node.getChild(i), out)
        }
    }
}

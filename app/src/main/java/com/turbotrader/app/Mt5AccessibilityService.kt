package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.*

class Mt5AccessibilityService : AccessibilityService() {

    companion object {
        var instance: Mt5AccessibilityService? = null
        @Volatile var isTurboRunning: Boolean = false
        @Volatile var lastTradeTime: Long = 0L
        var cooldownMs: Long = 30_000L // Sukut bo'yicha 30 soniya
        @Volatile var latestSignal: ExnessSignal? = null
        @Volatile var lastStatusMsg: String = "MT5 ochilishini kutmoqda..."
    }

    private var scannerJob: Job? = null
    private val priceRegex = Regex("""\d{1,6}\.\d{1,5}""")
    private val symbolRegex = Regex("""\b[A-Z]{6,10}[a-z0-9]{0,3}\b""")

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        startScannerLoop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Hodisa kelganda ham tezkor skanerlash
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
                delay(500) // Har 0.5 soniyada Exness MT5 narxini yangilash
            }
        }
    }

    private fun scanMt5Window() {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != "net.metaquotes.metatrader5") {
            lastStatusMsg = "MetaTrader 5 oynasiga kiring"
            return
        }

        val allTexts = mutableListOf<String>()
        collectTexts(root, allTexts)

        // Aktiv juftlik nomini aniqlash (masalan: XAUUSDm, BTCUSDm, EURUSDm)
        var detectedSymbol: String? = null
        for (t in allTexts) {
            val match = symbolRegex.find(t)
            if (match != null && !t.contains("BUY") && !t.contains("SELL")) {
                detectedSymbol = match.value
                break
            }
        }

        // SELL (Bid) va BUY (Ask) tugmalari ichidan jonli narxlarni ajratib olish
        var bidPrice = 0.0
        var askPrice = 0.0

        val sellNodes = root.findAccessibilityNodeInfosByText("SELL")
        for (node in sellNodes) {
            val combined = getContainerText(node)
            val num = extractPrice(combined)
            if (num > 0.0) {
                bidPrice = num
                break
            }
        }

        val buyNodes = root.findAccessibilityNodeInfosByText("BUY")
        for (node in buyNodes) {
            val combined = getContainerText(node)
            val num = extractPrice(combined)
            if (num > 0.0) {
                askPrice = num
                break
            }
        }

        // Agar SELL/BUY tugmalari yopiq bo'lsa, grafikdagi joriy Exness narxini olish
        if (bidPrice == 0.0 && askPrice == 0.0) {
            val fallbackPrices = allTexts.mapNotNull { extractPrice(it).takeIf { p -> p > 0.0 } }
            if (fallbackPrices.isNotEmpty()) {
                bidPrice = fallbackPrices.last()
                askPrice = bidPrice
            }
        }

        if (bidPrice <= 0.0 && askPrice <= 0.0) {
            lastStatusMsg = "MT5 da juftlik yoki BUY/SELL oynasini oching"
            return
        }

        if (bidPrice == 0.0) bidPrice = askPrice
        if (askPrice == 0.0) askPrice = bidPrice

        val signal = TurboEngine.onExnessTick(detectedSymbol, bidPrice, askPrice)
        latestSignal = signal

        if (!isTurboRunning) {
            lastStatusMsg = "Tayyor! START tugmasini bosing"
            return
        }

        if (signal.action == "WARMING") {
            lastStatusMsg = "Exness tahlil: ${signal.tickCount}/${signal.minTicksRequired} tik"
            return
        }

        if (signal.action == "BUY" || signal.action == "SELL") {
            val now = System.currentTimeMillis()
            val leftSec = (cooldownMs - (now - lastTradeTime)) / 1000
            if (leftSec > 0) {
                lastStatusMsg = "Kutish (Cooldown): ${leftSec}s"
            } else {
                val clicked = clickOrderButton(root, signal.action)
                if (clicked) {
                    lastTradeTime = now
                    lastStatusMsg = "BAJARILDI -> ${signal.action} @ ${if (signal.action == "BUY") askPrice else bidPrice}"
                } else {
                    lastStatusMsg = "SIGNAL: ${signal.action} (BUY/SELL tugmasini oching)"
                }
            }
        } else {
            lastStatusMsg = "Kuzatuv: EMA9=${String.format("%.2f", signal.emaFast)} | RSI=${String.format("%.0f", signal.rsi)}"
        }
    }

    private fun clickOrderButton(root: AccessibilityNodeInfo, action: String): Boolean {
        val nodes = root.findAccessibilityNodeInfosByText(action)
        for (node in nodes) {
            val fullText = getContainerText(node).uppercase()
            if (fullText.contains("LIMIT") || fullText.contains("STOP")) continue
            var current: AccessibilityNodeInfo? = node
            while (current != null) {
                if (current.isClickable) {
                    return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }
                current = current.parent
            }
        }
        return false
    }

    private fun getContainerText(node: AccessibilityNodeInfo): String {
        val parent = node.parent ?: node
        val list = mutableListOf<String>()
        collectTexts(parent, list)
        return list.joinToString("")
    }

    private fun extractPrice(raw: String): Double {
        val clean = raw.replace(" ", "").replace(",", ".")
        val match = priceRegex.find(clean) ?: return 0.0
        return match.value.toDoubleOrNull() ?: 0.0
    }

    private fun collectTexts(node: AccessibilityNodeInfo?, out: MutableList<String>) {
        if (node == null) return
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it) }
        for (i in 0 until node.childCount) {
            collectTexts(node.getChild(i), out)
        }
    }
}

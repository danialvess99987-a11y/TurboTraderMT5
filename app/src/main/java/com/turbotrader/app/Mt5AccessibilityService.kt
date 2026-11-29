package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class Mt5AccessibilityService : AccessibilityService() {

    companion object {
        var instance: Mt5AccessibilityService? = null
        @Volatile var lastTradeTime: Long = 0L
        var cooldownMs: Long = 60_000L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        instance = null
    }

    fun executeMt5Order(action: String): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastTradeTime < cooldownMs) return false

        val rootNode = rootInActiveWindow ?: return false
        val targetText = if (action == "BUY") "BUY" else "SELL"

        val nodes = rootNode.findAccessibilityNodeInfosByText(targetText)
        for (node in nodes) {
            if (clickNodeOrParent(node)) {
                lastTradeTime = now
                return true
            }
        }
        return false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo?): Boolean {
        var current = node
        while (current != null) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }
}

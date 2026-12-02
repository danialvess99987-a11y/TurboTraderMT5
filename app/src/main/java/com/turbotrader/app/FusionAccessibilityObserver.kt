package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.ArrayDeque

/**
 * Read-only, event-driven eyes for TradingView and MT5.
 *
 * No clicks, orders, automatic ad dismissals, or account-type/volume gating.
 * This module is deliberately observational; future actions must use their own
 * state-transition verification and explicit permission checks.
 */
internal class FusionAccessibilityObserver(
    private val service: AccessibilityService,
    private val onState: (FusionState) -> Unit
) {
    private val tracker = FusionUiTracker()
    private var lastObservationAtMs = 0L
    private var lastLabel = ""

    fun onEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType !in SUPPORTED_EVENTS) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != TRADING_VIEW && pkg != META_TRADER_5) return

        val now = SystemClock.uptimeMillis()
        val minimumGap = if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) 100L else 250L
        if (now - lastObservationAtMs < minimumGap) return
        lastObservationAtMs = now

        try {
            val root = foregroundApplicationRoot(pkg) ?: return
            val evidence = collectEvidence(pkg, root)
            val state = tracker.observe(evidence, now)
            val label = "${state.reading.app}/${state.reading.screen} " +
                    if (state.confirmed) "[CONFIRMED]" else "[CHECKING]"
            if (label != lastLabel) {
                lastLabel = label
                onState(state)
            }
        } catch (_: RuntimeException) {
            // UI nodes can become stale between event delivery and traversal.
            // Never guess a coordinate or take an unverified action as a fallback.
        }
    }

    private fun foregroundApplicationRoot(packageName: String): AccessibilityNodeInfo? {
        // TYPE_APPLICATION excludes most system and overlay windows. Prefer
        // focused/active content to avoid reading an unrelated background app.
        val window = try {
            service.windows
                .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                .filter { it.isActive || it.isFocused }
                .firstOrNull { it.root?.packageName?.toString() == packageName }
        } catch (_: RuntimeException) {
            null
        }
        val root = window?.root
        if (root?.packageName?.toString() == packageName) return root

        val active = service.rootInActiveWindow
        return active?.takeIf { it.packageName?.toString() == packageName }
    }

    private fun collectEvidence(packageName: String, root: AccessibilityNodeInfo): FusionEvidence {
        val texts = ArrayList<String>(MAX_NODES)
        val ids = ArrayList<String>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val startedAt = SystemClock.elapsedRealtimeNanos()
        var count = 0
        while (queue.isNotEmpty() && count < MAX_NODES) {
            if (SystemClock.elapsedRealtimeNanos() - startedAt > MAX_WORK_NANOS) break
            val (node, depth) = queue.removeFirst()
            count++
            node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }?.let { texts.add(it.take(110)) }
            node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
                ?.let { texts.add(it.take(110)) }
            node.viewIdResourceName?.takeIf { it.isNotBlank() }?.let { ids.add(it.take(110)) }
            if (depth >= MAX_DEPTH) continue
            for (i in 0 until node.childCount.coerceAtMost(MAX_CHILDREN_PER_NODE)) {
                try {
                    node.getChild(i)?.let { queue.addLast(it to depth + 1) }
                } catch (_: RuntimeException) {
                    // A recycled or inaccessible subtree is not evidence.
                }
            }
        }
        return FusionEvidence(packageName = packageName, texts = texts, viewIds = ids)
    }

    companion object {
        private const val TRADING_VIEW = "com.tradingview.tradingviewapp"
        private const val META_TRADER_5 = "net.metaquotes.metatrader5"
        private const val MAX_NODES = 140
        private const val MAX_DEPTH = 10
        private const val MAX_CHILDREN_PER_NODE = 32
        private const val MAX_WORK_NANOS = 15_000_000L // bounded UI-thread work
        private val SUPPORTED_EVENTS = setOf(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED
        )
    }
}

package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.ArrayDeque

/**
 * Observes UI evidence only. It NEVER clicks a UI, submits an order, skips a
 * financial confirmation dialog or applies account-type / trading-volume gates.
 */
internal class FusionAccessibilityObserver(
    private val service: AccessibilityService,
    private val onState: (FusionState) -> Unit
) {
    private val tracker = FusionUiTracker()
    private val handler = Handler(Looper.getMainLooper())
    private val trailingRecheck = Runnable { observeForeground() }
    private var lastObservationAtMs = 0L
    private var missingRootCount = 0
    private var trailingAttempts = 0
    private var lastDeliveredKey = ""

    @Volatile var latest: FusionState? = null
        private set

    fun onEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType !in SUPPORTED_EVENTS) return
        val pkg = event.packageName?.toString()
        val now = SystemClock.elapsedRealtime()

        // Window-change events can have a null package. Resolve focused window
        // after it settles rather than throwing away the only transition event.
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            val important = AccessibilityEvent.WINDOWS_CHANGE_ACTIVE or
                AccessibilityEvent.WINDOWS_CHANGE_FOCUSED or
                AccessibilityEvent.WINDOWS_CHANGE_ADDED or
                AccessibilityEvent.WINDOWS_CHANGE_REMOVED
            if (event.windowChanges and important != 0) scheduleRecheck(200L)
            return
        }
        if (pkg == service.packageName) return
        if (pkg != TRADING_VIEW && pkg != META_TRADER_5) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                // Input method / system popups may be transient. Invalidate
                // stale state and re-observe foreground instead of guessing.
                emitUnknown(now, "foreground-outside-trading-app")
                scheduleRecheck(250L)
            }
            return
        }
        if (now - lastObservationAtMs < 190L) {
            scheduleRecheck(310L)
            return
        }
        trailingAttempts = 0
        observePackage(pkg)
    }

    /** Explicit scan-cycle refresh, even when the chart emits no new events. */
    fun refreshForeground() {
        if (Looper.myLooper() == Looper.getMainLooper()) observeForeground()
    }

    fun dispose() {
        handler.removeCallbacks(trailingRecheck)
        tracker.reset()
        latest = null
        lastDeliveredKey = ""
    }

    private fun scheduleRecheck(delayMs: Long) {
        handler.removeCallbacks(trailingRecheck)
        handler.postDelayed(trailingRecheck, delayMs)
    }

    private fun observeForeground() {
        val pkg = try {
            service.rootInActiveWindow?.packageName?.toString()
        } catch (_: RuntimeException) { null }
        if (pkg != TRADING_VIEW && pkg != META_TRADER_5) {
            emitUnknown(SystemClock.elapsedRealtime(), "focused-window-unknown")
            return
        }
        observePackage(pkg)
    }

    private fun observePackage(packageName: String) {
        val now = SystemClock.elapsedRealtime()
        lastObservationAtMs = now
        try {
            val root = foregroundApplicationRoot(packageName)
            if (root == null) {
                emitUnknown(now, "app-root-inaccessible")
                if (++missingRootCount <= 3) scheduleRecheck(330L)
                return
            }
            missingRootCount = 0
            val evidence = collectEvidence(packageName, root)
            val state = tracker.observe(evidence, now)
            latest = state
            deliverIfChanged(state)
            // At most 3 trailing checks, never infinite rescans on a large
            // or truncated node tree, even when the screen is static.
            if (!state.confirmed && state.reading.screen != FusionScreen.UNKNOWN &&
                state.reading.confidence >= 80 && trailingAttempts++ < 3) {
                scheduleRecheck(320L)
            } else if (state.confirmed) {
                trailingAttempts = 0
            }
        } catch (_: RuntimeException) {
            emitUnknown(now, "stale-or-unreadable-node-tree")
            if (++missingRootCount <= 3) scheduleRecheck(330L)
        }
    }

    private fun emitUnknown(now: Long, reason: String) {
        tracker.reset()
        val state = FusionState(
            FusionReading(FusionApp.UNKNOWN, FusionScreen.UNKNOWN, 0, reason),
            confirmed = false,
            observedAtMs = now,
            consecutiveMatches = 0
        )
        latest = state
        deliverIfChanged(state)
    }

    private fun deliverIfChanged(state: FusionState) {
        val key = state.reading.app.name + "/" + state.reading.screen.name +
            "/" + (state.reading.symbol ?: "") + "/" + state.confirmed
        if (key != lastDeliveredKey) {
            lastDeliveredKey = key
            onState(state)
        }
    }

    private fun foregroundApplicationRoot(packageName: String): AccessibilityNodeInfo? {
        // If a different app is focused, no background window is permitted to
        // satisfy an action planner's current-screen precondition.
        val activeRoot = service.rootInActiveWindow
        val activePkg = activeRoot?.packageName?.toString()
        if (activePkg != null && activePkg != packageName) return null
        if (activePkg == packageName) return activeRoot

        val windows = service.windows
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            .filter { it.isActive || it.isFocused }
        for (window in windows) {
            val root = window.root ?: continue
            if (root.packageName?.toString() == packageName) return root
        }
        return null
    }

    private fun collectEvidence(packageName: String, root: AccessibilityNodeInfo): FusionEvidence {
        val texts = ArrayList<String>(MAX_NODES)
        val ids = ArrayList<String>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val startedAt = SystemClock.elapsedRealtimeNanos()
        var count = 0
        var truncated = false
        while (queue.isNotEmpty()) {
            if (count >= MAX_NODES ||
                SystemClock.elapsedRealtimeNanos() - startedAt >= MAX_WORK_NANOS) {
                truncated = true
                break
            }
            val (node, depth) = queue.removeFirst()
            count++
            // Do not collect editable fields (including revealed passwords).
            // This observer never persists text or screenshot content.
            if (!node.isPassword && !node.isEditable) {
                node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                    ?.let { texts.add(it.take(110)) }
                node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
                    ?.let { texts.add(it.take(110)) }
            }
            node.viewIdResourceName?.takeIf { it.isNotBlank() }
                ?.let { ids.add(it.take(110)) }
            if (depth >= MAX_DEPTH) {
                if (node.childCount > 0) truncated = true
                continue
            }
            if (node.childCount > MAX_CHILDREN_PER_NODE) truncated = true
            for (i in 0 until node.childCount.coerceAtMost(MAX_CHILDREN_PER_NODE)) {
                try {
                    node.getChild(i)?.let { queue.addLast(it to depth + 1) }
                } catch (_: RuntimeException) {
                    truncated = true
                }
            }
        }
        return FusionEvidence(
            packageName = packageName,
            texts = texts,
            viewIds = ids,
            truncated = truncated
        )
    }

    companion object {
        private const val TRADING_VIEW = "com.tradingview.tradingviewapp"
        private const val META_TRADER_5 = "net.metaquotes.metatrader5"
        private const val MAX_NODES = 140
        private const val MAX_DEPTH = 10
        private const val MAX_CHILDREN_PER_NODE = 32
        private const val MAX_WORK_NANOS = 15_000_000L
        private val SUPPORTED_EVENTS = setOf(
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED
        )
    }
}

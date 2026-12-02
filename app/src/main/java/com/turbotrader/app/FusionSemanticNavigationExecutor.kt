package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * Activates uniquely matched UI navigation controls only after an explicitly
 * requested FusionNavigationBrain command and a verified current screen.
 *
 * No automated trading order functions exist in this class. The app's existing
 * order execution code is NOT connected to this navigator.
 */
internal class FusionSemanticNavigationExecutor(
    private val service: AccessibilityService,
    private val brain: FusionNavigationBrain
) {
    internal enum class Outcome {
        SENT, WRONG_THREAD, STALE_PROPOSAL, UNCONFIRMED_SCREEN, DIFFERENT_APP,
        NO_UNIQUE_CONTROL, ACCESSIBILITY_REJECTED
    }

    fun dispatch(
        command: FusionNavigationCommand,
        state: FusionState,
        nowMs: Long = SystemClock.uptimeMillis()
    ): Outcome {
        if (Looper.myLooper() != Looper.getMainLooper()) return Outcome.WRONG_THREAD
        if (!brain.isCurrentProposal(command.id)) return Outcome.STALE_PROPOSAL

        if (!state.confirmed || state.reading.confidence < 80 ||
            state.reading.app != command.app ||
            state.reading.screen != command.sourceScreen ||
            state.observedAtMs < 0L || nowMs < state.observedAtMs ||
            nowMs - state.observedAtMs > 1_000L) {
            brain.rejectDispatch(command.id)
            return Outcome.UNCONFIRMED_SCREEN
        }
        val expectedPackage = when (command.app) {
            FusionApp.TRADING_VIEW -> "com.tradingview.tradingviewapp"
            FusionApp.META_TRADER_5 -> "net.metaquotes.metatrader5"
            FusionApp.UNKNOWN -> {
                brain.rejectDispatch(command.id)
                return Outcome.DIFFERENT_APP
            }
        }

        return try {
            // Never click a cached node. Obtain a fresh root from the actual
            // foreground app and reject an unrelated floating/system window.
            val root = service.rootInActiveWindow
            if (root == null || root.packageName?.toString() != expectedPackage) {
                brain.rejectDispatch(command.id)
                return Outcome.DIFFERENT_APP
            }
            val controls = locateControls(root, command.action)
            if (controls.size != 1) {
                brain.rejectDispatch(command.id)
                return Outcome.NO_UNIQUE_CONTROL
            }
            val clickable = controls.single()
            if (!clickable.isEnabled || !clickable.isVisibleToUser ||
                !clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                brain.rejectDispatch(command.id)
                return Outcome.ACCESSIBILITY_REJECTED
            }
            // The actual result is NOT assumed. Verify destination via new
            // Accessibility events after the dispatched tap.
            if (!brain.acknowledgeDispatched(command.id, SystemClock.uptimeMillis())) {
                return Outcome.ACCESSIBILITY_REJECTED
            }
            Outcome.SENT
        } catch (_: RuntimeException) {
            brain.rejectDispatch(command.id)
            Outcome.ACCESSIBILITY_REJECTED
        }
    }

    private fun locateControls(
        root: AccessibilityNodeInfo,
        action: FusionNavigationAction
    ): List<AccessibilityNodeInfo> {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        val unique = LinkedHashSet<AccessibilityNodeInfo>()
        queue.add(root to 0)
        val started = SystemClock.elapsedRealtimeNanos()
        var count = 0

        while (queue.isNotEmpty() && count < MAX_NODES &&
            SystemClock.elapsedRealtimeNanos() - started < MAX_SCAN_NANOS) {
            val (node, depth) = queue.removeFirst()
            count++
            // Text may be in the non-clickable child; choose nearest clickable
            // ancestor only if it is visible and enabled.
            val clickable = findClickableAncestor(node)
            if (clickable != null &&
                FusionSemanticControl.matches(action, FusionControlCandidate(
                    text = if (node.isPassword) null else node.text?.toString(),
                    contentDescription = if (node.isPassword) null
                        else node.contentDescription?.toString(),
                    viewId = node.viewIdResourceName,
                    clickable = true,
                    enabled = clickable.isEnabled,
                    visible = clickable.isVisibleToUser
                ))) {
                unique.add(clickable)
            }
            if (depth < MAX_DEPTH) {
                for (i in 0 until node.childCount.coerceAtMost(MAX_CHILDREN)) {
                    try {
                        node.getChild(i)?.let { queue.addLast(it to depth + 1) }
                    } catch (_: RuntimeException) {
                        // Never substitute a coordinate for a missing node.
                        return emptyList()
                    }
                }
            }
        }

        // Truncation makes uniqueness unprovable: NEVER click.
        if (queue.isNotEmpty() || count >= MAX_NODES) return emptyList()
        return unique.toList()
    }

    private fun findClickableAncestor(source: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var node: AccessibilityNodeInfo? = source
        repeat(3) {
            val n = node ?: return null
            if (n.isClickable && n.isEnabled && n.isVisibleToUser) return n
            node = n.parent
        }
        return null
    }

    companion object {
        private const val MAX_NODES = 160
        private const val MAX_DEPTH = 12
        private const val MAX_CHILDREN = 32
        private const val MAX_SCAN_NANOS = 18_000_000L
    }
}

package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/**
 * Conservative semantic UI navigation only. No order/position modification,
 * broker login, password handling, demo/real branching, or hidden quotas.
 *
 * PRE-COMMIT SAFETY: classifies the fresh foreground node tree and reserves
 * the exact command BEFORE performing ACTION_CLICK.
 */
internal class FusionSemanticNavigationExecutor(
    private val service: AccessibilityService,
    private val brain: FusionNavigationBrain
) {
    internal enum class Outcome {
        SENT, WRONG_THREAD, STALE_PROPOSAL, UNCONFIRMED_SCREEN, DIFFERENT_APP,
        NO_UNIQUE_CONTROL, ACCESSIBILITY_REJECTED
    }

    private data class Snapshot(
        val evidence: FusionEvidence,
        val controls: List<AccessibilityNodeInfo>
    )

    fun dispatch(
        command: FusionNavigationCommand,
        state: FusionState,
        nowMs: Long = SystemClock.elapsedRealtime()
    ): Outcome {
        if (Looper.myLooper() != Looper.getMainLooper()) return Outcome.WRONG_THREAD
        if (!brain.isCurrentProposal(command)) return Outcome.STALE_PROPOSAL
        if (!state.confirmed || state.reading.confidence < 80 ||
            state.reading.app != command.app ||
            state.reading.screen != command.sourceScreen ||
            state.observedAtMs < 0 || nowMs < state.observedAtMs ||
            nowMs - state.observedAtMs > MAX_EVIDENCE_AGE_MS) {
            brain.rejectDispatch(command.id)
            return Outcome.UNCONFIRMED_SCREEN
        }
        val pkg = when (command.app) {
            FusionApp.TRADING_VIEW -> "com.tradingview.tradingviewapp"
            FusionApp.META_TRADER_5 -> "net.metaquotes.metatrader5"
            FusionApp.UNKNOWN -> {
                brain.rejectDispatch(command.id)
                return Outcome.DIFFERENT_APP
            }
        }

        var reserved = false
        try {
            // The caller's previous evidence is not enough. A newly opened MT5
            // order ticket can have the same package as the chart.
            val root = service.rootInActiveWindow
            if (root == null || root.packageName?.toString() != pkg) {
                brain.rejectDispatch(command.id)
                return Outcome.DIFFERENT_APP
            }
            val fresh = scan(root, pkg, command.action)
            if (fresh == null || fresh.evidence.truncated) {
                brain.rejectDispatch(command.id)
                return Outcome.NO_UNIQUE_CONTROL
            }
            val classified = FusionScreenClassifier.classify(fresh.evidence)
            if (classified.confidence < 80 || classified.app != command.app ||
                classified.screen != command.sourceScreen ||
                classified.symbol != state.reading.symbol) {
                brain.rejectDispatch(command.id)
                return Outcome.UNCONFIRMED_SCREEN
            }
            if (fresh.controls.size != 1) {
                brain.rejectDispatch(command.id)
                return Outcome.NO_UNIQUE_CONTROL
            }

            val target = fresh.controls.single()
            if (!target.isVisibleToUser || !target.isEnabled || !target.isClickable) {
                brain.rejectDispatch(command.id)
                return Outcome.NO_UNIQUE_CONTROL
            }

            // An action can change state synchronously. Reserve FIRST, then tap.
            if (!brain.beginDispatch(command, nowMs)) return Outcome.STALE_PROPOSAL
            reserved = true
            val ok = target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (!ok) {
                brain.abortDispatched(command.id)
                return Outcome.ACCESSIBILITY_REJECTED
            }
            return Outcome.SENT
        } catch (_: RuntimeException) {
            if (reserved) brain.abortDispatched(command.id)
            else brain.rejectDispatch(command.id)
            return Outcome.ACCESSIBILITY_REJECTED
        }
    }

    fun dismissTradingViewAd(state: FusionState, nowMs: Long): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper() || !state.confirmed ||
            state.reading.app != FusionApp.TRADING_VIEW || state.reading.screen != FusionScreen.AD_DIALOG ||
            nowMs - state.observedAtMs !in 0L..MAX_EVIDENCE_AGE_MS) return false
        return try {
            val pkg = FusionStartRouting.TRADING_VIEW
            val root = service.rootInActiveWindow ?: return false
            if (root.packageName?.toString() != pkg) return false
            val snapshot = scan(root, pkg, FusionNavigationAction.DISMISS_TV_AD) ?: return false
            if (FusionScreenClassifier.classify(snapshot.evidence).screen != FusionScreen.AD_DIALOG) return false
            val target = snapshot.controls.singleOrNull() ?: return false
            target.windowId == root.windowId && target.packageName?.toString() == pkg &&
                target.isVisibleToUser && target.isEnabled && target.isClickable &&
                target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        } catch (_: RuntimeException) { false }
    }

    private fun scan(
        root: AccessibilityNodeInfo,
        packageName: String,
        action: FusionNavigationAction
    ): Snapshot? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        val matchedControls = LinkedHashSet<AccessibilityNodeInfo>()
        val texts = ArrayList<String>()
        val viewIds = ArrayList<String>()
        queue.add(root to 0)
        val started = SystemClock.elapsedRealtimeNanos()
        var count = 0
        var incomplete = false

        while (queue.isNotEmpty()) {
            if (count >= MAX_NODES ||
                SystemClock.elapsedRealtimeNanos() - started >= MAX_SCAN_NANOS) {
                incomplete = true
                break
            }
            val (node, depth) = queue.removeFirst()
            count++
            val id = node.viewIdResourceName
            val safeText = if (!node.isPassword && !node.isEditable) node.text?.toString() else null
            val safeDescription = if (!node.isPassword && !node.isEditable)
                node.contentDescription?.toString() else null
            if (!safeText.isNullOrBlank()) texts.add(safeText.take(100))
            if (!safeDescription.isNullOrBlank()) texts.add(safeDescription.take(100))
            if (!id.isNullOrBlank()) viewIds.add(id.take(110))

            // Only a MATCHED label needs parent IPC, not every node in the tree.
            if (FusionSemanticControl.labelMatches(action, safeText, safeDescription, id)) {
                findClickableAncestor(node)?.let { matchedControls.add(it) }
            }
            val children = node.childCount
            if (depth >= MAX_DEPTH) {
                if (children > 0) incomplete = true
                continue
            }
            if (children > MAX_CHILDREN) incomplete = true
            for (i in 0 until children.coerceAtMost(MAX_CHILDREN)) {
                node.getChild(i)?.let { queue.addLast(it to depth + 1) }
            }
        }
        if (incomplete || queue.isNotEmpty()) return null
        return Snapshot(FusionEvidence(
            packageName = packageName,
            texts = texts,
            viewIds = viewIds,
            truncated = false
        ), matchedControls.toList())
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
        private const val MAX_EVIDENCE_AGE_MS = 1_000L
    }
}

package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque

/** Explicit diagnostic navigation only; dispatch is not observed timeframe proof. */
internal class FusionTvTimeframeSelector(private val service: AccessibilityService) {
    enum class Result { SENT, ALREADY_SELECTED, NOT_READY, AMBIGUOUS, REJECTED }

    fun select(target: FusionScanTarget, previousChart: FusionState): Result {
        val now = SystemClock.elapsedRealtime()
        if (Looper.myLooper() != Looper.getMainLooper() ||
            target.timeframe !in setOf("M1","M5","M15") ||
            !previousChart.confirmed || previousChart.reading.confidence < 80 ||
            previousChart.reading.app != FusionApp.TRADING_VIEW ||
            previousChart.reading.screen != FusionScreen.CHART ||
            previousChart.reading.symbol != target.baseSymbol ||
            previousChart.observedAtMs < 0L || now < previousChart.observedAtMs ||
            now - previousChart.observedAtMs > 1500L) return Result.NOT_READY
        try {
            val root = service.rootInActiveWindow ?: return Result.NOT_READY
            if (root.packageName?.toString() != TV) return Result.NOT_READY
            val nodes = ArrayDeque<AccessibilityNodeInfo>()
            val choices = ArrayList<AccessibilityNodeInfo>()
            val evidence = ArrayList<String>()
            nodes.add(root)
            fun labels(n: AccessibilityNodeInfo) =
                listOfNotNull(n.text?.toString(),n.contentDescription?.toString())
            fun eligible(n: AccessibilityNodeInfo) = !n.isPassword && !n.isEditable &&
                n.isVisibleToUser && n.isEnabled && n.isClickable &&
                FusionTvTimeframeControl.matches(target.timeframe,labels(n))
            var seen = 0
            while (nodes.isNotEmpty()) {
                if (seen++ >= 230 || SystemClock.elapsedRealtime()-now > 100L)
                    return Result.NOT_READY
                val node = nodes.removeFirst()
                if (node.isVisibleToUser && !node.isPassword && !node.isEditable)
                    evidence.addAll(labels(node))
                if (eligible(node)) choices.add(node)
                for (i in 0 until node.childCount)
                    node.getChild(i)?.let(nodes::addLast)
            }
            val screen = FusionScreenClassifier.classify(FusionEvidence(TV,evidence),
                setOf(target.baseSymbol))
            if (screen.screen != FusionScreen.CHART || screen.symbol != target.baseSymbol ||
                screen.confidence < 80 ||
                !FusionTvTimeframeControl.isIntervalContext(evidence)) return Result.NOT_READY
            val choice = choices.singleOrNull() ?: return Result.AMBIGUOUS
            val active = service.rootInActiveWindow ?: return Result.NOT_READY
            if (active.packageName?.toString() != TV || active.windowId != root.windowId ||
                choice.windowId != root.windowId || !choice.refresh() || !eligible(choice) ||
                SystemClock.elapsedRealtime()-now > 1000L) return Result.NOT_READY
            if (choice.isSelected || (choice.isCheckable && choice.isChecked))
                return Result.ALREADY_SELECTED
            return if (choice.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                Result.SENT else Result.REJECTED
        } catch (_: RuntimeException) { return Result.REJECTED }
    }

    companion object { private const val TV = "com.tradingview.tradingviewapp" }
}

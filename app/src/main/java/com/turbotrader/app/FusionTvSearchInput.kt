package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.Locale

internal object FusionTvSearchInputPolicy {
    private val aliases = setOf("search symbol", "search symbols", "symbol search",
        "поиск символа", "поиск символов", "aktiv qidirish", "symbol")
    fun validTicker(ticker: String): Boolean =
        Regex("[A-Z0-9._!]{1,32}").matches(ticker)
    fun exactQuery(expected: String, observed: String?): Boolean =
        validTicker(expected) && observed?.trim()?.uppercase(Locale.US) == expected

    fun matches(labels: List<String>, editable: Boolean, password: Boolean,
                visible: Boolean, enabled: Boolean): Boolean {
        if (!editable || password || !visible || !enabled) return false
        val normalized = labels.map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }
        return normalized.isNotEmpty() && normalized.all { it in aliases }
    }
}

/** Search only, never type into a login, order, or arbitrary text field. */
internal class FusionTvSearchInput(private val service: AccessibilityService) {
    internal enum class Result { SENT, ALREADY_SET, NOT_READY, AMBIGUOUS, REJECTED }

    fun enter(target: String, state: FusionState): Result {
        val now = SystemClock.elapsedRealtime()
        if (Looper.myLooper() != Looper.getMainLooper() ||
            !FusionTvSearchInputPolicy.validTicker(target) ||
            !state.confirmed || state.reading.confidence < 80 ||
            state.reading.app != FusionApp.TRADING_VIEW ||
            state.reading.screen != FusionScreen.SYMBOL_SEARCH ||
            state.observedAtMs < 0 || now < state.observedAtMs ||
            now-state.observedAtMs > 1000L) return Result.NOT_READY
        try {
            val root = service.rootInActiveWindow ?: return Result.NOT_READY
            if (root.packageName?.toString() != TV_PACKAGE) return Result.NOT_READY
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            val text = ArrayList<String>()
            val candidates = ArrayList<AccessibilityNodeInfo>()
            var seen = 0
            fun labels(n: AccessibilityNodeInfo) =
                listOfNotNull(n.hintText?.toString(),n.contentDescription?.toString())
            fun eligible(n: AccessibilityNodeInfo) = FusionTvSearchInputPolicy.matches(
                labels(n),n.isEditable,n.isPassword,n.isVisibleToUser,n.isEnabled) &&
                n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
            while (queue.isNotEmpty()) {
                if (seen++ >= 230 || SystemClock.elapsedRealtime()-now > 100L)
                    return Result.NOT_READY
                val node = queue.removeFirst()
                if (!node.isEditable && !node.isPassword) {
                    node.text?.toString()?.let(text::add)
                    node.contentDescription?.toString()?.let(text::add)
                }
                if (eligible(node)) candidates.add(node)
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let(queue::addLast)
                }
            }
            val actual = FusionScreenClassifier.classify(FusionEvidence(TV_PACKAGE,text),
                setOf(target))
            if (actual.screen != FusionScreen.SYMBOL_SEARCH || actual.confidence < 80)
                return Result.NOT_READY
            val field = candidates.singleOrNull() ?: return Result.AMBIGUOUS
            val active = service.rootInActiveWindow ?: return Result.NOT_READY
            if (active.windowId != root.windowId || active.packageName?.toString() != TV_PACKAGE ||
                field.windowId != root.windowId || !field.refresh() || !eligible(field) ||
                SystemClock.elapsedRealtime()-now > 1000L) return Result.NOT_READY
            if (field.text?.toString() == target) return Result.ALREADY_SET
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,target)
            }
            return if (field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args))
                Result.SENT else Result.REJECTED
        } catch (_: RuntimeException) { return Result.REJECTED }
    }

    companion object { private const val TV_PACKAGE = "com.tradingview.tradingviewapp" }
}

package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.Locale

/**
 * READ-ONLY TradingView symbol-search row inspector.
 *
 * On the supplied phone screenshot, identical XAUUSD labels are listed next
 * to ICE/Vantage/FOREXCOM/OANDA/etc. We must inspect symbol AND provider in
 * the same visual/semantic result-row container. This probe never clicks a
 * search result or a "+" button.
 *
 * WebView versions may hide accessibility descendants; in that case report
 * OANDA_MISSING, never guess a row coordinate or choose another provider.
 */
internal class FusionTvOandaRowProbe(private val service: AccessibilityService) {

    fun inspect(requestedBase: String): FusionTvSourceSelection {
        val root = try { service.rootInActiveWindow }
            catch (_: RuntimeException) { null }
            ?: return missing("tradingview-root-unavailable")
        if (root.packageName?.toString() != TV_PACKAGE)
            return missing("tradingview-not-active")

        val rootBounds = Rect()
        try { root.getBoundsInScreen(rootBounds) }
        catch (_: RuntimeException) { return missing("invalid-root-bounds") }
        if (rootBounds.isEmpty) return missing("invalid-root-bounds")

        val expected = FusionTvOandaPolicy.normalizedBase(requestedBase)
        val candidates = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val started = SystemClock.elapsedRealtimeNanos()
        var nodesSeen = 0

        try {
            while (queue.isNotEmpty()) {
                if (nodesSeen++ >= MAX_NODES ||
                    SystemClock.elapsedRealtimeNanos() - started >= MAX_WORK_NS)
                    return missing("search-tree-incomplete")
                val (node, depth) = queue.removeFirst()
                if (!node.isPassword && !node.isEditable) {
                    val label = node.text?.toString()?.trim()?.uppercase(Locale.US)
                    if (label == expected || label == "OANDA:" + expected) {
                        candidates.add(node)
                    }
                }
                if (depth >= MAX_DEPTH) {
                    if (node.childCount != 0) return missing("search-tree-too-deep")
                    continue
                }
                if (node.childCount > MAX_CHILDREN)
                    return missing("search-tree-too-wide")
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to depth + 1) }
                }
            }

            val rows = ArrayList<FusionTvSearchRow>()
            for (candidate in candidates) {
                var parent = candidate.parent
                repeat(MAX_ANCESTORS) {
                    val row = parent ?: return@repeat
                    val rect = Rect()
                    row.getBoundsInScreen(rect)
                    // Stop before climbing into the whole list. The UI row is
                    // expected to be a small region on the phone screen.
                    if (rect.height() > rootBounds.height() / 5) return@repeat
                    if (rect.height() <= 0 || rect.width() <= 0) {
                        parent = row.parent
                        return@repeat
                    }
                    val rowLabels = collectRowLabels(row)
                    if (rowLabels == null) return missing("oanda-row-incomplete")
                    val present = rowLabels.toSet()
                    val sameBase = expected in present || ("OANDA:" + expected) in present
                    val sameProvider = "OANDA" in present ||
                        ("OANDA:" + expected) in present
                    if (sameBase && sameProvider) {
                        val competitors = present.any {
                            it in KNOWN_OTHER_PROVIDERS
                        }
                        val key = rect.left.toString() + ":" + rect.top + ":" +
                            rect.right + ":" + rect.bottom
                        rows.add(FusionTvSearchRow(
                            rowKey = key,
                            providerLabel = "OANDA",
                            tickerLabel = expected,
                            isVisible = row.isVisibleToUser,
                            isEnabled = row.isEnabled,
                            hasCompetingProviderInSameRow = competitors
                        ))
                        // The nearest shared row is sufficient. No need to
                        // inspect the larger list container.
                        return@repeat
                    }
                    parent = row.parent
                }
            }

            // Multiple detected label nodes can refer to the same row; only
            // distinct row rectangles count as separate source candidates.
            val unique = rows.distinctBy { it.rowKey }
            return FusionTvOandaPolicy.selectUniqueRow(expected, unique)
        } catch (_: RuntimeException) {
            return missing("stale-accessibility-nodes")
        }
    }

    private fun collectRowLabels(root: AccessibilityNodeInfo): List<String>? {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val result = ArrayList<String>()
        val startedAt = SystemClock.elapsedRealtimeNanos()
        var scanned = 0
        while (queue.isNotEmpty()) {
            if (scanned++ >= MAX_ROW_NODES ||
                SystemClock.elapsedRealtimeNanos() - startedAt >= MAX_ROW_WORK_NS) return null
            val (node, depth) = queue.removeFirst()
            if (!node.isPassword && !node.isEditable) {
                node.text?.toString()?.trim()?.uppercase(Locale.US)
                    ?.takeIf { it.isNotEmpty() }?.let(result::add)
                node.contentDescription?.toString()?.trim()?.uppercase(Locale.US)
                    ?.takeIf { it.isNotEmpty() }?.let(result::add)
            }
            if (depth >= 6) {
                if (node.childCount > 0) return null
                continue
            }
            if (node.childCount > MAX_CHILDREN) return null
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.addLast(it to depth + 1) }
            }
        }
        return result
    }

    private fun missing(reason: String) = FusionTvSourceSelection(
        FusionTvSourceStatus.OANDA_MISSING, null, reason
    )

    companion object {
        private const val TV_PACKAGE = "com.tradingview.tradingviewapp"
        private const val MAX_NODES = 230
        private const val MAX_DEPTH = 13
        private const val MAX_CHILDREN = 40
        private const val MAX_ANCESTORS = 5
        private const val MAX_ROW_NODES = 64
        private const val MAX_WORK_NS = 22_000_000L
        private const val MAX_ROW_WORK_NS = 8_000_000L

        private val KNOWN_OTHER_PROVIDERS = setOf(
            "ICE", "FOREXCOM", "VANTAGE", "FXCM", "OKX", "BYBIT",
            "CAPITAL.COM", "IC", "PEPPERSTONE", "OANDA-DEMO"
        )
    }
}

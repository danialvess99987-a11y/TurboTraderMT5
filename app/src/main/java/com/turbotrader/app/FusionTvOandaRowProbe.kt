package com.turbotrader.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.util.ArrayDeque
import java.util.Locale

/**
 * TradingView symbol-search row inspector and explicit chart opener.
 *
 * On the supplied phone screenshot, identical XAUUSD labels are listed next
 * to ICE/Vantage/FOREXCOM/OANDA/etc. We must inspect symbol AND provider in
 * the same visual/semantic result-row container. Inspection is read-only;
 * explicit navigation can click only the verified row, never a "+" button.
 *
 * WebView versions may hide accessibility descendants; in that case report
 * PROBE_FAILED/NOT_IN_VISIBLE_RESULTS, never guess a row coordinate or choose another provider.
 */
internal class FusionTvOandaRowProbe(private val service: AccessibilityService) {

    /** A result-list probe must never run on a chart or watchlist screen. */
    fun inspect(
        requestedBase: String,
        searchState: FusionState
    ): FusionTvSourceSelection = resolve(requestedBase,searchState,false,null,null)

    /** Search-audit only: scroll verified result list, never open a chart. */
    fun inspectWithScroll(requestedBase: String, searchState: FusionState,
                          allowScroll: Boolean, evidence: FusionSearchScrollEvidence):
        FusionTvSourceSelection = resolve(requestedBase,searchState,allowScroll,evidence,null)

    /** Re-resolve and verify the live row immediately before ACTION_CLICK.
     * Dispatch is not proof that the resulting chart opened.
     */
    fun openVerifiedRow(requestedBase: String, searchState: FusionState,
                        allowScroll: Boolean = false,
                        scrollEvidence: FusionSearchScrollEvidence? = null): FusionTvSourceSelection =
        resolve(requestedBase,searchState,allowScroll,scrollEvidence) { row ->
            row.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

    private fun resolve(
        requestedBase: String,
        searchState: FusionState,
        allowScroll: Boolean,
        scrollEvidence: FusionSearchScrollEvidence?,
        action: ((AccessibilityNodeInfo) -> Boolean)?
    ): FusionTvSourceSelection {
        val nowMs = SystemClock.elapsedRealtime()
        if (!searchState.confirmed || searchState.observedAtMs < 0L ||
            nowMs < searchState.observedAtMs ||
            nowMs - searchState.observedAtMs > 1_500L ||
            searchState.reading.app != FusionApp.TRADING_VIEW ||
            searchState.reading.screen != FusionScreen.SYMBOL_SEARCH ||
            searchState.reading.confidence < 80) {
            return failed("tradingview-symbol-search-not-confirmed")
        }
        val root = try { service.rootInActiveWindow }
            catch (_: RuntimeException) { null }
            ?: return failed("tradingview-root-unavailable")
        if (root.packageName?.toString() != TV_PACKAGE)
            return failed("tradingview-not-active")

        val rootBounds = Rect()
        try { root.getBoundsInScreen(rootBounds) }
        catch (_: RuntimeException) { return failed("invalid-root-bounds") }
        if (rootBounds.isEmpty) return failed("invalid-root-bounds")

        val expected = FusionTvOandaPolicy.normalizedBase(requestedBase)
        val candidates = ArrayList<AccessibilityNodeInfo>()
        val queryFields = ArrayList<AccessibilityNodeInfo>()
        val visibleNodes = ArrayList<AccessibilityNodeInfo>()
        fun eligibleQuery(node: AccessibilityNodeInfo): Boolean =
            FusionTvSearchInputPolicy.matches(
                listOfNotNull(node.hintText?.toString(),node.contentDescription?.toString()),
                node.isEditable,node.isPassword,node.isVisibleToUser,node.isEnabled) &&
                node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SET_TEXT }
        val screenLabels = ArrayList<String>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val started = SystemClock.elapsedRealtimeNanos()
        var nodesSeen = 0

        try {
            while (queue.isNotEmpty()) {
                if (nodesSeen++ >= MAX_NODES ||
                    SystemClock.elapsedRealtimeNanos() - started >= MAX_WORK_NS)
                    return failed("search-tree-incomplete")
                val (node, depth) = queue.removeFirst()
                if (eligibleQuery(node)) queryFields.add(node)
                if (!node.isPassword && !node.isEditable) {
                    if (node.isVisibleToUser) visibleNodes.add(node)
                    val labels = listOfNotNull(
                        node.text?.toString(), node.contentDescription?.toString()
                    ).map { it.trim().uppercase(Locale.US) }
                    screenLabels.addAll(labels.map { it.take(110) })
                    if (labels.any { it == expected || it == "OANDA:" + expected }) {
                        candidates.add(node)
                    }
                }
                if (depth >= MAX_DEPTH) {
                    if (node.childCount != 0) return failed("search-tree-too-deep")
                    continue
                }
                if (node.childCount > MAX_CHILDREN)
                    return failed("search-tree-too-wide")
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it to depth + 1) }
                }
            }

            // Revalidate the ACTUAL current Accessibility tree rather than
            // trusting a previously observed SYMBOL_SEARCH screen state.
            val currentScreen = FusionScreenClassifier.classify(
                FusionEvidence(TV_PACKAGE, screenLabels),
                knownSymbols = setOf(expected)
            )
            if (currentScreen.screen != FusionScreen.SYMBOL_SEARCH ||
                currentScreen.confidence < 80) {
                return failed("search-ui-changed-after-observation")
            }

            val query = queryFields.singleOrNull() ?: return failed("search-query-not-unique")
            fun exactLiveQuery(): Boolean =
                query.windowId == root.windowId && query.refresh() && eligibleQuery(query) &&
                    FusionTvSearchInputPolicy.exactQuery(expected,query.text?.toString())
            if (!exactLiveQuery()) return failed("search-query-not-confirmed")

            val rows = ArrayList<FusionTvSearchRow>()
            val rowNodes = HashMap<String,AccessibilityNodeInfo>()
            val conflictingKeys = HashSet<String>()
            for (candidate in candidates) {
                var parent = candidate.parent
                for (level in 0 until MAX_ANCESTORS) {
                    val row = parent ?: break
                    val rect = Rect()
                    row.getBoundsInScreen(rect)
                    // Stop before climbing into the whole list. The UI row is
                    // expected to be a small region on the phone screen.
                    if (rect.height() > maxOf(70, rootBounds.height() / 9)) break
                    if (rect.height() <= 0 || rect.width() <= 0) {
                        parent = row.parent
                        continue
                    }
                    val rowLabels = collectRowLabels(row)
                    if (rowLabels == null) return failed("oanda-row-incomplete")
                    val present = rowLabels.toSet()
                    val sameBase = expected in present || ("OANDA:" + expected) in present
                    val sameProvider = "OANDA" in present ||
                        ("OANDA:" + expected) in present
                    if (sameBase && sameProvider) {
                        // Larger container or multiple copies of the same
                        // ticker may span two broker rows: fail closed.
                        val repeatedTicker = rowLabels.count {
                            it == expected || it == "OANDA:" + expected
                        } > 1
                        val competitors = repeatedTicker || present.any {
                            it in KNOWN_OTHER_PROVIDERS
                        }
                        val key = rect.left.toString() + ":" + rect.top + ":" +
                            rect.right + ":" + rect.bottom
                        val priorNode = rowNodes.putIfAbsent(key,row)
                        if (priorNode != null && priorNode != row) conflictingKeys.add(key)
                        rows.add(FusionTvSearchRow(
                            rowKey = key,
                            providerLabel = present.first { it == "OANDA" || it == "OANDA:" + expected }
                                .substringBefore(':'),
                            tickerLabel = present.first { it == expected || it == "OANDA:" + expected },
                            isVisible = row.isVisibleToUser,
                            isEnabled = row.isEnabled,
                            hasCompetingProviderInSameRow = competitors,
                            isRowClickable = row.isClickable
                        ))
                        // The nearest shared row is sufficient. No need to
                        // inspect the larger list container.
                        break
                    }
                    parent = row.parent
                }
            }

            // Multiple detected label nodes can refer to the same row; only
            // distinct row rectangles count as separate source candidates.
            val unique = rows.groupBy { it.rowKey }.map { (key, sightings) ->
                val first = sightings.first()
                if (key in conflictingKeys || sightings.any { it != first })
                    first.copy(hasCompetingProviderInSameRow=true) else first
            }
            // A visible subtree alone does NOT prove the whole search result
            // list has been exhausted. Another OANDA row might be below fold.
            val selection = FusionTvOandaPolicy.selectUniqueRow(
                expected, unique, resultListExhausted = false
            )
            if (!exactLiveQuery()) return failed("search-query-changed-during-probe")
            if (allowScroll && scrollEvidence != null &&
                selection.status == FusionTvSourceStatus.NOT_IN_VISIBLE_RESULTS) {
                // Only scroll the unique result-list ancestor of visible target
                // labels, never the whole screen or an unrelated scrollable.
                val visibleTargets = candidates.filter { it.isVisibleToUser }
                if (visibleTargets.isEmpty()) return selection
                fun scrollAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                    var parent = node.parent
                    repeat(MAX_DEPTH) {
                        val n = parent ?: return null
                        if (n == root) return null
                        if (n.isScrollable && n.isEnabled && n.isVisibleToUser &&
                            n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD })
                            return n
                        parent = n.parent
                    }
                    return null
                }
                val ancestors = visibleTargets.map { scrollAncestor(it) }
                if (ancestors.any { it == null }) return selection
                val list = ancestors.filterNotNull().distinct().singleOrNull() ?: return selection
                val active = service.rootInActiveWindow ?: return selection
                if (active.packageName?.toString() != TV_PACKAGE ||
                    active.windowId != root.windowId || query.windowId != root.windowId ||
                    list.windowId != root.windowId ||
                    !exactLiveQuery() ||
                    !list.refresh() || !list.isScrollable || !list.isEnabled ||
                    !list.isVisibleToUser ||
                    list.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD } ||
                    SystemClock.elapsedRealtime()-nowMs > 1_500L) return selection
                // Compare only visible target/provider labels within this list.
                // A changed signature permits another attempt, but never proves
                // that the entire results list has been traversed.
                val listBounds = Rect()
                list.getBoundsInScreen(listBounds)
                val signature = visibleNodes.mapNotNull { node ->
                    val bounds = Rect()
                    node.getBoundsInScreen(bounds)
                    if (!Rect.intersects(listBounds,bounds) || bounds.isEmpty) return@mapNotNull null
                    val labels = listOfNotNull(node.text?.toString(),node.contentDescription?.toString())
                        .map { it.trim().uppercase(Locale.US) }
                        .filter { it == expected || it == "OANDA:" + expected ||
                            it == "OANDA" || it in KNOWN_OTHER_PROVIDERS }
                        .distinct().sorted()
                    if (labels.isEmpty()) null else labels.joinToString("|") +
                        "@${bounds.left}:${bounds.top}:${bounds.right}:${bounds.bottom}"
                }.distinct().sorted()
                if (!scrollEvidence.mayDispatch(root.windowId,expected,signature))
                    return selection.copy(reason = "oanda-scroll-awaiting-changed-results")
                if (!exactLiveQuery()) return failed("search-query-changed-before-scroll")
                val sent = list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                if (sent) scrollEvidence.dispatched(root.windowId,expected,signature)
                // Dispatch is not evidence of movement or list exhaustion.
                return selection.copy(reason = if (sent) "oanda-scroll-dispatched"
                    else "oanda-scroll-rejected")
            }
            if (selection.status != FusionTvSourceStatus.MATCH)
                return selection
            val selected = selection.row ?: return failed("missing-selected-row")
            val row = rowNodes[selected.rowKey] ?: return failed("missing-selected-node")
            val active = service.rootInActiveWindow ?: return failed("foreground-lost")
            if (active.packageName?.toString() != TV_PACKAGE ||
                active.windowId != root.windowId ||
                row.windowId != root.windowId ||
                SystemClock.elapsedRealtime() - nowMs > 1_500L ||
                !row.refresh() || !row.isVisibleToUser || !row.isEnabled || !row.isClickable)
                return failed("row-changed-before-click")
            val refreshed = Rect()
            row.getBoundsInScreen(refreshed)
            val refreshedKey = "${refreshed.left}:${refreshed.top}:${refreshed.right}:${refreshed.bottom}"
            if (refreshedKey != selected.rowKey) return failed("row-moved-before-click")
            val labels = collectRowLabels(row) ?: return failed("row-unreadable-before-click")
            if (!FusionTvOandaPolicy.refreshedRowMatches(expected, labels, KNOWN_OTHER_PROVIDERS))
                return failed("row-source-changed-before-click")
            if (!exactLiveQuery()) return failed("search-query-changed-before-click")
            if (action == null) return selection.copy(reason="oanda-row-refreshed-no-chart-opened")
            return if (action(row)) selection.copy(reason="oanda-row-click-dispatched-chart-unverified")
                else failed("oanda-row-click-rejected")
        } catch (_: RuntimeException) {
            return failed("stale-accessibility-nodes")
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

    private fun failed(reason: String) = FusionTvSourceSelection(
        FusionTvSourceStatus.PROBE_FAILED, null, reason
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
            "CAPITAL.COM", "CAPITALCOM", "IC", "PEPPERSTONE",
            "SAXO", "TVC", "FX_IDC", "EIGHTCAP", "FXOPEN", "BLACKBULL",
            "OANDA-DEMO"
        )
    }
}

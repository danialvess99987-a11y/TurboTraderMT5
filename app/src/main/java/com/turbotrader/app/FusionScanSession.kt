package com.turbotrader.app

import java.util.Locale

/**
 * Deterministic TradingView observation session for N user-chosen instruments.
 * Default project has 8 assets, but there is no artificial asset count cap.
 *
 * An external, separately-tested Android UI adapter must navigate, select
 * symbols/timeframes and extract actual indicator values. This class NEVER
 * taps, reads accounts or sends MT5 orders.
 */
internal data class FusionScanTarget(val baseSymbol: String, val timeframe: String)

internal enum class FusionScanOutcome { COLLECTED, UNAVAILABLE }

internal data class FusionScanRecord(
    val target: FusionScanTarget,
    val outcome: FusionScanOutcome,
    val frame: FusionIndicatorSnapshot?,
    val source: String,
    val explanation: String
)

internal data class FusionScanProgress(
    val current: FusionScanTarget?,
    val collected: Int,
    val unavailable: Int,
    val total: Int,
    val paused: Boolean
) {
    val complete: Boolean get() = current == null && collected + unavailable == total
}

internal class FusionScanSession(
    configuredSymbols: List<String>,
    timeframes: List<String> = listOf("M15", "M5", "M1")
) {
    private val instruments = configuredSymbols.map { it.trim().uppercase(Locale.US) }
        .filter { it.isNotBlank() }.distinct()
    private val requiredTimeframes = timeframes.map { it.uppercase(Locale.US) }.distinct()
    private val targets = instruments.flatMap { symbol ->
        requiredTimeframes.map { FusionScanTarget(symbol, it) }
    }
    private val records = LinkedHashMap<FusionScanTarget, FusionScanRecord>()
    private var nextIndex = 0
    private var isPaused = false

    init {
        require(instruments.isNotEmpty())
        require(requiredTimeframes.isNotEmpty())
        require(requiredTimeframes.all { it in setOf("M1", "M5", "M15") })
    }

    fun current(): FusionScanTarget? = if (isPaused) null else targets.getOrNull(nextIndex)

    fun pause() { isPaused = true }

    fun resume() { isPaused = false }

    fun progress(): FusionScanProgress {
        val done = records.values
        return FusionScanProgress(
            current = current(),
            collected = done.count { it.outcome == FusionScanOutcome.COLLECTED },
            unavailable = done.count { it.outcome == FusionScanOutcome.UNAVAILABLE },
            total = targets.size,
            paused = isPaused
        )
    }

    /**
     * Accept data ONLY when both the app and the actual on-screen chart,
     * instrument and timeframe were separately verified.
     */
    fun record(
        target: FusionScanTarget,
        reading: FusionIndicatorSnapshot,
        confirmedUi: FusionState,
        verifiedTimeframeOnScreen: String,
        observedAtMs: Long,
        sourceLabel: String,
        sourceProof: FusionTvChartSourceProof
    ): Boolean {
        if (isPaused || target != current() || sourceLabel.isBlank()) return false
        // OANDA is an explicit product requirement, not an implicit fallback.
        // The full chart ticker (OANDA:SYMBOL) must be freshly verified.
        // Both indicator and UI must be from the SAME observation frame as the
        // OANDA chart-header proof. A stale screenshot cannot be relabeled.
        if (!sourceProof.matches(target.baseSymbol, confirmedUi.frameId, observedAtMs) ||
            reading.frameId == null || reading.frameId != confirmedUi.frameId) return false
        if (!confirmedUi.confirmed || confirmedUi.reading.app != FusionApp.TRADING_VIEW ||
            confirmedUi.reading.screen != FusionScreen.CHART ||
            confirmedUi.reading.symbol != target.baseSymbol) return false
        if (reading.timeframe.uppercase(Locale.US) != target.timeframe ||
            verifiedTimeframeOnScreen.uppercase(Locale.US) != target.timeframe) return false
        if (confirmedUi.observedAtMs > observedAtMs ||
            observedAtMs - confirmedUi.observedAtMs > 1_500L) return false
        if (reading.asOfMs < 0L || reading.asOfMs > observedAtMs ||
            observedAtMs - reading.asOfMs > 25_000L) return false

        // A real captured chart frame may supply only one scan target.
        // Never relabel a previously collected screenshot as another timeframe or asset.
        if (records.values.any { it.frame?.frameId == reading.frameId }) return false

        records[target] = FusionScanRecord(
            target = target, outcome = FusionScanOutcome.COLLECTED,
            frame = reading,
            source = sourceProof.chartFullTicker,
            explanation = "verified-oanda-chart-and-timeframe:" + sourceLabel
        )
        nextIndex++
        return true
    }

    /**
     * A known UI failure is reported to the user as unavailable; silently
     * substituting the previous asset's data is forbidden.
     */
    fun markUnavailable(target: FusionScanTarget, reason: String): Boolean {
        if (isPaused || target != current() || reason.isBlank()) return false
        records[target] = FusionScanRecord(
            target = target, outcome = FusionScanOutcome.UNAVAILABLE,
            frame = null, source = "", explanation = reason
        )
        nextIndex++
        return true
    }

    /** Mark only the remaining timeframes of the CURRENT asset, never another asset. */
    fun markCurrentAssetUnavailable(expected: FusionScanTarget, reason: String): Int {
        if (isPaused || current() != expected || reason.isBlank()) return 0
        var count = 0
        while (true) {
            val next = current() ?: break
            if (next.baseSymbol != expected.baseSymbol) break
            if (!markUnavailable(next, reason)) break
            count++
        }
        return count
    }

    fun reports(): List<FusionScanRecord> = records.values.toList()

    fun configuredAssets(): List<String> = instruments.toList()

    fun framesFor(symbol: String): List<FusionIndicatorSnapshot> =
        records.values.filter {
            it.target.baseSymbol == symbol.uppercase(Locale.US) &&
                it.outcome == FusionScanOutcome.COLLECTED
        }.mapNotNull { it.frame }
}

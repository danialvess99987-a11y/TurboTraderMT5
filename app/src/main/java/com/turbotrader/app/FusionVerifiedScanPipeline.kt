package com.turbotrader.app

/**
 * Read-only integration boundary for the Android adapter. The registry must
 * be the same instance owned by the actual window capture service.
 * This pipeline never navigates, invents quotes or authorizes orders.
 */
internal class FusionVerifiedScanPipeline(
    configuredSymbols: List<String>,
    private val registry: FusionWindowFrameRegistry,
    brokerMapping: Map<String, String>,
    private val settings: FusionScannerSettings = FusionScannerSettings()
) {
    private val session = FusionScanSession(configuredSymbols)
    private val mapping = brokerMapping.toMap()

    @Synchronized fun current(): FusionScanTarget? = session.current()
    @Synchronized fun progress(): FusionScanProgress = session.progress()
    @Synchronized fun reports(): List<FusionScanRecord> = session.reports()
    private var quotesSnapshot = emptyList<FusionVerifiedMt5Quote>()
    private var availableSnapshot = emptySet<String>()
    @Synchronized fun pause() {
        quotesSnapshot = emptyList()
        availableSnapshot = emptySet()
        session.pause()
    }

    /** Necessary evidence only. Never substitutes for broker execution checks. */
    @Synchronized fun matchesLeader(symbol: String, side: String, nowMs: Long): Boolean {
        if (side != "BUY" && side != "SELL") return false
        val best = assess(quotesSnapshot,availableSnapshot,nowMs).firstOrNull {
            it.hasUsableEvidence && it.side != FusionTradeSide.NONE
        } ?: return false
        return best.mt5Symbol == symbol && best.side.name == side
    }
    @Synchronized fun resume() = session.resume()

    @Synchronized
    fun accept(target: FusionScanTarget, indicator: FusionIndicatorSnapshot,
               ui: FusionState, timeframeOnScreen: String,
               proof: FusionTvChartSourceProof?, nowMs: Long): Boolean {
        if (target != session.current() || proof == null) return false
        if (!registry.checkTvScan(target.baseSymbol, proof, ui, indicator, nowMs))
            return false
        return session.record(target, indicator, ui, timeframeOnScreen,
            nowMs, "registered TradingView chart", proof)
    }

    @Synchronized
    fun unavailable(target: FusionScanTarget, reason: String): Boolean =
        session.markUnavailable(target, reason)

    @Synchronized
    fun unavailableAsset(target: FusionScanTarget, reason: String): Int =
        session.markCurrentAssetUnavailable(target, reason)

    /** Recompute on demand so that previously collected stale evidence
     * cannot be reused as a current ranking. Incomplete assets stay visible
     * as missing data; already complete assets need not wait for the rest.
     */
    @Synchronized
    fun assess(quotes: List<FusionVerifiedMt5Quote>, availableMt5: Set<String>,
               nowMs: Long): List<FusionAssetAssessment> {
        quotesSnapshot = quotes.toList()
        availableSnapshot = availableMt5.toSet()
        val readings = FusionScanAssembler.combine(session, quotes, mapping,
            nowMs, settings.quoteMaxAgeMs, settings.indicatorMaxAgeMs)
        return FusionMarketRanking.evaluate(readings, session.configuredAssets(),
            availableMt5, nowMs, settings, brokerSymbolMap = mapping)
    }
}

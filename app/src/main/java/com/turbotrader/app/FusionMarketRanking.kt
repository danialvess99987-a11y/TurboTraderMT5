package com.turbotrader.app

import java.util.Locale
/**
 * Read-only opportunity comparison. NOT a feed connector, trading signal
 * authority, or order executor. Every input must come from a separately
 * validated/fresh source and user-configured broker-symbol mapping.
 *
 * NO demo/real checks, no daily quotas, no lot caps, no silent cooldowns.
 */
internal enum class FusionTradeSide { BUY, SELL, NONE }
internal enum class FusionDataStatus {
    READY, SYMBOL_NOT_CONFIGURED, BROKER_SYMBOL_UNKNOWN, BAD_QUOTE,
    QUOTE_STALE, MISSING_TIMEFRAME, INDICATORS_STALE, BAD_INDICATORS,
    NO_ALIGNED_TREND, NO_MARKET_READING, AMBIGUOUS_READINGS,
    TV_SOURCE_UNVERIFIED
}
internal data class FusionIndicatorSnapshot(
    val timeframe: String,
    val asOfMs: Long,
    val emaFast: Double,
    val emaSlow: Double,
    val rsi: Double,
    val adx: Double,
    val atr: Double,
    /** Same source frame ID as the chart proof, when sourced from a screenshot. */
    val frameId: Long? = null
)

internal data class FusionMarketReading(
    val baseSymbol: String,
    val mt5Symbol: String,
    val quoteAsOfMs: Long,
    val bid: Double,
    val ask: Double,
    /** Both costs already converted into instrument PRICE units. */
    val estimatedSlippagePrice: Double,
    val commissionPriceEquivalent: Double,
    val frames: List<FusionIndicatorSnapshot>,
    val sourceLabel: String
)

internal data class FusionScannerSettings(
    /** Explicit strategy data-quality thresholds. Not a trade-count quota. */
    val quoteMaxAgeMs: Long = 8_000L,
    val indicatorMaxAgeMs: Long = 25_000L
) {
    init {
        require(quoteMaxAgeMs > 0L)
        require(indicatorMaxAgeMs > 0L)
    }
}
internal data class FusionAssetAssessment(
    val baseSymbol: String,
    val mt5Symbol: String,
    val status: FusionDataStatus,
    val side: FusionTradeSide,
    val score: Int,
    /** Spread+estimated slippage+commission compared to M5 ATR. */
    val costToAtrRatio: Double?,
    val sourceLabel: String,
    val reason: String
) {
    val hasUsableEvidence: Boolean get() = status == FusionDataStatus.READY
}

/**
 * Confidence is a RELATIVE strategy ranking; it is not a win probability.
 * A valid ranking NEVER authorizes an order without separate reconciliation.
 */
internal object FusionMarketRanking {
    fun evaluate(
        readings: List<FusionMarketReading>,
        configuredSymbols: List<String>,
        availableMt5Symbols: Set<String>,
        nowMs: Long,
        settings: FusionScannerSettings = FusionScannerSettings(),
        /** Exact owner-approved base -> broker symbol, never inferred from suffix. */
        brokerSymbolMap: Map<String, String>
    ): List<FusionAssetAssessment> {
        val userSymbols = configuredSymbols.map { it.uppercase(Locale.US) }.distinct()
        val allowedMt5 = availableMt5Symbols // MT5 symbol names are case sensitive.
        val mapped = brokerSymbolMap.mapKeys { it.key.uppercase(Locale.US) }
        val observed = readings.groupBy { it.baseSymbol.uppercase(Locale.US) }
        return userSymbols.map { symbol ->
            val versions = observed[symbol].orEmpty()
            // Do NOT silently pick the newest of conflicting readings:
            // identical symbol from two sources is an ambiguous market state.
            when (versions.size) {
                0 -> FusionAssetAssessment(
                    symbol, "", FusionDataStatus.NO_MARKET_READING,
                    FusionTradeSide.NONE, 0, null, "", "no-market-reading"
                )
                1 -> assess(
                    versions.single(), symbol, allowedMt5, mapped[symbol],
                    nowMs, settings
                )
                else -> FusionAssetAssessment(
                    symbol, "", FusionDataStatus.AMBIGUOUS_READINGS,
                    FusionTradeSide.NONE, 0, null, "", "duplicate-or-conflicting-readings"
                )
            }
        }.sortedWith(
            compareByDescending<FusionAssetAssessment> { it.hasUsableEvidence }
                .thenByDescending { it.score }.thenBy { it.baseSymbol }
        )
    }

    private fun assess(
        sample: FusionMarketReading,
        expectedBase: String,
        mt5Symbols: Set<String>,
        mappedBrokerSymbol: String?,
        now: Long,
        settings: FusionScannerSettings
    ): FusionAssetAssessment {
        fun fail(status: FusionDataStatus, why: String) = FusionAssetAssessment(
            expectedBase, sample.mt5Symbol, status, FusionTradeSide.NONE,
            0, null, sample.sourceLabel, why
        )
        if (mappedBrokerSymbol == null || mappedBrokerSymbol.isBlank())
            return fail(FusionDataStatus.SYMBOL_NOT_CONFIGURED, "owner-mt5-mapping-required")
        if (sample.mt5Symbol != mappedBrokerSymbol ||
            mappedBrokerSymbol !in mt5Symbols)
            return fail(FusionDataStatus.BROKER_SYMBOL_UNKNOWN, "exact-mt5-symbol-not-verified")
        val provenancePrefix = FusionTvOandaPolicy.requiredChartTicker(expectedBase) + " + MT5:"
        if (!sample.sourceLabel.startsWith(provenancePrefix) ||
            sample.sourceLabel.length == provenancePrefix.length)
            return fail(FusionDataStatus.TV_SOURCE_UNVERIFIED, "exact-oanda-source-not-verified")
        val priceValid = sample.bid.isFinite() && sample.ask.isFinite() &&
            sample.bid > 0.0 && sample.ask >= sample.bid &&
            sample.estimatedSlippagePrice.isFinite() &&
            sample.estimatedSlippagePrice >= 0.0 &&
            sample.commissionPriceEquivalent.isFinite() &&
            sample.commissionPriceEquivalent >= 0.0
        if (!priceValid) return fail(FusionDataStatus.BAD_QUOTE, "invalid-bid-ask-or-price-cost")
        if (sample.quoteAsOfMs < 0L || now < sample.quoteAsOfMs ||
            now - sample.quoteAsOfMs > settings.quoteMaxAgeMs)
            return fail(FusionDataStatus.QUOTE_STALE, "quote-not-current")

        val byTf = sample.frames.groupBy { it.timeframe.uppercase(Locale.US) }
        val frames = listOf("M1", "M5", "M15").map { tf ->
            byTf[tf]?.singleOrNull()
                ?: return fail(FusionDataStatus.MISSING_TIMEFRAME, "missing-or-ambiguous-$tf")
        }
        if (frames.any { it.asOfMs < 0L || it.asOfMs > now ||
                now - it.asOfMs > settings.indicatorMaxAgeMs })
            return fail(FusionDataStatus.INDICATORS_STALE, "indicators-not-current")
        val validFrames = frames.all {
            it.emaFast.isFinite() && it.emaSlow.isFinite() &&
                it.emaFast > 0.0 && it.emaSlow > 0.0 &&
                it.rsi.isFinite() && it.rsi in 0.0..100.0 &&
                it.adx.isFinite() && it.adx in 0.0..100.0 &&
                it.atr.isFinite() && it.atr > 0.0
        }
        if (!validFrames) return fail(FusionDataStatus.BAD_INDICATORS, "invalid-indicators")

        val (m1, m5, m15) = frames
        val trend15 = m15.emaFast.compareTo(m15.emaSlow)
        val trend5 = m5.emaFast.compareTo(m5.emaSlow)
        val side = when {
            trend15 > 0 && trend5 > 0 -> FusionTradeSide.BUY
            trend15 < 0 && trend5 < 0 -> FusionTradeSide.SELL
            else -> FusionTradeSide.NONE
        }
        if (side == FusionTradeSide.NONE)
            return fail(FusionDataStatus.NO_ALIGNED_TREND, "m15-m5-direction-disagreement")

        val spread = sample.ask - sample.bid
        val executionCost = spread + sample.estimatedSlippagePrice +
            sample.commissionPriceEquivalent
        val costRatio = executionCost / m5.atr
        val momentumAligned = when (side) {
            FusionTradeSide.BUY -> m5.rsi > 50.0 && m1.rsi >= 50.0
            FusionTradeSide.SELL -> m5.rsi < 50.0 && m1.rsi <= 50.0
            FusionTradeSide.NONE -> false
        }
        val entryAligned = when (side) {
            FusionTradeSide.BUY -> m1.emaFast > m1.emaSlow
            FusionTradeSide.SELL -> m1.emaFast < m1.emaSlow
            FusionTradeSide.NONE -> false
        }
        val trendScore = 25.0
        val strengthScore = (m15.adx / 40.0).coerceIn(0.0, 1.0) * 15.0
        val momentumScore = if (momentumAligned) 15.0 else 0.0
        val volatilityRatio = (m5.atr / m15.atr).coerceIn(0.0, 1.0)
        val volatilityScore = volatilityRatio * 15.0
        val costScore = (1.0 - costRatio).coerceIn(0.0, 1.0) * 20.0
        val entryScore = if (entryAligned) 10.0 else 0.0
        val score = (trendScore + strengthScore + momentumScore +
            volatilityScore + costScore + entryScore)
            .toInt().coerceIn(0, 100)
        return FusionAssetAssessment(
            expectedBase, sample.mt5Symbol,
            FusionDataStatus.READY, side, score,
            costRatio, sample.sourceLabel,
            "relative-opportunity-score-not-trade-authorization"
        )
    }
}

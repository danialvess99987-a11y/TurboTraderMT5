package com.turbotrader.app

import java.util.Locale

/**
 * Broker quotes and TradingView UI indicators are distinct inputs.
 * This assembler cannot fabricate either source, and it never trades.
 */
internal data class FusionVerifiedMt5Quote(
    val symbol: String,
    val bid: Double,
    val ask: Double,
    val asOfMs: Long,
    val slippagePriceEstimate: Double,
    val commissionPriceEquivalent: Double,
    val sourceName: String
)

internal object FusionScanAssembler {
    fun combine(
        session: FusionScanSession,
        verifiedQuotes: List<FusionVerifiedMt5Quote>,
        configuredMt5Mapping: Map<String, String>,
        /** All timestamps must share Android elapsedRealtime time domain. */
        nowMs: Long,
        maxQuoteAgeMs: Long = 8_000L,
        maxFrameAgeMs: Long = 25_000L
    ): List<FusionMarketReading> {
        require(nowMs >= 0L)
        require(maxQuoteAgeMs > 0L && maxFrameAgeMs > 0L)
        val mapping = configuredMt5Mapping.entries.associate {
            it.key.uppercase(Locale.US) to it.value
        }
        return session.configuredAssets().mapNotNull { base ->
            val exactBrokerSymbol = mapping[base] ?: return@mapNotNull null
            if (mapping.values.count { it == exactBrokerSymbol } != 1) return@mapNotNull null
            // Two quotes for same instrument are ambiguous; don't silently
            // choose one by timestamp when sources may disagree.
            val quotes = verifiedQuotes.filter {
                it.symbol == exactBrokerSymbol && it.sourceName.isNotBlank()
            }
            if (quotes.size != 1) return@mapNotNull null
            val exactOandaChart = FusionTvOandaPolicy.requiredChartTicker(base)
            val collected = session.reports().filter {
                it.target.baseSymbol == base && it.outcome == FusionScanOutcome.COLLECTED
            }
            if (collected.size != 3 || collected.any { it.source != exactOandaChart })
                return@mapNotNull null
            val frames = session.framesFor(base)
            if (frames.size != 3 ||
                frames.map { it.timeframe.uppercase(Locale.US) }.toSet() !=
                    setOf("M1", "M5", "M15")) return@mapNotNull null
            val quote = quotes.single()
            val numericQuoteValid = quote.bid.isFinite() && quote.ask.isFinite() &&
                quote.bid > 0.0 && quote.ask >= quote.bid &&
                quote.slippagePriceEstimate.isFinite() &&
                quote.slippagePriceEstimate >= 0.0 &&
                quote.commissionPriceEquivalent.isFinite() &&
                quote.commissionPriceEquivalent >= 0.0
            if (!numericQuoteValid || quote.asOfMs < 0L || quote.asOfMs > nowMs ||
                nowMs - quote.asOfMs > maxQuoteAgeMs) return@mapNotNull null
            if (frames.any { it.asOfMs < 0L || it.asOfMs > nowMs ||
                    nowMs - it.asOfMs > maxFrameAgeMs }) return@mapNotNull null
            FusionMarketReading(
                baseSymbol = base,
                mt5Symbol = exactBrokerSymbol,
                quoteAsOfMs = quote.asOfMs,
                bid = quote.bid,
                ask = quote.ask,
                estimatedSlippagePrice = quote.slippagePriceEstimate,
                commissionPriceEquivalent = quote.commissionPriceEquivalent,
                frames = frames,
                sourceLabel = exactOandaChart + " + MT5:" + quote.sourceName
            )
        }
    }
}

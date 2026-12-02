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
        configuredMt5Mapping: Map<String, String>
    ): List<FusionMarketReading> {
        val mapping = configuredMt5Mapping.entries.associate {
            it.key.uppercase(Locale.US) to it.value
        }
        return session.configuredAssets().mapNotNull { base ->
            val exactBrokerSymbol = mapping[base] ?: return@mapNotNull null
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

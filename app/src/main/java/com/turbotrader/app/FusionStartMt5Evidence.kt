package com.turbotrader.app

/** Read-only handoff. Times are monotonic capture times from the same Android service. */
internal class FusionStartMt5Evidence(
    private val startedAtMs: Long,
    private val handoffAtMs: Long,
    observations: List<FusionAuditChartObservation>,
    private val settings: FusionScannerSettings = FusionScannerSettings(),
    brokerMapping: Map<String, String> = FusionScreenClassifier.DEFAULT_SYMBOLS.associateWith { it },
    val signal: FusionOandaSignal? = null
) {
    private val baseByBroker = FusionBrokerMapping.unambiguous(brokerMapping)
        .entries.associate { (base, broker) -> broker to base }
    private val frames = observations.groupBy { it.target.baseSymbol }.mapValues { (_, asset) ->
        asset.groupBy { it.target.timeframe }.mapNotNull { (timeframe, candidates) ->
            val observation = candidates.singleOrNull() ?: return@mapNotNull null
            if (observation.capturedAtMs !in startedAtMs..handoffAtMs) return@mapNotNull null
            timeframe to observation.capturedAtMs
        }.toMap()
    }
    private val latestMatchedCaptureAtMs = baseByBroker.values.asSequence()
        .mapNotNull { frames[it] }
        .flatMap { it.values.asSequence() }
        .maxOrNull()

    data class Match(
        val symbol: String,
        val oandaSymbol: String,
        val freshTimeframes: Set<String>,
        val elapsedMs: Long
    )

    data class Quote(val bid: Double, val ask: Double)

    fun recognizes(symbol: String): Boolean = symbol in baseByBroker

    fun match(symbol: String, quote: Quote, capturedAtMs: Long, nowMs: Long): Match? {
        if (signal != null && symbol != signal.brokerSymbol) return null
        val base = baseByBroker[symbol] ?: return null
        val asset = frames[base] ?: return null
        if (capturedAtMs < handoffAtMs || !FusionCloseEvidence.freshFrame(capturedAtMs, nowMs) ||
            !quote.bid.isFinite() || !quote.ask.isFinite() || quote.bid <= 0 || quote.ask < quote.bid)
            return null
        val fresh = asset.filterValues { nowMs - it <= settings.indicatorMaxAgeMs }.keys
        if (fresh.isEmpty() || signal != null && fresh != setOf("M1", "M5", "M15")) return null
        return Match(symbol, base, fresh, nowMs - startedAtMs)
    }

    fun expired(nowMs: Long): Boolean {
        val latestCapture = signal?.oldestCaptureMs ?: latestMatchedCaptureAtMs ?: return true
        return nowMs < handoffAtMs || nowMs - latestCapture > settings.indicatorMaxAgeMs
    }

    companion object {
        private val price = Regex("""\d+\.\d+""")

        /** Accept one explicit price per labeled side. Never fill a missing bid or ask. */
        fun quote(sellLines: List<String>, buyLines: List<String>): Quote? {
            val bidText = sidePrice("SELL", sellLines) ?: return null
            val askText = sidePrice("BUY", buyLines) ?: return null
            if (bidText.substringAfter('.').length != askText.substringAfter('.').length) return null
            val bid = bidText.toDoubleOrNull() ?: return null
            val ask = askText.toDoubleOrNull() ?: return null
            return Quote(bid, ask).takeIf { bid.isFinite() && ask.isFinite() && bid > 0 && ask >= bid }
        }

        private fun sidePrice(side: String, lines: List<String>): String? {
            val labels = lines.map(String::trim)
            val label = labels.singleOrNull { it == side || it.startsWith("$side ") } ?: return null
            val rawPrice = if (label == side) labels.singleOrNull { it != side }
                else label.removePrefix(side).trim().takeIf { labels.size == 1 }
            return rawPrice?.takeIf(price::matches)
        }
    }
}

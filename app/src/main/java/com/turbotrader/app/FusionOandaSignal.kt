package com.turbotrader.app

import kotlin.math.abs

/** Technical setup from three independently confirmed TradingView chart frames. */
internal data class FusionOandaSignal(
    val baseSymbol: String,
    val brokerSymbol: String,
    val side: FusionTradeSide,
    val trendScore: Double,
    val atrM5: Double,
    val oldestCaptureMs: Long
) {
    fun spreadToAtr(quote: FusionStartMt5Evidence.Quote): Double? {
        if (!quote.bid.isFinite() || !quote.ask.isFinite() || quote.bid <= 0 || quote.ask < quote.bid)
            return null
        return ((quote.ask - quote.bid) / atrM5).takeIf(Double::isFinite)
    }
}

internal object FusionOandaSignals {
    private val timeframes = setOf("M1", "M5", "M15")

    fun rank(
        observations: List<FusionAuditChartObservation>,
        mapping: Map<String, String>,
        nowMs: Long,
        maxAgeMs: Long = FusionScannerSettings().indicatorMaxAgeMs
    ): List<FusionOandaSignal> = rankFrames(observations, mapping) { nowMs to maxAgeMs }

    /** Compare assets at the time each chart was scanned. The winner still
     * needs fresh frames before MT5 navigation. */
    fun rankForRefresh(
        observations: List<FusionAuditChartObservation>,
        mapping: Map<String, String>,
        nowMs: Long,
        maxAgeMs: Long = FusionScannerSettings().indicatorMaxAgeMs
    ): List<FusionOandaSignal> = rankFrames(observations.filter { it.capturedAtMs <= nowMs }, mapping) {
        it.maxOf { frame -> frame.capturedAtMs } to maxAgeMs
    }

    fun replaceAssetFrames(
        previous: List<FusionAuditChartObservation>,
        symbol: String,
        refreshed: List<FusionAuditChartObservation>
    ): List<FusionAuditChartObservation> =
        previous.filterNot { it.target.baseSymbol == symbol } +
            refreshed.filter { it.target.baseSymbol == symbol }

    private fun rankFrames(
        observations: List<FusionAuditChartObservation>,
        mapping: Map<String, String>,
        freshness: (List<FusionAuditChartObservation>) -> Pair<Long, Long>
    ): List<FusionOandaSignal> {
        val exact = FusionBrokerMapping.unambiguous(mapping)
        val repeatedFrames = observations.groupingBy { it.frameId }.eachCount()
        return observations.groupBy { it.target.baseSymbol }.mapNotNull { (base, chartFrames) ->
            val broker = exact[base] ?: return@mapNotNull null
            val (nowMs, maxAgeMs) = freshness(chartFrames)
            if (chartFrames.size != timeframes.size ||
                chartFrames.map { it.target.timeframe }.toSet() != timeframes ||
                chartFrames.any { it.frameId <= 0 || repeatedFrames[it.frameId] != 1 ||
                    it.capturedAtMs < 0 || it.capturedAtMs > nowMs ||
                    nowMs - it.capturedAtMs > maxAgeMs }) return@mapNotNull null

            val legends = chartFrames.map { frame -> legend(frame) ?: return@mapNotNull null }
            if (legends.map { it.periods }.distinct().size != 1) return@mapNotNull null
            val snapshots = legends.associateBy { it.snapshot.timeframe }
            val m1 = snapshots.getValue("M1").snapshot
            val m5 = snapshots.getValue("M5").snapshot
            val m15 = snapshots.getValue("M15").snapshot
            val side = when {
                legends.all { it.snapshot.emaFast > it.snapshot.emaSlow && it.snapshot.rsi > 50 } ->
                    FusionTradeSide.BUY
                legends.all { it.snapshot.emaFast < it.snapshot.emaSlow && it.snapshot.rsi < 50 } ->
                    FusionTradeSide.SELL
                else -> return@mapNotNull null
            }
            val separation = listOf(m1, m5, m15).map {
                (abs(it.emaFast - it.emaSlow) / it.atr).coerceIn(0.0, 1.0)
            }.average()
            // Relative score across instruments. This is a chart measure, not a win probability.
            val strength = m15.adx / 100
            val momentum = abs(m5.rsi - 50) / 50
            FusionOandaSignal(base, broker, side, (separation * 50 + strength * 30 + momentum * 20),
                m5.atr, chartFrames.minOf { it.capturedAtMs })
        }.sortedWith(compareByDescending<FusionOandaSignal> { it.trendScore }
            .thenByDescending { it.oldestCaptureMs }.thenBy { it.baseSymbol })
    }

    private data class Legend(val periods: FusionIndicatorPeriods, val snapshot: FusionIndicatorSnapshot)

    private fun legend(frame: FusionAuditChartObservation): Legend? {
        val layout = frame.layout ?: return null
        // Full-window OCR candidates are insufficient. Use the unique,
        // non-overlapping rows located by the same chart header.
        val rows = layout.rows.filter {
            it.bounds.top >= layout.header.bottom &&
                it.bounds.top < layout.header.bottom + layout.height * 0.35 &&
                abs(it.bounds.left - layout.header.left) <= layout.width * 0.12
        }.map { it.row }
        val ema = rows.filter { it.name == "EMA" }.sortedBy { it.period }
        if (ema.size != 2 || ema[0].period >= ema[1].period || rows.any { it.period <= 0 }) return null
        val rsi = rows.singleOrNull { it.name == "RSI" } ?: return null
        val adx = rows.singleOrNull { it.name == "ADX" } ?: return null
        val atr = rows.singleOrNull { it.name == "ATR" } ?: return null
        val periods = FusionIndicatorPeriods(ema[0].period, ema[1].period, rsi.period, adx.period, atr.period)
        val snapshot = FusionIndicatorTextParser.fromRows(rows, periods, frame.target.timeframe,
            frame.frameId, frame.capturedAtMs) ?: return null
        return Legend(periods, snapshot)
    }
}

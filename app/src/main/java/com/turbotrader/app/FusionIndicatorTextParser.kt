package com.turbotrader.app

import java.util.Locale

/** Periods are supplied by the owner-approved indicator configuration. */
internal data class FusionIndicatorPeriods(
    val emaFast: Int, val emaSlow: Int, val rsi: Int, val adx: Int, val atr: Int
) {
    init {
        require(emaFast > 0 && emaSlow > emaFast && rsi > 0 && adx > 0 && atr > 0)
    }
}

/** Strict parser for explicitly labeled legend rows in a verified chart ROI.
 * Unsupported display formats are missing evidence, not guessed values.
 */
internal object FusionIndicatorTextParser {
    fun parse(lines: List<String>, periods: FusionIndicatorPeriods,
              timeframe: String, frameId: Long, capturedAtMs: Long): FusionIndicatorSnapshot? {
        if (frameId <= 0 || capturedAtMs < 0 ||
            timeframe !in setOf("M1","M5","M15")) return null
        val row = Regex("""^(EMA|RSI|ADX|ATR)\s*\(?\s*([0-9]+)\s*\)?\s*[:=]?\s+([0-9]+(?:\.[0-9]+)?)$""")
        val values = lines.mapNotNull {
            val m = row.matchEntire(it.trim().uppercase(Locale.US)) ?: return@mapNotNull null
            val period = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            val value = m.groupValues[3].toDoubleOrNull() ?: return@mapNotNull null
            FusionIndicatorAuditRow(m.groupValues[1],period,value)
        }
        return fromRows(values, periods, timeframe, frameId, capturedAtMs)
    }

    fun fromRows(values: List<FusionIndicatorAuditRow>, periods: FusionIndicatorPeriods,
                 timeframe: String, frameId: Long, capturedAtMs: Long): FusionIndicatorSnapshot? {
        if (frameId <= 0 || capturedAtMs < 0 || timeframe !in setOf("M1","M5","M15")) return null
        fun value(name: String, period: Int): Double? =
            values.filter { it.name == name && it.period == period }.singleOrNull()?.value
                ?.takeIf { it.isFinite() }
        val fast = value("EMA",periods.emaFast) ?: return null
        val slow = value("EMA",periods.emaSlow) ?: return null
        val rsi = value("RSI",periods.rsi) ?: return null
        val adx = value("ADX",periods.adx) ?: return null
        val atr = value("ATR",periods.atr) ?: return null
        if (fast <= 0 || slow <= 0 || rsi !in 0.0..100.0 || adx !in 0.0..100.0 || atr <= 0)
            return null
        return FusionIndicatorSnapshot(timeframe,capturedAtMs,fast,slow,rsi,adx,atr,frameId)
    }
}

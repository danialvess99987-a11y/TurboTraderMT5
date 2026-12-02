package com.turbotrader.app

import java.math.BigDecimal
import java.util.Locale

/** An inspected candle, NOT a realtime quote or confirmed closed bar.
 * Capture time is observation time, not the candle's exchange timestamp. */
internal data class FusionInspectedOhlc(
    val symbol: String,
    val timeframe: String,
    val frameId: Long,
    val windowId: Int,
    val capturedAtMs: Long,
    val open: BigDecimal,
    val high: BigDecimal,
    val low: BigDecimal,
    val close: BigDecimal
)

/** Strict decoder of a measured, dedicated OHLC region. Supports explicit
 * English O/H/L/C and Open/High/Low/Close labels, dot decimal only.
 * No locale guessing, unlabeled numbers, or inferred candle timestamps.
 * Caller must independently measure inspection visibility and the OHLC ROI.
 * This module does not capture, navigate or execute orders. */
internal object FusionOhlcInspectionParser {
    private val pair = Regex("""(OPEN|HIGH|LOW|CLOSE|O|H|L|C)\s*[:=]?\s*([0-9]{1,18}(?:\.[0-9]{1,12})?)(?=\s|$)""")

    fun parse(frame: FusionChartInspectionFrame, labels: List<String>,
              nowMs: Long): FusionInspectedOhlc? {
        if (frame.app != FusionApp.TRADING_VIEW || !frame.chartConfirmed ||
            !frame.clearPlot || frame.inspectionVisible != true ||
            frame.symbol.isBlank() || frame.timeframe !in setOf("M1","M5","M15") ||
            frame.frameId <= 0 || frame.windowId < 0 || frame.capturedAtMs < 0 ||
            nowMs < frame.capturedAtMs || nowMs-frame.capturedAtMs > 1500L ||
            frame.sourceProof?.windowId != frame.windowId ||
            !frame.sourceProof.matches(frame.symbol,frame.frameId,frame.capturedAtMs) ||
            frame.sourceProof.observedAtMs != frame.capturedAtMs ||
            labels.isEmpty() || labels.size > 16) return null

        val values = decodeLabels(labels) ?: return null
        return FusionInspectedOhlc(frame.symbol,frame.timeframe,frame.frameId,
            frame.windowId,frame.capturedAtMs,values.open,values.high,values.low,values.close)
    }

    /** Numeric text only, NOT evidence of an inspected or live candle. */
    internal data class Values(val open: BigDecimal,val high: BigDecimal,
                               val low: BigDecimal,val close: BigDecimal)
    fun decodeLabels(labels: List<String>): Values? {
        if (labels.isEmpty() || labels.size > 16) return null
        val values = mutableMapOf<Char,BigDecimal>()
        for (raw in labels) {
            val line = raw.trim().uppercase(Locale.US)
            if (line.length > 256 || line.isEmpty()) return null
            var cursor = 0
            for (m in pair.findAll(line)) {
                if (line.substring(cursor,m.range.first).isNotBlank()) return null
                val key = m.groupValues[1].first()
                val value = m.groupValues[2].toBigDecimalOrNull() ?: return null
                if (value.signum() <= 0 || values.put(key,value) != null) return null
                cursor = m.range.last + 1
            }
            if (cursor == 0 || line.substring(cursor).isNotBlank()) return null
        }
        val o = values['O'] ?: return null
        val h = values['H'] ?: return null
        val l = values['L'] ?: return null
        val c = values['C'] ?: return null
        if (values.size != 4 || h < l || o < l || o > h || c < l || c > h)
            return null
        return Values(o,h,l,c)
    }
}

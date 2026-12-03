package com.turbotrader.app

import java.util.Locale

/** Whole-window diagnostic text only; never a calibrated indicator snapshot.
 * Periods are observed rather than chosen, and repeated keys are ambiguous. */
internal data class FusionIndicatorAuditRow(val name: String,val period: Int,val value: Double)
internal data class FusionAuditChartObservation(
    val target: FusionScanTarget,val frameId: Long,val capturedAtMs: Long,
    val indicators: List<FusionIndicatorAuditRow>,
    val layout: FusionAuditLayout? = null,
    val pixels: FusionCandlePixelReport? = null,
    val windowId: Int? = null,
    val autoScaleVerified: Boolean = false
)

internal object FusionIndicatorAuditText {
    private val pattern=Regex("""^(EMA|RSI|ADX|ATR)\s*\(?\s*([0-9]+)\s*\)?\s*[:=]?\s+([0-9]+(?:\.[0-9]+)?)$""")
    fun read(lines: List<String>): List<FusionIndicatorAuditRow> {
        if (lines.size > 200 || lines.any { it.length > 512 }) return emptyList()
        return lines.mapNotNull { line ->
            val m=pattern.matchEntire(line.trim().uppercase(Locale.US)) ?: return@mapNotNull null
            val period=m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            val value=m.groupValues[3].toDoubleOrNull() ?: return@mapNotNull null
            FusionIndicatorAuditRow(m.groupValues[1],period,value)
        }.groupBy { it.name to it.period }.values.mapNotNull { group ->
            group.singleOrNull()?.takeIf {
                it.period > 0 && it.value.isFinite() &&
                    if (it.name in setOf("RSI","ADX")) it.value in 0.0..100.0 else it.value > 0
            }
        }
    }
}

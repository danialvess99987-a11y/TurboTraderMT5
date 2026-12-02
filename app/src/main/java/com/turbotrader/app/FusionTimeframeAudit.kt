package com.turbotrader.app

/** Diagnostic coverage, not indicator values or a tradable signal. A failed
 * timeframe stays explicit; no previously read frame is silently reused. */
internal class FusionTimeframeAudit(symbols: List<String>) {
    private val assets=symbols.map(FusionTvOandaPolicy::normalizedBase)
        .filter { it.isNotBlank() }.distinct()
    private val intervals=listOf("M15","M5","M1")
    private val records=linkedMapOf<FusionScanTarget,Pair<Boolean,String>>()
    fun next(symbol: String): FusionScanTarget? =
        if (symbol !in assets) null else intervals.map { FusionScanTarget(symbol,it) }
            .firstOrNull { it !in records }
    fun record(target: FusionScanTarget, ok: Boolean, reason: String): Boolean {
        if (next(target.baseSymbol) != target || reason.isBlank()) return false
        records[target]=ok to reason
        return true
    }
    fun markRemaining(symbol: String, reason: String) {
        while (true) {
            val target=next(symbol) ?: return
            if (!record(target,false,reason)) return
        }
    }
    fun allMatched(symbol: String): Boolean = symbol in assets &&
        intervals.all { records[FusionScanTarget(symbol,it)]?.first == true }
    fun summary(): String {
        val total=assets.size*intervals.size
        val matched=records.values.count { it.first }
        return "MTF ${records.size}/$total; OCR mos: $matched\n"+
            assets.joinToString(" | ") { symbol ->
                symbol+": "+intervals.joinToString("/") { tf ->
                    val r=records[FusionScanTarget(symbol,tf)]
                    tf+when(r?.first) { true -> ":+"
                        false -> ":?" ; null -> ":-" }
                }
            }
    }
}

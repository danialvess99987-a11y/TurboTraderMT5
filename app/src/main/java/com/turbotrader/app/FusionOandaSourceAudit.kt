package com.turbotrader.app

/** Search-result coverage only. ROW_FOUND is NOT chart proof or a signal.
 * A timeout means unverified, never proof that OANDA lacks an instrument. */
internal class FusionOandaSourceAudit(symbols: List<String>) {
    enum class Result { ROW_FOUND, CHART_TEXT_FOUND, CHART_TEXT_UNVERIFIED, AMBIGUOUS, NOT_ACTIONABLE, UNVERIFIED }
    private val assets = symbols.map(FusionTvOandaPolicy::normalizedBase)
        .filter { it.isNotBlank() }.distinct()
    private val records = linkedMapOf<String,Result>()
    val current: String? get() = assets.getOrNull(records.size)
    val complete get() = current == null
    fun record(expected: String, result: Result): Boolean {
        if (expected != current) return false
        records[expected] = result
        return true
    }
    fun summary(): String {
        val rows = assets.joinToString(" | ") { symbol ->
            val label = when (records[symbol]) {
                Result.ROW_FOUND -> "qator bor"
                Result.CHART_TEXT_FOUND -> "grafik OCR mos"
                Result.CHART_TEXT_UNVERIFIED -> "qator bor, grafik OCR noaniq"
                Result.AMBIGUOUS -> "noaniq"
                Result.NOT_ACTIONABLE -> "ochib bo'lmaydi"
                Result.UNVERIFIED -> "tasdiqlanmadi"
                null -> if (current == symbol) "tekshiruv" else "navbatda"
            }
            "$symbol: $label"
        }
        return "OANDA qidiruv ${records.size}/${assets.size}; qator bor: " +
            records.values.count { it in setOf(Result.ROW_FOUND,Result.CHART_TEXT_FOUND,
                Result.CHART_TEXT_UNVERIFIED) } + "; grafik OCR mos: " +
            records.values.count { it == Result.CHART_TEXT_FOUND } + "\n" + rows
    }
}

package com.turbotrader.app

/** Diagnostic text candidates only, NOT calibrated ROI evidence or a signal.
 * Requires explicit unique chart ticker/timeframe and one complete labeled row.
 * Never combines OHLC numbers across unrelated lines. */
internal object FusionChartTextProbe {
    data class Candidate(val header: FusionChartHeaderParser.Header,
                         val values: FusionOhlcInspectionParser.Values?) {
        fun summary(): String {
            val v = values ?: return "OCR: " + header.ticker + " " + header.timeframe +
                " | OHLC matni topilmadi"
            return "OCR: " + header.ticker + " " + header.timeframe +
                " | O " + v.open.toPlainString() + " H " + v.high.toPlainString() +
                " L " + v.low.toPlainString() + " C " + v.close.toPlainString() +
                " | faqat matn, sham holati noma'lum"
        }
    }
    fun read(symbol: String, lines: List<String>): Candidate? {
        if (lines.isEmpty() || lines.size > 200 || lines.any { it.length > 512 }) return null
        val header = FusionChartHeaderParser.parse(lines,symbol) ?: return null
        val rows = lines.mapNotNull { FusionOhlcInspectionParser.decodeLabels(listOf(it)) }
        return Candidate(header,rows.singleOrNull())
    }
}

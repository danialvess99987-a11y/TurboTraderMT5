package com.turbotrader.app

import java.util.Locale

/** Only explicit full ticker and timeframe in a measured chart-header region.
 * No guessing a broker from search results or a timeframe from the target.
 */
internal object FusionChartHeaderParser {
    internal data class Header(val ticker: String, val timeframe: String)
    private val ticker = Regex("""(?<![A-Z0-9._!])([A-Z][A-Z0-9._-]*:[A-Z0-9._!]+)(?![A-Z0-9._!])""")
    private val timeframe = Regex("""^(M1|M5|M15|1m|5m|15m)$""")
    private val trailing = Regex("""(?:\s+|\s*[,·•]\s*)([A-Za-z]*[0-9]+[A-Za-z]*|[DWM])$""")
    private val unsupported = Regex("""^(M[0-9]+|[0-9]+M|H[0-9]+|[0-9]+H|D[0-9]*|[0-9]+D|W[0-9]*|[0-9]+W|MN[0-9]+)$""")

    fun parse(lines: List<String>, expectedBase: String): Header? {
        val labels = lines.map { it.trim() }
        val symbols = labels.flatMap { ticker.findAll(it.uppercase(Locale.US)).map { m -> m.groupValues[1] }.toList() }.distinct()
        val expectedTicker = FusionTvOandaPolicy.requiredChartTicker(expectedBase)
        if (symbols.singleOrNull() != expectedTicker) return null
        val timeLabels = labels.mapNotNull { line ->
            when {
                timeframe.matches(line) -> line
                unsupported.matches(line.uppercase(Locale.US)) -> return null
                ticker.containsMatchIn(line.uppercase(Locale.US)) -> {
                    val suffix = trailing.find(line)?.groupValues?.get(1)
                    if (suffix != null && !timeframe.matches(suffix)) return null
                    suffix
                }
                else -> null
            }
        }.map {
            when (it) {
                "1m" -> "M1"
                "5m" -> "M5"
                "15m" -> "M15"
                else -> it
            }
        }.distinct()
        return Header(expectedTicker,timeLabels.singleOrNull() ?: return null)
    }
}

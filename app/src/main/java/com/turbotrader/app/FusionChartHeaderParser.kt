package com.turbotrader.app

import java.util.Locale

/** Only explicit full ticker and timeframe in a measured chart-header region.
 * No guessing a broker from search results or a timeframe from the target.
 */
internal object FusionChartHeaderParser {
    internal data class Header(val ticker: String, val timeframe: String)
    private val ticker = Regex("""(?<![A-Z0-9._!])([A-Z][A-Z0-9._-]*:[A-Z0-9._!]+)(?![A-Z0-9._!])""")
    private val timeframe = Regex("""^(M1|M5|M15|1M|5M|15M)$""")
    private val trailing = Regex("""(?:\s+|\s*[,·•]\s*)(M1|M5|M15|1M|5M|15M)$""")
    private val unsupported = Regex("""^(M[0-9]+|[0-9]+M|H[0-9]+|[0-9]+H|D[0-9]*|[0-9]+D|W[0-9]*|[0-9]+W|MN[0-9]+)$""")

    fun parse(lines: List<String>, expectedBase: String): Header? {
        val labels = lines.map { it.trim().uppercase(Locale.US) }
        val symbols = labels.flatMap { ticker.findAll(it).map { m -> m.groupValues[1] }.toList() }.distinct()
        val expectedTicker = FusionTvOandaPolicy.requiredChartTicker(expectedBase)
        if (symbols.singleOrNull() != expectedTicker) return null
        val timeLabels = labels.mapNotNull { line ->
            when {
                timeframe.matches(line) -> line
                unsupported.matches(line) -> return null
                ticker.containsMatchIn(line) -> trailing.find(line)?.groupValues?.get(1)
                else -> null
            }
        }.map {
            when (it) {
                "1M" -> "M1"
                "5M" -> "M5"
                "15M" -> "M15"
                else -> it
            }
        }.distinct()
        return Header(expectedTicker,timeLabels.singleOrNull() ?: return null)
    }
}

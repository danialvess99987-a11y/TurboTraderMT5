package com.turbotrader.app

import java.util.Locale

/** Resolve only unambiguous owner-provided mappings. Never infer broker suffixes.
 * Case variants of a base key and reused broker symbols are configuration conflicts.
 * Unrelated valid mappings remain usable; this is not an account or trade quota.
 */
internal object FusionBrokerMapping {
    private val chartTicker = Regex("[A-Za-z0-9._!#-]+")

    /** Existing installations retain exact same-name matching for unconfigured rows. */
    fun startMapping(aliases: Map<String, String>): Map<String, String>? {
        val symbols = FusionScreenClassifier.DEFAULT_SYMBOLS
        if (aliases.any { (base, ticker) -> base !in symbols ||
                !chartTicker.matches(ticker) || ticker.none { it.isLetterOrDigit() } }) return null
        val mapping = symbols.associateWith { aliases[it] ?: it }
        return unambiguous(mapping).takeIf { it.size == mapping.size }
    }

    fun unambiguous(input: Map<String, String>): Map<String, String> {
        val grouped = input.entries.groupBy { it.key.uppercase(Locale.US) }
        val brokerCounts = input.values.groupingBy { it }.eachCount()
        return grouped.mapNotNull { (base, entries) ->
            val value = entries.singleOrNull()?.value
            if (base.isBlank() || value.isNullOrBlank() || brokerCounts[value] != 1) null
            else base to value
        }.toMap()
    }
}

package com.turbotrader.app

import java.util.Locale

/** Resolve only unambiguous owner-provided mappings. Never infer broker suffixes.
 * Case variants of a base key and reused broker symbols are configuration conflicts.
 * Unrelated valid mappings remain usable; this is not an account or trade quota.
 */
internal object FusionBrokerMapping {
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

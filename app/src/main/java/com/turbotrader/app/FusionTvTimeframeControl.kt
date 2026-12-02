package com.turbotrader.app

import java.util.Locale

internal object FusionTvTimeframeControl {
    private val aliases = mapOf(
        "M1" to setOf("1m","M1","1 minute","1 минута"),
        "M5" to setOf("5m","M5","5 minutes","5 минут"),
        "M15" to setOf("15m","M15","15 minutes","15 минут")
    )
    fun matches(target: String, labels: List<String>): Boolean {
        val allowed = aliases[target] ?: return false
        val normalized = labels.map { it.trim() }.filter { it.isNotEmpty() }
        // Do not case-fold 1M into 1m: TradingView uses uppercase M for months.
        return normalized.isNotEmpty() && normalized.all { it in allowed }
    }

    fun isIntervalContext(labels: List<String>): Boolean =
        labels.any { it.trim().lowercase(Locale.ROOT) in
            setOf("timeframe","time frame","time interval","chart interval",
                "таймфрейм","временной интервал","интервал графика") }

    fun <T> unique(target: String, candidates: List<T>,
                   labels: (T) -> List<String>): T? =
        candidates.filter { matches(target,labels(it)) }.singleOrNull()
}

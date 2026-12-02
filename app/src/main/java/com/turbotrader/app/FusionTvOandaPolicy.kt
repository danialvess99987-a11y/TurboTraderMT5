package com.turbotrader.app

import java.util.Locale

/**
 * The user explicitly chose OANDA as the ONLY TradingView analysis source.
 * The MT5 execution broker is independent, and its exact symbol mapping
 * must be verified separately. No fallback to ICE/FOREXCOM/Vantage/etc.
 *
 * A ticker alone (e.g. "XAUUSD") is insufficient proof of source identity.
 */
internal object FusionTvOandaPolicy {
    const val REQUIRED_PROVIDER = "OANDA"

    fun normalizedBase(raw: String): String =
        raw.trim().uppercase(Locale.US)

    fun requiredChartTicker(base: String): String =
        REQUIRED_PROVIDER + ":" + normalizedBase(base)

    /** Exact source prefix. Never interpret XAUUSD or ICE:XAUUSD as OANDA. */
    fun verifiedChartTicker(base: String, chartTicker: String): Boolean =
        chartTicker.trim().uppercase(Locale.US) == requiredChartTicker(base)

    /** Captured symbol row requires both provider and instrument in SAME row. */
    fun verifiedSearchRow(base: String, provider: String, ticker: String): Boolean {
        val expected = normalizedBase(base)
        val actual = ticker.trim().uppercase(Locale.US)
        val validTicker = actual == expected || actual == REQUIRED_PROVIDER + ":" + expected
        return provider.trim().uppercase(Locale.US) == REQUIRED_PROVIDER && validTicker
    }

    fun selectUniqueRow(
        base: String,
        candidates: List<FusionTvSearchRow>,
        resultListExhausted: Boolean = false
    ): FusionTvSourceSelection {
        val matches = candidates.filter {
            it.rowKey.isNotBlank() && verifiedSearchRow(base, it.providerLabel, it.tickerLabel)
        }
        return when {
            matches.isEmpty() -> FusionTvSourceSelection(
                if (resultListExhausted) FusionTvSourceStatus.OANDA_MISSING
                else FusionTvSourceStatus.NOT_IN_VISIBLE_RESULTS,
                null,
                if (resultListExhausted) "oanda-not-found-list-exhausted"
                else "oanda-not-yet-in-visible-results"
            )
            matches.size != 1 -> FusionTvSourceSelection(
                FusionTvSourceStatus.AMBIGUOUS_ROWS, null,
                "multiple-oanda-rows-refuse-blind-tap"
            )
            matches.single().hasCompetingProviderInSameRow -> FusionTvSourceSelection(
                FusionTvSourceStatus.AMBIGUOUS_ROWS, null,
                "row-contains-multiple-sources"
            )
            !matches.single().isVisible || !matches.single().isEnabled ||
                !matches.single().isRowClickable ->
                FusionTvSourceSelection(
                    FusionTvSourceStatus.NOT_ACTIONABLE, null,
                    "oanda-row-not-visible-or-disabled"
                )
            else -> FusionTvSourceSelection(
                FusionTvSourceStatus.MATCH, matches.single(),
                "exact-oanda-provider-and-symbol-in-same-row"
            )
        }
    }
}

/** A shared semantic parent/row boundary, not concatenated page-wide OCR text. */
internal data class FusionTvSearchRow(
    val rowKey: String,
    val providerLabel: String,
    val tickerLabel: String,
    val isVisible: Boolean,
    val isEnabled: Boolean,
    val hasCompetingProviderInSameRow: Boolean = false,
    /** Strict: row itself must be clickable; its + child is NOT a chart opener. */
    val isRowClickable: Boolean = false
)

internal enum class FusionTvSourceStatus {
    MATCH, OANDA_MISSING, NOT_IN_VISIBLE_RESULTS, PROBE_FAILED,
    AMBIGUOUS_ROWS, NOT_ACTIONABLE
}

internal data class FusionTvSourceSelection(
    val status: FusionTvSourceStatus,
    val row: FusionTvSearchRow?,
    val reason: String
)

/**
 * Source proof must derive from the current opened TradingView chart
 * (or an independently verified transition from a uniquely selected row).
 * A screenshot of a result list alone is not chart-data proof.
 */
internal data class FusionTvChartSourceProof(
    val chartFullTicker: String,
    val observedAtMs: Long,
    val screenConfirmed: Boolean
) {
    fun matches(base: String, measuredAtMs: Long): Boolean =
        screenConfirmed && observedAtMs >= 0L &&
            measuredAtMs >= observedAtMs &&
            measuredAtMs - observedAtMs <= 1_500L &&
            FusionTvOandaPolicy.verifiedChartTicker(base, chartFullTicker)
}

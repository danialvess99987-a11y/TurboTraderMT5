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

    /** A fresh row must still contain exactly one explicit target ticker and
     * the OANDA label, without a recognized competing provider. */
    fun refreshedRowMatches(base: String, labels: List<String>,
                            competingProviders: Set<String>): Boolean {
        val expected = normalizedBase(base)
        if (expected.isBlank()) return false
        val normalized = labels.map { it.trim().uppercase(Locale.US) }
        val full = requiredChartTicker(expected)
        return normalized.count { it == expected || it == full } == 1 &&
            normalized.any { it == REQUIRED_PROVIDER || it == full } &&
            normalized.none { it in competingProviders ||
                (':' in it && it.substringBefore(':') != REQUIRED_PROVIDER &&
                    it.substringAfter(':') == expected) }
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
 * Immutable evidence of an actually OBSERVED TradingView chart-header source.
 * It is bound to one screenshot/Accessibility observation frame and window.
 * No general caller can create a proof by concatenating OANDA + a base ticker.
 */
internal class FusionTvChartSourceProof private constructor(
    val chartFullTicker: String,
    val rawProviderLabel: String,
    val rawSymbolLabel: String,
    val frameId: Long,
    val windowId: Int,
    val observedAtMs: Long,
    val screenConfirmed: Boolean
) {
    fun matches(base: String, expectedFrameId: Long?, measuredAtMs: Long): Boolean =
        screenConfirmed && expectedFrameId != null && frameId == expectedFrameId &&
            windowId >= 0 && observedAtMs >= 0L &&
            measuredAtMs >= observedAtMs &&
            measuredAtMs - observedAtMs <= 1_500L &&
            FusionTvOandaPolicy.verifiedChartTicker(base, chartFullTicker)

    companion object {
        /**
         * Call ONLY after both labels were read from the SAME actual chart
         * header/source-info region of a known TradingView foreground window.
         * Not a search-result row or an inferred provider preference.
         */
        fun fromObservedChartLabels(
            providerLabel: String,
            symbolLabel: String,
            frameId: Long,
            windowId: Int,
            observedAtMs: Long,
            screenConfirmed: Boolean
        ): FusionTvChartSourceProof? {
            val provider = providerLabel.trim().uppercase(Locale.US)
            val symbol = symbolLabel.trim().uppercase(Locale.US)
            if (provider != FusionTvOandaPolicy.REQUIRED_PROVIDER ||
                symbol.isEmpty() ||
                !Regex("[A-Z0-9._!]+").matches(symbol) ||
                frameId <= 0L || windowId < 0 || observedAtMs < 0L) return null
            return FusionTvChartSourceProof(
                chartFullTicker = provider + ":" + symbol,
                rawProviderLabel = providerLabel,
                rawSymbolLabel = symbolLabel,
                frameId = frameId,
                windowId = windowId,
                observedAtMs = observedAtMs,
                screenConfirmed = screenConfirmed
            )
        }
    }
}

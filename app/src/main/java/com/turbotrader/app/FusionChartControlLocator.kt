package com.turbotrader.app

import java.util.Locale

/**
 * Exact semantic lookup for chart-only scale controls. NOT an action executor.
 * A returned control still requires a verified chart, fresh window, no popup,
 * unique Accessibility node and a measured post-click screenshot.
 *
 * In particular "Auto" on an order/trading panel is NEVER a scale control.
 */
internal enum class FusionChartControlZone {
    PRICE_SCALE, CHART_CONTEXT_MENU, CHART_DRAWING_AREA, OTHER
}
internal data class FusionChartControlCandidate(
    val text: String?,
    val contentDescription: String?,
    val app: FusionApp,
    val zone: FusionChartControlZone,
    val visible: Boolean,
    val enabled: Boolean,
    val clickable: Boolean,
    /** Auto scale is a toggle; action is allowed only when OFF is proven. */
    val checkable: Boolean = false,
    val checked: Boolean? = null,
    /** Context must be gathered from the actual price-axis subtree, not guessed. */
    val contextLabels: List<String> = emptyList()
)
internal enum class FusionChartControlStatus { FOUND, MISSING, AMBIGUOUS }
internal data class FusionChartControlSelection(
    val status: FusionChartControlStatus,
    val index: Int? = null
)

internal object FusionChartControlLocator {
    private fun normalize(raw: String?): String =
        raw.orEmpty().lowercase(Locale.ROOT).trim()
            .replace(Regex("[\\s_\\-]+"), " ")

    private fun exact(action: FusionChartFitAction, c: FusionChartControlCandidate): Boolean {
        val expected = when (action) {
            FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE ->
                FusionApp.TRADING_VIEW to FusionChartControlZone.PRICE_SCALE
            FusionChartFitAction.RESET_TRADINGVIEW_PRICE_SCALE ->
                FusionApp.TRADING_VIEW to FusionChartControlZone.CHART_CONTEXT_MENU
            FusionChartFitAction.RESTORE_MT5_PRICE_SCALE ->
                FusionApp.META_TRADER_5 to FusionChartControlZone.CHART_CONTEXT_MENU
            else -> return false // Pan/zoom needs tested gestures, not arbitrary tap.
        }
        if (c.app != expected.first || c.zone != expected.second ||
            !c.visible || !c.enabled || !c.clickable) return false
        val blockedTokens = setOf(
            "buy", "sell", "order", "volume", "lot", "trade", "trading",
            "position", "deposit", "купить", "продать", "ордер", "лот",
            "объем", "объём", "торговля", "savdo"
        )
        if (c.contextLabels.any { label ->
                Regex("[\\p{L}\\p{N}]+").findAll(normalize(label))
                    .any { it.value in blockedTokens }
            }) return false
        if (action == FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE &&
            (!c.checkable || c.checked != false)) return false
        val aliases = when (action) {
            FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE ->
                setOf("auto", "auto scale", "autoscale", "авто", "автомасштаб")
            FusionChartFitAction.RESET_TRADINGVIEW_PRICE_SCALE ->
                setOf("reset price scale", "reset scale", "сбросить шкалу цен")
            FusionChartFitAction.RESTORE_MT5_PRICE_SCALE ->
                setOf("auto scale", "auto scaling", "autoscale",
                    "автомасштаб", "автомасштабирование")
            else -> emptySet()
        }
        return normalize(c.text) in aliases || normalize(c.contentDescription) in aliases
    }

    fun select(
        action: FusionChartFitAction,
        availableControls: List<FusionChartControlCandidate>
    ): FusionChartControlSelection {
        val found = availableControls.withIndex().filter { exact(action, it.value) }
        return when (found.size) {
            0 -> FusionChartControlSelection(FusionChartControlStatus.MISSING)
            1 -> FusionChartControlSelection(FusionChartControlStatus.FOUND, found.single().index)
            else -> FusionChartControlSelection(FusionChartControlStatus.AMBIGUOUS)
        }
    }
}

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

    private fun exact(action: FusionChartFitAction, c: FusionChartControlCandidate,
                      allowCheckedToggle: Boolean): Boolean {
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
        // A price-scale context must be POSITIVELY verified. A caller passing
        // only the word "Auto" cannot cause an Accessibility tap.
        if (c.contextLabels.isEmpty()) return false
        val safeContext = c.contextLabels.map(::normalize)
        if (safeContext.none { label ->
                listOf("price scale", "price axis", "scale", "шкала",
                    "масштаб", "цены", "цена", "narx shkalasi").any(label::contains)
            }) return false
        val forbidden = listOf(
            "buy", "sell", "order", "trad", "lot", "position", "deposit",
            "leverage", "margin", "account", "close", "volume", "autotrading",
            "algotrading", "купить", "продать", "ордер", "торгов", "лот",
            "объем", "объём", "счёт", "schet", "savdo"
        )
        val allLabels = safeContext + listOfNotNull(c.text, c.contentDescription).map(::normalize)
        if (allLabels.any { value -> forbidden.any(value::contains) }) return false

        // Both TV and MT5 Auto scale are toggles. A proven OFF state is
        // required; never click a control that might already be ON.
        if (action == FusionChartFitAction.ENABLE_TRADINGVIEW_AUTO_SCALE ||
            action == FusionChartFitAction.RESTORE_MT5_PRICE_SCALE) {
            if (!c.checkable || c.checked == null || (!allowCheckedToggle && c.checked)) return false
        }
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
        // A conflicting contentDescription (e.g. "AutoTrading") is never
        // overridden by harmless text "Auto".
        val labels = listOfNotNull(c.text, c.contentDescription)
            .map(::normalize).filter(String::isNotBlank)
        return labels.isNotEmpty() && labels.all { it in aliases }
    }

    fun select(
        action: FusionChartFitAction,
        availableControls: List<FusionChartControlCandidate>,
        allowCheckedToggle: Boolean = false
    ): FusionChartControlSelection {
        val found = availableControls.withIndex().filter { exact(action, it.value, allowCheckedToggle) }
        return when (found.size) {
            0 -> FusionChartControlSelection(FusionChartControlStatus.MISSING)
            1 -> FusionChartControlSelection(FusionChartControlStatus.FOUND, found.single().index)
            else -> FusionChartControlSelection(FusionChartControlStatus.AMBIGUOUS)
        }
    }
}

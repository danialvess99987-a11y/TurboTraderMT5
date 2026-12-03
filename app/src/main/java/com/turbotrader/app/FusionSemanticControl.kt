package com.turbotrader.app

import java.util.Locale

/**
 * Conservative, exact-match locator for harmless navigation controls only.
 *
 * This deliberately does NOT recognize trading side, volume, login, payment or
 * confirmation buttons. A recognized button name is not itself an authorization
 * to click: FusionNavigationBrain must first verify source app and screen.
 */
internal data class FusionControlCandidate(
    val text: String? = null,
    val contentDescription: String? = null,
    val viewId: String? = null,
    val clickable: Boolean = false,
    val enabled: Boolean = false,
    val visible: Boolean = false
)

internal object FusionSemanticControl {
    private fun normalized(text: String?): String {
        if (text == null) return ""
        return text.lowercase(Locale.ROOT)
            .replace(Regex("[\\s_\\-]+"), " ")
            .trim()
    }

    private val aliases = mapOf(
        FusionNavigationAction.OPEN_WATCHLIST to setOf(
            "watchlist", "watchlists", "список наблюдения", "kuzatuv ro‘yxati",
            "kuzatuv ro'yxati"
        ),
        FusionNavigationAction.OPEN_SYMBOL_SEARCH to setOf(
            "add symbol", "add symbols", "symbol search", "search symbols",
            "добавить символ", "поиск символа"
        ),
        FusionNavigationAction.OPEN_INDICATORS to setOf(
            "indicators", "indicator", "индикаторы", "indikatorlar"
        ),
        FusionNavigationAction.OPEN_CHART_TAB to setOf(
            "chart", "charts", "график", "grafik"
        ),
        FusionNavigationAction.OPEN_QUOTES_TAB to setOf(
            "quotes", "котировки", "kotirovkalar"
        ),
        FusionNavigationAction.OPEN_POSITIONS_TAB to setOf(
            "positions", "open positions", "позиции", "pozitsiyalar"
        ),
        FusionNavigationAction.DISMISS_TV_AD to setOf(
            "skip ad", "close ad", "skip advertisement", "close advertisement",
            "пропустить рекламу", "закрыть рекламу", "reklamani yopish"
        ),
        FusionNavigationAction.NAVIGATE_UP to setOf(
            "navigate up", "back", "назад", "orqaga"
        )
    )

    private val idAliases = mapOf(
        FusionNavigationAction.OPEN_WATCHLIST to setOf("tab watchlist", "nav watchlist"),
        FusionNavigationAction.OPEN_SYMBOL_SEARCH to setOf("add symbol", "symbol search"),
        FusionNavigationAction.OPEN_INDICATORS to setOf("indicators", "button indicators"),
        FusionNavigationAction.OPEN_CHART_TAB to setOf("tab chart", "nav chart"),
        FusionNavigationAction.OPEN_QUOTES_TAB to setOf("tab quotes", "nav quotes"),
        FusionNavigationAction.OPEN_POSITIONS_TAB to setOf("tab trade", "nav trade"),
        FusionNavigationAction.DISMISS_TV_AD to emptySet(),
        FusionNavigationAction.NAVIGATE_UP to setOf("nav back", "navigate up")
    )

    /** Match labels before querying potentially expensive Accessibility parents. */
    fun labelMatches(
        action: FusionNavigationAction,
        text: String?,
        description: String?,
        resourceId: String?
    ): Boolean = matches(action, FusionControlCandidate(
        text = text,
        contentDescription = description,
        viewId = resourceId,
        clickable = true,
        enabled = true,
        visible = true
    ))

    fun matches(action: FusionNavigationAction, candidate: FusionControlCandidate): Boolean {
        if (!candidate.clickable || !candidate.enabled || !candidate.visible) return false
        val labels = aliases.getValue(action).map(::normalized).toSet()
        val idLabels = idAliases.getValue(action).map(::normalized).toSet()
        val resourceName = candidate.viewId
            ?.substringAfter(":id/", "")
            ?.substringAfterLast('/')
        return normalized(candidate.text) in labels ||
            normalized(candidate.contentDescription) in labels ||
            (resourceName != null && normalized(resourceName) in idLabels)
    }
}

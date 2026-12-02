package com.turbotrader.app

import java.util.Locale

/** Read-only Android-independent evidence interpretation. Never an order authorizer. */
internal enum class FusionApp { TRADING_VIEW, META_TRADER_5, UNKNOWN }
internal enum class FusionScreen {
    CHART, WATCHLIST, SYMBOL_SEARCH, INDICATORS, SETTINGS,
    QUOTES, POSITIONS, HISTORY, ORDER_TICKET, AD_DIALOG, UNKNOWN
}
internal data class FusionEvidence(
    val packageName: String,
    val texts: List<String>,
    val viewIds: List<String> = emptyList(),
    val dialogWindow: Boolean = false,
    val truncated: Boolean = false
)
internal data class FusionReading(
    val app: FusionApp,
    val screen: FusionScreen,
    val confidence: Int,
    val reason: String,
    val symbol: String? = null
)
internal data class FusionState(
    val reading: FusionReading,
    val confirmed: Boolean,
    val observedAtMs: Long,
    val consecutiveMatches: Int
)

internal object FusionScreenClassifier {
    private const val TV_PACKAGE = "com.tradingview.tradingviewapp"
    private const val MT5_PACKAGE = "net.metaquotes.metatrader5"

    val DEFAULT_SYMBOLS = linkedSetOf(
        "BTCUSD", "ETHBTC", "XAUUSD", "USOIL",
        "XAGUSD", "EURUSD", "USDJPY", "GBPUSD"
    )

    private val wordRegex = Regex("[\\p{L}\\p{N}]+")
    private fun words(value: String): List<String> =
        wordRegex.findAll(value.lowercase(Locale.ROOT)).map { it.value }.toList()

    fun classify(
        evidence: FusionEvidence,
        knownSymbols: Set<String> = DEFAULT_SYMBOLS
    ): FusionReading {
        val app = when (evidence.packageName) {
            TV_PACKAGE -> FusionApp.TRADING_VIEW
            MT5_PACKAGE -> FusionApp.META_TRADER_5
            else -> FusionApp.UNKNOWN
        }
        if (app == FusionApp.UNKNOWN) {
            return FusionReading(app, FusionScreen.UNKNOWN, 0, "unrecognized-package")
        }

        // Strip the app package from view IDs. Never match "trade" in "metatrader5".
        val entries = (evidence.texts.take(200) +
            evidence.viewIds.take(200).map {
                it.substringAfter(":id/", it).substringAfterLast('/')
                    .replace('_', ' ').replace('-', ' ')
            }).map(::words)
        val allWords = entries.flatten().toSet()
        fun hasToken(vararg candidates: String) = candidates.any { it in allWords }
        fun hasPhrase(phrase: String): Boolean {
            val needle = words(phrase)
            if (needle.isEmpty()) return false
            return entries.any { entry ->
                entry.size >= needle.size &&
                    entry.windowed(needle.size).any { it == needle }
            }
        }
        fun hasAnyPhrase(vararg phrases: String) = phrases.any(::hasPhrase)

        // Extract the actual active symbol; it is part of the UI-state identity.
        // Suffixes like XAUUSDm are supported, but arbitrary words are not.
        val bases = knownSymbols.map { it.uppercase(Locale.US) }.sortedByDescending { it.length }
        val symbol = entries.flatten().firstNotNullOfOrNull { token ->
            val upper = token.uppercase(Locale.US)
            bases.firstOrNull { base ->
                upper == base ||
                    (upper.startsWith(base) &&
                        upper.length - base.length in 1..3 &&
                        upper.drop(base.length).all { it.isLetterOrDigit() })
            }
        }

        fun result(screen: FusionScreen, confidence: Int, reason: String) =
            FusionReading(
                app, screen,
                if (evidence.truncated) confidence.coerceAtMost(70) else confidence,
                reason, symbol
            )

        // "Close" alone is not sufficient evidence of an ad. Payment, order and
        // security dialogs may also show such a button.
        if (hasToken("advertisement", "sponsored", "реклама", "reklama") &&
            hasAnyPhrase("skip ad", "close ad", "skip advertisement", "пропустить рекламу")) {
            return result(FusionScreen.AD_DIALOG, 96, "explicit-ad-controls")
        }

        return if (app == FusionApp.TRADING_VIEW) {
            when {
                hasAnyPhrase("symbol search", "search symbol", "поиск символа") ||
                    (hasToken("symbol", "symbols", "ticker", "символ", "символы") &&
                        hasToken("search", "поиск", "qidiruv")) ->
                    result(FusionScreen.SYMBOL_SEARCH, 91, "symbol-search")
                hasToken("indicator", "indicators", "индикатор", "индикаторы", "indikator") &&
                    hasToken("search", "favorites", "favourites", "избранное", "qidiruv") ->
                    result(FusionScreen.INDICATORS, 90, "indicator-browser")
                hasToken("watchlist", "kuzatuv") &&
                    (hasAnyPhrase("add symbol") || hasToken("symbols", "добавить", "add")) ->
                    result(FusionScreen.WATCHLIST, 85, "watchlist")
                hasAnyPhrase("chart settings", "chart type", "chart properties", "настройки графика") ->
                    result(FusionScreen.SETTINGS, 85, "chart-settings")
                symbol != null &&
                    (hasToken("1m", "5m", "15m", "m1", "m5", "m15", "candles", "chart") ||
                        hasAnyPhrase("ut bot")) ->
                    result(FusionScreen.CHART, 83, "symbol-and-chart-context")
                else -> result(FusionScreen.UNKNOWN, 0, "insufficient-tv-evidence")
            }
        } else {
            when {
                // "New order" is present on other screens. Confirm the actual
                // execution mode AND an executable market order action.
                hasAnyPhrase("market execution", "instant execution", "исполнение по рынку") &&
                    hasAnyPhrase("sell by market", "buy by market", "sell by", "buy by") ->
                    result(FusionScreen.ORDER_TICKET, 94, "verified-order-ticket")
                // HISTORY must precede POSITIONS: both may show Balance / Profit.
                hasToken("deals", "сделки", "history", "история") &&
                    (hasToken("deals", "сделки") ||
                        hasAnyPhrase("orders history", "deposit history")) ->
                    result(FusionScreen.HISTORY, 90, "history-deals")
                hasToken("balance", "equity", "margin", "баланс", "средства") &&
                    hasToken("positions", "позиции", "торговля", "trade") ->
                    result(FusionScreen.POSITIONS, 88, "positions-summary")
                hasToken("bid", "ask") &&
                    hasToken("symbols", "quotes", "котировки", "spread") ->
                    result(FusionScreen.QUOTES, 87, "bid-ask-quotes")
                symbol != null && hasToken("m1", "m5", "m15", "h1", "chart", "график") ->
                    result(FusionScreen.CHART, 83, "mt5-symbol-and-chart")
                else -> result(FusionScreen.UNKNOWN, 0, "insufficient-mt5-evidence")
            }
        }
    }
}

/**
 * Two observations plus minimum dwell. Repeated ticks cannot confirm a different
 * symbol's screen without resetting the state.
 */
internal class FusionUiTracker(
    private val minConfirmations: Int = 2,
    private val minDwellMs: Long = 250L,
    private val maxConfirmationGapMs: Long = 2_000L
) {
    init {
        require(minConfirmations >= 2)
        require(minDwellMs >= 0)
        require(maxConfirmationGapMs > 0)
    }

    private var previous: FusionReading? = null
    private var previousAt = Long.MIN_VALUE
    private var firstAt = Long.MIN_VALUE
    private var streak = 0

    fun reset() {
        previous = null
        previousAt = Long.MIN_VALUE
        firstAt = Long.MIN_VALUE
        streak = 0
    }

    fun observe(evidence: FusionEvidence, atMs: Long): FusionState {
        val candidate = FusionScreenClassifier.classify(evidence)
        val prev = previous
        val same = prev != null &&
            candidate.app == prev.app &&
            candidate.screen == prev.screen &&
            candidate.symbol == prev.symbol &&
            candidate.screen != FusionScreen.UNKNOWN &&
            atMs >= previousAt &&
            atMs - previousAt <= maxConfirmationGapMs
        if (same) {
            streak++
        } else {
            streak = if (candidate.screen == FusionScreen.UNKNOWN) 0 else 1
            firstAt = atMs
        }
        previous = candidate
        previousAt = atMs
        val dwell = if (firstAt == Long.MIN_VALUE) 0L else atMs - firstAt
        return FusionState(
            reading = candidate,
            confirmed = streak >= minConfirmations &&
                dwell >= minDwellMs &&
                candidate.confidence >= 80,
            observedAtMs = atMs,
            consecutiveMatches = streak
        )
    }
}

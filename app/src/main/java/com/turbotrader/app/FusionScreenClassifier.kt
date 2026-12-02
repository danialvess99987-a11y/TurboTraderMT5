package com.turbotrader.app

/**
 * Android-independent screen interpretation core. UI observations are evidence,
 * never permission to send a trading order.
 *
 * No account-type checks, demo/real gates, daily quotas, or hidden trade limits.
 */
internal enum class FusionApp { TRADING_VIEW, META_TRADER_5, UNKNOWN }

internal enum class FusionScreen {
    CHART, WATCHLIST, SYMBOL_SEARCH, INDICATORS, SETTINGS,
    QUOTES, POSITIONS, HISTORY, ORDER_TICKET, AD_DIALOG, UNKNOWN
}

internal data class FusionEvidence(
    val packageName: String,
    val texts: List<String>,
    val viewIds: List<String> = emptyList(),
    val dialogWindow: Boolean = false
)

internal data class FusionReading(
    val app: FusionApp,
    val screen: FusionScreen,
    val confidence: Int,
    val reason: String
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

    fun classify(evidence: FusionEvidence): FusionReading {
        val app = when (evidence.packageName) {
            TV_PACKAGE -> FusionApp.TRADING_VIEW
            MT5_PACKAGE -> FusionApp.META_TRADER_5
            else -> FusionApp.UNKNOWN
        }
        if (app == FusionApp.UNKNOWN) {
            return FusionReading(app, FusionScreen.UNKNOWN, 0, "unrecognized-package")
        }

        // Texts from accessibility nodes are not trusted as instructions.
        val text = evidence.texts.take(200).joinToString(" ").lowercase()
        val ids = evidence.viewIds.take(200).joinToString(" ").lowercase()
        fun has(vararg words: String) = words.any { text.contains(it) || ids.contains(it) }
        fun both(a: Array<String>, b: Array<String>) =
            a.any { has(it) } && b.any { has(it) }

        // Dismissal is NOT automatic. An ad is recognized only from explicit clues;
        // generic "close" buttons also occur in trade tickets.
        if (both(arrayOf("advertisement", "sponsored", "реклама", "reklama"),
                arrayOf("skip ad", "close ad", "skip advertisement", "пропустить"))) {
            return FusionReading(app, FusionScreen.AD_DIALOG, 96, "explicit-ad-controls")
        }

        return if (app == FusionApp.TRADING_VIEW) {
            when {
                both(arrayOf("symbol", "ticker", "символ"), arrayOf("search", "поиск", "qidir")) ->
                    FusionReading(app, FusionScreen.SYMBOL_SEARCH, 91, "symbol-search")
                has("indicator", "индикатор", "indikator") && has("search", "favorites", "favourite", "избран") ->
                    FusionReading(app, FusionScreen.INDICATORS, 90, "indicator-browser")
                has("watchlist", "список наблюдения", "kuzatuv") && has("add symbol", "add", "добавить", "symbol") ->
                    FusionReading(app, FusionScreen.WATCHLIST, 85, "watchlist")
                has("chart settings", "chart type", "chart properties", "настройки графика") ->
                    FusionReading(app, FusionScreen.SETTINGS, 85, "chart-settings")
                (has("xauusd", "btcusd", "eurusd", "us oil", "usoil", "xagusd")
                        && has("1m", "5m", "15m", "m1", "m5", "m15", "candles", "ut bot")) ->
                    FusionReading(app, FusionScreen.CHART, 81, "symbol-and-chart-context")
                else -> FusionReading(app, FusionScreen.UNKNOWN, 0, "insufficient-tv-evidence")
            }
        } else {
            when {
                has("market execution", "market buy", "market sell", "buy by market", "sell by market", "new order", "новый ордер") ->
                    FusionReading(app, FusionScreen.ORDER_TICKET, 94, "order-ticket")
                has("balance", "equity", "margin", "баланс", "средства") &&
                    has("profit", "positions", "позиции", "торговля", "trade") ->
                    FusionReading(app, FusionScreen.POSITIONS, 89, "positions-summary")
                has("deals", "orders history", "history", "история") &&
                    has("profit", "deposit", "balance", "прибыль") ->
                    FusionReading(app, FusionScreen.HISTORY, 82, "account-history")
                has("bid", "ask") && has("symbols", "quotes", "котировки", "spread") ->
                    FusionReading(app, FusionScreen.QUOTES, 87, "bid-ask-quotes")
                has("xauusd", "btcusd", "eurusd", "usoil", "gbpusd", "usdjpy") &&
                    has("m1", "m5", "m15", "h1", "chart", "график") ->
                    FusionReading(app, FusionScreen.CHART, 81, "mt5-symbol-and-chart")
                else -> FusionReading(app, FusionScreen.UNKNOWN, 0, "insufficient-mt5-evidence")
            }
        }
    }
}

/**
 * Require repeated observations of the same screen before marking it stable.
 * Stability is based on screen identity, not prices, which change continuously.
 * This prevents a transient dialog from becoming a confirmed destination.
 */
internal class FusionUiTracker(
    private val minConfirmations: Int = 2,
    private val maxConfirmationGapMs: Long = 2_000L
) {
    init {
        require(minConfirmations >= 2)
        require(maxConfirmationGapMs > 0)
    }

    private var previous: FusionReading? = null
    private var previousAt = Long.MIN_VALUE
    private var streak = 0

    fun observe(evidence: FusionEvidence, atMs: Long): FusionState {
        val candidate = FusionScreenClassifier.classify(evidence)
        val prev = previous
        val same = prev != null &&
                candidate.app == prev.app &&
                candidate.screen == prev.screen &&
                candidate.screen != FusionScreen.UNKNOWN &&
                atMs >= previousAt &&
                (previousAt == Long.MIN_VALUE || atMs - previousAt <= maxConfirmationGapMs)
        streak = if (same) streak + 1 else if (candidate.screen == FusionScreen.UNKNOWN) 0 else 1
        previous = candidate
        previousAt = atMs
        return FusionState(
            reading = candidate,
            confirmed = streak >= minConfirmations && candidate.confidence >= 80,
            observedAtMs = atMs,
            consecutiveMatches = streak
        )
    }
}

package com.turbotrader.app

import java.util.Locale

/** Observations are UI evidence, never authorization to submit a trade. */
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
    val consecutiveMatches: Int,
    /** Timestamp of the FIRST matching observation, for post-tap verification. */
    val streakStartedAtMs: Long = observedAtMs,
    /** Unique observation/screenshot ID; null means source cannot be correlated. */
    val frameId: Long? = null
)

internal object FusionScreenClassifier {
    private const val TV_PACKAGE = "com.tradingview.tradingviewapp"
    private const val MT5_PACKAGE = "net.metaquotes.metatrader5"

    /** Existing eight are user project defaults, NOT licensing/volume restrictions. */
    val DEFAULT_SYMBOLS = linkedSetOf(
        "BTCUSD", "ETHBTC", "XAUUSD", "USOIL",
        "XAGUSD", "EURUSD", "USDJPY", "GBPUSD"
    )
    private val wordRegex = Regex("[\\p{L}\\p{N}]+")
    private fun tokens(value: String): List<String> =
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
        if (app == FusionApp.UNKNOWN)
            return FusionReading(app, FusionScreen.UNKNOWN, 0, "unrecognized-package")

        val entries = (evidence.texts.take(200) + evidence.viewIds.take(200).map {
            it.substringAfter(":id/", it).substringAfterLast('/')
                .replace('_', ' ').replace('-', ' ')
        }).map(::tokens)
        val tokenSet = entries.flatten().toSet()
        fun has(vararg choices: String) = choices.any { it in tokenSet }
        fun phrase(value: String): Boolean {
            val t = tokens(value)
            return t.isNotEmpty() && entries.any { e ->
                e.size >= t.size && e.windowed(t.size).any { it == t }
            }
        }
        fun anyPhrase(vararg p: String) = p.any(::phrase)

        // Exact symbols or well-known broker suffixes only. BTCUSDT must NOT
        // become BTCUSD, and a multi-symbol list has no verified active symbol.
        val normalizedBases = knownSymbols.map { it.uppercase(Locale.US) }
        val seen = linkedSetOf<String>()
        for (token in entries.flatten()) {
            val candidate = token.uppercase(Locale.US)
            for (base in normalizedBases) {
                val tail = candidate.removePrefix(base)
                if (candidate == base || (app == FusionApp.META_TRADER_5 &&
                    candidate.startsWith(base) &&
                    tail.lowercase(Locale.US) in setOf("m", "c", "pro", "ecn", "micro"))) {
                    seen.add(base)
                }
            }
        }
        val symbol = seen.singleOrNull()
        fun result(screen: FusionScreen, score: Int, why: String) = FusionReading(
            app, screen, if (evidence.truncated) score.coerceAtMost(70) else score,
            why, symbol
        )

        val adLabels = setOf("advertisement", "sponsored", "реклама", "reklama")
        val explicitAdLabel = evidence.texts.take(200).any { tokens(it).singleOrNull() in adLabels }
        if (explicitAdLabel &&
            anyPhrase("skip ad", "close ad", "skip advertisement", "close advertisement",
                "пропустить рекламу", "закрыть рекламу", "reklamani yopish")) {
            return result(FusionScreen.AD_DIALOG, 96, "explicit-ad-controls")
        }

        if (app == FusionApp.META_TRADER_5) {
            val marketMode = anyPhrase("market execution", "instant execution",
                "исполнение по рынку", "рыночное исполнение")
            val marketSide = anyPhrase("buy by market", "sell by market",
                "покупка по рынку", "продажа по рынку")
            val sensitive = anyPhrase("buy limit", "sell limit", "buy stop", "sell stop",
                "close position", "modify position", "modify order", "close order",
                "закрыть позицию", "изменить позицию", "отложенный ордер",
                "купить по рынку", "продать по рынку")
            if (sensitive || (marketMode && marketSide))
                return result(FusionScreen.ORDER_TICKET, 96, "sensitive-trading-ticket")
            if (marketMode || has("sl", "tp") && anyPhrase("new order", "новый ордер"))
                return result(FusionScreen.UNKNOWN, 0, "unverified-order-modal")
        }
        // A dialog that is not positively identified is never a chart.
        if (evidence.dialogWindow)
            return result(FusionScreen.UNKNOWN, 0, "unrecognized-modal")

        return if (app == FusionApp.TRADING_VIEW) {
            // TradingView Android symbol-search UI can show only the category
            // tabs All / Stocks / Funds / Futures and broker-labeled results.
            // The words "Symbol search" may be absent from Accessibility.
            val searchTabCount = listOf("all", "stocks", "funds", "futures")
                .count { it in tokenSet }
            val brokerResultEvidence = has(
                "oanda", "ice", "forexcom", "vantage", "fxcm", "bybit", "okx"
            )
            val emptySearch = anyPhrase("no symbols found", "no results found", "символы не найдены")
            when {
                searchTabCount >= 3 && (brokerResultEvidence || emptySearch) ->
                    result(FusionScreen.SYMBOL_SEARCH, 91, "tv-search-tabs-and-result-state")
                has("watchlist", "watchlists", "kuzatuv") &&
                    (anyPhrase("add symbol", "add symbols", "добавить символ") ||
                        has("добавить", "symbols")) ->
                    result(FusionScreen.WATCHLIST, 91, "watchlist-with-add-control")
                anyPhrase("symbol search", "search symbol", "search symbols", "поиск символа") ->
                    result(FusionScreen.SYMBOL_SEARCH, 92, "explicit-symbol-search")
                has("indicator", "indicators", "индикатор", "индикаторы", "indikator") &&
                    has("favorites", "favourites", "избранное", "my", "scripts") ->
                    result(FusionScreen.INDICATORS, 91, "indicator-library")
                anyPhrase("chart settings", "chart properties", "настройки графика") ->
                    result(FusionScreen.SETTINGS, 89, "chart-settings")
                symbol != null &&
                    (has("1m", "5m", "15m", "1h", "4h", "1d",
                        "m1", "m5", "m15", "h1", "h4", "d1", "candles", "chart") ||
                        anyPhrase("ut bot")) ->
                    result(FusionScreen.CHART, 84, "chart-symbol-and-timeframe")
                has("chart") && has("watchlist") &&
                    has("1m", "5m", "15m", "1h", "4h", "1d", "1w") ->
                    result(FusionScreen.CHART, 83, "tv-chart-tab-and-interval")
                else -> result(FusionScreen.UNKNOWN, 0, "insufficient-tv-evidence")
            }
        } else {
            when {
                has("deals", "сделки", "history", "история") &&
                    (has("deals", "сделки") ||
                        anyPhrase("orders history", "deposit history")) ->
                    result(FusionScreen.HISTORY, 90, "history-deals")
                has("balance", "equity", "margin", "баланс", "средства") &&
                    has("positions", "позиции", "торговля", "trade") ->
                    result(FusionScreen.POSITIONS, 88, "positions-summary")
                has("bid", "ask") &&
                    has("symbols", "quotes", "котировки", "spread") ->
                    result(FusionScreen.QUOTES, 87, "bid-ask-quotes")
                symbol != null &&
                    has("m1", "m5", "m15", "m30", "h1", "h4", "d1", "chart", "график") ->
                    result(FusionScreen.CHART, 83, "mt5-symbol-chart")
                else -> result(FusionScreen.UNKNOWN, 0, "insufficient-mt5-evidence")
            }
        }
    }
}

/** Same screen, same symbol, and enough dwell are required for confirmation. */
internal class FusionUiTracker(
    /** User-approved configured symbols, not a hard-coded licensing whitelist. */
    private val knownSymbols: Set<String> = FusionScreenClassifier.DEFAULT_SYMBOLS,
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

    /** Supply frameId ONLY when evidence was read from that exact screenshot. */
    fun observe(evidence: FusionEvidence, atMs: Long, frameId: Long? = null): FusionState {
        val current = FusionScreenClassifier.classify(evidence, knownSymbols)
        val last = previous
        val same = last != null && current.app == last.app &&
            current.screen == last.screen && current.symbol == last.symbol &&
            current.screen != FusionScreen.UNKNOWN && current.confidence >= 80 &&
            atMs >= previousAt && atMs - previousAt <= maxConfirmationGapMs
        if (same) streak++ else {
            streak = if (current.screen == FusionScreen.UNKNOWN ||
                current.confidence < 80) 0 else 1
            firstAt = atMs
        }
        previous = current
        previousAt = atMs
        return FusionState(
            reading = current,
            confirmed = streak >= minConfirmations &&
                atMs - firstAt >= minDwellMs &&
                current.confidence >= 80,
            observedAtMs = atMs,
            consecutiveMatches = streak,
            streakStartedAtMs = firstAt,
            frameId = frameId
        )
    }
}

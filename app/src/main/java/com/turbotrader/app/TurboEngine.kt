package com.turbotrader.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

enum class BrainMode(val title: String) {
    AUTONOMOUS("🧠 QUANT v19 (VWAP+ST+MEM)"),
    TREND_HUNTER("⚡ TREND + SQUEEZE (Impuls)"),
    SNIPER_REVERSAL("🎯 SNIPER (Pin-Bar + Kanal)"),
    SIGNAL_ONLY("👁 FAQAT SIGNAL (Qo‘lda bosish)")
}

enum class MarketRegime(val shortLabel: String) {
    STRONG_UP("TREND ▲"),
    STRONG_DOWN("TREND ▼"),
    RANGING("FLET ↔"),
    VOLATILE_DANGER("XAVFLI ⚠"),
    WARMING("TAHLIL ⏳")
}

data class MicroBar(val startMs: Long, val open: Double, var high: Double, var low: Double, var close: Double, var ticks: Int)
data class HistPattern(val regime: MarketRegime, val rsiZ: Int, val bbZ: Int, val macdD: Int, val entry: Double, var ticks: Int = 0, var done: Boolean = false, var up: Boolean = false)
data class QuoteRawItem(val symbol: String, val bid: Double, val ask: Double, val dayLow: Double, val dayHigh: Double)
data class AssetScanResult(val symbol: String, val bid: Double, val ask: Double, val score: Int, val summary: String)

data class AssetPerformance(
    var wins: Int = 0,
    var losses: Int = 0,
    var consecutiveLosses: Int = 0,
    var netPnl: Double = 0.0,
    var cooldownUntilMs: Long = 0L
)

data class WebAssetPick(
    val baseSymbol: String,
    val mt5Symbol: String,
    val score: Int,
    val direction: String,
    val atrPct: Double,
    val rsi: Double,
    val adx: Double,
    val superTrendDir: Int,
    val aboveVwap: Boolean,
    val squeezeBreak: Int,
    val patternTag: String,
    val source: String
)

data class ExnessSignal(
    val symbol: String, val timeframe: String, val detectedLot: Double,
    val bid: Double, val ask: Double, val spread: Double,
    val ema9: Double, val ema21: Double, val ema50: Double,
    val rsi: Double, val stochK: Double, val stochD: Double,
    val bbPercent: Double, val macdHist: Double, val atr: Double,
    val supportLevel: Double, val resistanceLevel: Double,
    val historicalEdgePct: Int, val regime: MarketRegime,
    val confidence: Int, val reasoning: String,
    val tickCount: Int, val minTicksRequired: Int, val action: String,
    val adx: Double = 0.0,
    val strategyTag: String = ""
)

object MarketIntelEngine {
    // QAT'IY CHEGARA: Faqat 8 ta aktiv (0.01 lotga mos)
    val ALLOWED_BASES = linkedSetOf(
        "BTCUSD", "ETHBTC", "XAUUSD", "USOIL", "XAGUSD", "EURUSD", "USDJPY", "GBPUSD"
    )

    fun normalizeBase(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clean = raw.uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
        return ALLOWED_BASES.firstOrNull { clean.startsWith(it) } ?: ""
    }

    fun isAllowedAsset(raw: String?): Boolean = normalizeBase(raw).isNotEmpty()

    private val networkBound = AtomicBoolean(false)
    private var consecutiveFailures = 0

    val latestPicks = ConcurrentHashMap<String, WebAssetPick>()
    @Volatile var liveRecommendation = "🌐 8 aktiv Quant tahlili yuklanmoqda..."
    @Volatile var topWebBase = ""
    @Volatile var topWebSymbol = ""
    @Volatile var topWebScore = 0
    @Volatile var lastUpdateMs = 0L
    @Volatile var isNetworkOnline = true

    fun getPickFor(rawSym: String?): WebAssetPick? {
        val base = normalizeBase(rawSym)
        return if (base.isNotEmpty()) latestPicks[base] else null
    }

    fun getTopPick(excludedBases: Set<String> = emptySet()): WebAssetPick? {
        val now = System.currentTimeMillis()
        return latestPicks.values
            .filter {
                it.baseSymbol in ALLOWED_BASES &&
                    it.baseSymbol !in excludedBases &&
                    !TurboEngine.isAssetInCooldown(it.baseSymbol, now)
            }
            .maxByOrNull { it.score + TurboEngine.getMemoryBonus(it.baseSymbol) }
    }

    fun bindNetworkMonitor(context: Context) {
        if (!networkBound.compareAndSet(false, true)) return
        try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        val wasOffline = !isNetworkOnline
                        isNetworkOnline = true
                        consecutiveFailures = 0
                        if (wasOffline) {
                            TurboEngine.onNetworkReconnected()
                            Mt5AccessibilityService.instance?.onNetworkRestored()
                        }
                        forceRefreshNow()
                    }

                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                            val wasOffline = !isNetworkOnline
                            isNetworkOnline = true
                            if (wasOffline) {
                                TurboEngine.onNetworkReconnected()
                                Mt5AccessibilityService.instance?.onNetworkRestored()
                                forceRefreshNow()
                            }
                        }
                    }

                    override fun onLost(network: Network) {
                        isNetworkOnline = false
                        liveRecommendation = "🌐 Internet uzildi — qayta ulanish kutilmoqda..."
                    }
                })
            }
        } catch (_: Exception) {}
    }

    fun forceRefreshNow() = start()

    fun start() {
        liveRecommendation = "TradingView OANDA M1/M5/M15 tasdig‘i kutilmoqda"
    }
}

object TurboEngine {

    private class SymMem {
        val rawWindow = mutableListOf<Double>()
        val prices = mutableListOf<Double>()
        val bars = mutableListOf<MicroBar>()
        val patterns = mutableListOf<HistPattern>()
        var outliers = 0
        var lastQuoteBid = 0.0
        var quoteMom = 50
    }

    private val memMap = ConcurrentHashMap<String, SymMem>()
    private val perfMap = ConcurrentHashMap<String, AssetPerformance>()
    private var curSym = "EXNESS MT5"
    private var curTf = "M5"

    var brainMode = BrainMode.AUTONOMOUS
    var maxAllowedLot = 0.05
    var minConfidenceThreshold = 80
    var minTicks = 4

    @Volatile var bestAssetSummary = "🌐 8 aktiv Quant tahlili yuklanmoqda..."
    @Volatile var bestAssetSymbol = ""
    @Volatile var bestAssetScore = 0

    // O'RGANUVCHI XOTIRA: Har bir yopilgan bitimdan xulosa chiqaradi
    fun recordTradeOutcome(rawSym: String?, isWin: Boolean, pnlUsd: Double) {
        val base = MarketIntelEngine.normalizeBase(rawSym)
        if (base.isEmpty()) return
        val st = perfMap.getOrPut(base) { AssetPerformance() }
        synchronized(st) {
            st.netPnl += pnlUsd
            if (isWin) {
                st.wins++
                st.consecutiveLosses = 0
                st.cooldownUntilMs = 0L
            } else {
                st.losses++
                st.consecutiveLosses++
                // Ketma-ket 2 marta SL bersa, bu aktivga 5 daqiqalik pauza berib boshqa aktivga o'tadi
                if (st.consecutiveLosses >= 2) {
                    st.cooldownUntilMs = System.currentTimeMillis() + 300_000L
                }
            }
        }
    }

    fun isAssetInCooldown(base: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val st = perfMap[base] ?: return false
        return st.cooldownUntilMs > nowMs
    }

    fun getMemoryBonus(base: String): Int {
        val st = perfMap[base] ?: return 0
        return when {
            st.consecutiveLosses >= 2 -> -18
            st.consecutiveLosses == 1 -> -6
            st.wins >= 2 && st.wins > st.losses -> 6
            else -> 0
        }
    }

    fun getBestRecommendation(): String {
        return if (MarketIntelEngine.lastUpdateMs > 0L || !MarketIntelEngine.isNetworkOnline) {
            MarketIntelEngine.liveRecommendation
        } else {
            bestAssetSummary
        }
    }

    fun onNetworkReconnected() {
        for (m in memMap.values) {
            synchronized(m) {
                m.outliers = 0
                m.rawWindow.clear()
            }
        }
    }

    fun reset() {
        memMap[curSym]?.let {
            synchronized(it) {
                it.rawWindow.clear()
                it.prices.clear()
                it.bars.clear()
                it.outliers = 0
            }
        }
    }

    fun formatPrice(p: Double): String {
        if (p <= 0.0) return "---"
        return when {
            p >= 10000.0 && p == p.toLong().toDouble() -> String.format(Locale.US, "%.0f", p)
            p >= 100.0 -> String.format(Locale.US, "%.2f", p)
            p >= 10.0 -> String.format(Locale.US, "%.3f", p)
            p >= 1.0 -> String.format(Locale.US, "%.5f", p)
            else -> String.format(Locale.US, "%.6f", p)
        }
    }

    fun updateQuotesScan(items: List<QuoteRawItem>): List<AssetScanResult> {
        val out = mutableListOf<AssetScanResult>()
        for (it in items) {
            if (!MarketIntelEngine.isAllowedAsset(it.symbol)) continue
            if (it.bid <= 0.0 || it.ask < it.bid) continue
            val spPct = ((it.ask - it.bid) / it.bid) * 100.0
            if (spPct > 0.35) continue
            val m = memMap.getOrPut(it.symbol) { SymMem() }
            var sc = 45 + when { spPct <= 0.015 -> 35; spPct <= 0.04 -> 26; spPct <= 0.10 -> 15; else -> 5 }
            if (it.dayHigh > it.dayLow && it.dayLow > 0.0) {
                val rangePct = ((it.dayHigh - it.dayLow) / it.dayLow) * 100.0
                if (rangePct >= 0.45) sc += 14
                val pos = (it.bid - it.dayLow) / (it.dayHigh - it.dayLow)
                sc += if (pos >= 0.78 || pos <= 0.22) 12 else 6
            }
            m.quoteMom = if (m.lastQuoteBid > 0.0 && it.bid != m.lastQuoteBid) min(100, m.quoteMom + 12) else max(40, m.quoteMom - 2)
            m.lastQuoteBid = it.bid
            if (m.quoteMom >= 60) sc += 12
            val fSc = sc.coerceIn(10, 99)
            out.add(AssetScanResult(it.symbol, it.bid, it.ask, fSc, if (fSc >= 82) "Zo‘r impuls" else "Faol"))
        }
        val sorted = out.sortedByDescending { it.score }
        sorted.firstOrNull()?.let {
            bestAssetSymbol = it.symbol
            bestAssetScore = it.score
            if (MarketIntelEngine.lastUpdateMs == 0L) {
                bestAssetSummary = "${it.symbol} (${it.score}% - ${it.summary})"
            }
        }
        return sorted
    }

    fun onExnessTick(symbol: String?, timeframe: String?, lot: Double, bid: Double, ask: Double, batch: Int = 3): ExnessSignal {
        if (!symbol.isNullOrBlank()) curSym = symbol
        if (!timeframe.isNullOrBlank()) curTf = timeframe
        val m = memMap.getOrPut(curSym) { SymMem() }
        val cBid = if (bid > 0.0) bid else ask
        val cAsk = if (ask > 0.0) ask else bid
        val rawMid = (cBid + cAsk) / 2.0
        val spread = max(0.0, cAsk - cBid)
        val nowMs = System.currentTimeMillis()

        val baseSym = MarketIntelEngine.normalizeBase(curSym)
        if (baseSym.isEmpty()) {
            return ExnessSignal(
                curSym, curTf, lot, cBid, cAsk, spread, rawMid, rawMid, rawMid,
                50.0, 50.0, 50.0, 0.5, 0.0, 0.0, rawMid, rawMid, 50,
                MarketRegime.RANGING, 0,
                "$curSym 8-aktiv ro‘yxatida yo‘q (savdo cheklangan)",
                0, minTicks, "NOT_ALLOWED"
            )
        }

        synchronized(m) {
            if (m.prices.size >= 3) {
                val prev = m.prices.last()
                if (abs(rawMid - prev) / prev > 0.025) {
                    if (++m.outliers < 2) {
                        Mt5AccessibilityService.latestSignal?.takeIf { it.symbol == curSym }?.let { return it }
                    } else {
                        m.rawWindow.clear(); m.prices.clear(); m.bars.clear(); m.outliers = 0
                    }
                } else {
                    m.outliers = 0
                }
            }

            m.rawWindow.add(rawMid)
            if (m.rawWindow.size > 3) m.rawWindow.removeAt(0)
            val mid = if (m.rawWindow.size == 3) m.rawWindow.sorted()[1] else rawMid

            val barDurationMs = when (curTf) { "M1" -> 8_000L; "M5" -> 10_000L; else -> 15_000L }
            if (m.prices.isEmpty() || m.prices.last() != mid) {
                m.prices.add(mid)
                if (m.prices.size > 500) m.prices.removeAt(0)

                for (p in m.patterns) {
                    if (!p.done && ++p.ticks >= 10) {
                        p.done = true
                        p.up = mid > p.entry
                    }
                }

                val lastBar = m.bars.lastOrNull()
                if (lastBar == null || nowMs - lastBar.startMs >= barDurationMs) {
                    m.bars.add(MicroBar(nowMs, mid, mid, mid, mid, 1))
                    if (m.bars.size > 150) m.bars.removeAt(0)
                } else {
                    lastBar.high = max(lastBar.high, mid)
                    lastBar.low = min(lastBar.low, mid)
                    lastBar.close = mid
                    lastBar.ticks++
                }
            }

            val cnt = m.prices.size
            if (cnt < minTicks) {
                return ExnessSignal(
                    curSym, curTf, lot, cBid, cAsk, spread, mid, mid, mid,
                    50.0, 50.0, 50.0, 0.5, 0.0, 0.0, mid, mid, 50,
                    MarketRegime.WARMING, 0, "$curSym tahlil qilinmoqda ($cnt/$minTicks)...",
                    cnt, minTicks, "WARMING"
                )
            }

            val barCloses = if (m.bars.size >= 6) m.bars.map { it.close } else m.prices
            val ema5 = calcEma(m.prices, min(5, cnt))
            val ema9 = calcEma(m.prices, min(9, cnt))
            val ema21 = calcEma(m.prices, min(21, cnt))
            val ema50 = calcEma(m.prices, min(55, cnt))

            val rsiSeries = if (barCloses.size >= 8) barCloses else m.prices
            val rsi = calcRsi(rsiSeries, min(14, rsiSeries.size - 1))
            val prevRsi = calcRsi(rsiSeries.dropLast(1), min(14, max(2, rsiSeries.size - 2)))

            val (stK, stD) = calcStoch(m.bars, m.prices, 12)
            val (bbPct, bbBw) = calcBb(m.prices, min(24, cnt))
            val (macd, prevMacd) = calcMacd(m.prices)
            val atr = calcAtr(m.bars, 12)

            val look = m.prices.takeLast(min(70, cnt))
            val sup = look.minOrNull() ?: mid
            val res = look.maxOrNull() ?: mid

            if (lot > 0.0 && lot * batch > maxAllowedLot + 0.0001) {
                return ExnessSignal(
                    curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50,
                    rsi, stK, stD, bbPct, macd, atr, sup, res, 50,
                    MarketRegime.VOLATILE_DANGER, 0,
                    "XAVF: ${batch}x${lot} = ${String.format(Locale.US, "%.2f", lot * batch)} lot limitdan ($maxAllowedLot) katta!",
                    cnt, minTicks, "LOT_BLOCKED"
                )
            }

            val recentRange = (m.prices.takeLast(min(15, cnt)).maxOrNull() ?: mid) - (m.prices.takeLast(min(15, cnt)).minOrNull() ?: mid)
            val effectiveMove = max(atr, recentRange)
            if (spread > 0.0 && m.bars.size >= 4 && effectiveMove < spread * 0.75) {
                return ExnessSignal(
                    curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50,
                    rsi, stK, stD, bbPct, macd, atr, sup, res, 50,
                    MarketRegime.RANGING, 20,
                    "Tinch bozor: harakat spreddan kichik, kutilmoqda...",
                    cnt, minTicks, "SPREAD_HIGH"
                )
            }

            val gap = abs(ema9 - ema21)
            val thr = if (atr > 0.0) atr * 0.25 else mid * 0.00009
            val reg = when {
                ema9 > ema21 && ema21 >= ema50 && gap >= thr -> MarketRegime.STRONG_UP
                ema9 < ema21 && ema21 <= ema50 && gap >= thr -> MarketRegime.STRONG_DOWN
                bbBw < 0.0010 || gap < thr -> MarketRegime.RANGING
                ema9 > ema21 -> MarketRegime.STRONG_UP
                else -> MarketRegime.STRONG_DOWN
            }

            val rZ = if (rsi < 35.0) 0 else if (rsi > 65.0) 2 else 1
            val bZ = if (bbPct < 0.25) 0 else if (bbPct > 0.75) 2 else 1
            val mD = if (macd >= 0.0) 1 else -1
            if (m.patterns.isEmpty() || m.patterns.last().ticks >= 4) {
                m.patterns.add(HistPattern(reg, rZ, bZ, mD, mid))
                if (m.patterns.size > 160) m.patterns.removeAt(0)
            }
            val matched = m.patterns.filter { it.done && it.regime == reg && it.macdD == mD && (it.rsiZ == rZ || it.bbZ == bZ) }
            val upProb = if (matched.size >= 3) ((matched.count { it.up }.toDouble() / matched.size) * 100.0).toInt() else 55
            val dnProb = if (matched.size >= 3) 100 - upProb else 55

            val flowN = min(10, cnt - 1)
            var upMoves = 0; var dnMoves = 0
            for (i in cnt - flowN until cnt) {
                if (m.prices[i] > m.prices[i - 1]) upMoves++
                else if (m.prices[i] < m.prices[i - 1]) dnMoves++
            }
            val totalMoves = max(1, upMoves + dnMoves)
            val buyFlowPct = (upMoves * 100) / totalMoves
            val sellFlowPct = (dnMoves * 100) / totalMoves

            val lastDelta = m.prices[cnt - 1] - m.prices[cnt - 2]
            val prevDelta = m.prices[cnt - 2] - m.prices[cnt - 3]
            val turnUp = lastDelta > 0.0 && prevDelta <= 0.0
            val turnDn = lastDelta < 0.0 && prevDelta >= 0.0

            val webPick = MarketIntelEngine.getPickFor(curSym)
            val m5Adx = webPick?.adx ?: 0.0

            var bSc = 0; var sSc = 0
            val bWhy = mutableListOf<String>(); val sWhy = mutableListOf<String>()

            // 1. EMA 5/9/21/50 Ribbon (24 ball)
            if (ema5 > ema9 && ema9 >= ema21) {
                bSc += if (ema21 >= ema50 && mid >= ema5) 24 else 18
                bWhy.add("EMA▲")
            } else if (ema5 < ema9 && ema9 <= ema21) {
                sSc += if (ema21 <= ema50 && mid <= ema5) 24 else 18
                sWhy.add("EMA▼")
            }

            // 2. MACD Impuls (16 ball)
            if (macd > 0.0 && macd >= prevMacd * 0.90) { bSc += 16; bWhy.add("MACD+") }
            else if (macd < 0.0 && macd <= prevMacd * 0.90) { sSc += 16; sWhy.add("MACD-") }

            // 3. Buyurtma Oqimi bosimi (16 ball)
            if (buyFlowPct >= 58) { bSc += 16; bWhy.add("Oqim:$buyFlowPct%") }
            else if (sellFlowPct >= 58) { sSc += 16; sWhy.add("Oqim:$sellFlowPct%") }

            // 4. Institusional M5 Uyg'unlik: VWAP + SuperTrend + ADX + Squeeze (34 ballgacha)
            var stratTag = ""
            if (webPick != null) {
                if (webPick.superTrendDir > 0 && webPick.aboveVwap) {
                    bSc += 18; bWhy.add("VWAP+ST▲")
                    if (webPick.adx >= 22.0) { bSc += 10; bWhy.add("ADX${webPick.adx.toInt()}") }
                    stratTag = "VWAP▲"
                } else if (webPick.superTrendDir < 0 && !webPick.aboveVwap) {
                    sSc += 18; sWhy.add("VWAP+ST▼")
                    if (webPick.adx >= 22.0) { sSc += 10; sWhy.add("ADX${webPick.adx.toInt()}") }
                    stratTag = "VWAP▼"
                } else if (webPick.superTrendDir > 0) {
                    bSc += 8; stratTag = "ST▲"
                } else {
                    sSc += 8; stratTag = "ST▼"
                }

                if (webPick.squeezeBreak == 1 && buyFlowPct >= 52) { bSc += 12; bWhy.add("SQZ▲"); stratTag = "SQZ▲" }
                if (webPick.squeezeBreak == -1 && sellFlowPct >= 52) { sSc += 12; sWhy.add("SQZ▼"); stratTag = "SQZ▼" }

                if (webPick.patternTag.isNotEmpty()) {
                    if (webPick.direction.startsWith("BUY")) { bSc += 6; bWhy.add(webPick.patternTag) }
                    else if (webPick.direction.startsWith("SELL")) { sSc += 6; sWhy.add(webPick.patternTag) }
                }
            }

            // 5. Anti-Chasing + Tasdiqlangan Sniper Qaytish
            val overboughtReversal = rsi >= 78.0 && bbPct >= 0.88 && (turnDn || stK < stD)
            val oversoldReversal = rsi <= 22.0 && bbPct <= 0.12 && (turnUp || stK > stD)
            val chasingTop = bbPct >= 0.94 && rsi >= 76.0 && (webPick?.squeezeBreak ?: 0) != 1
            val chasingBot = bbPct <= 0.06 && rsi <= 24.0 && (webPick?.squeezeBreak ?: 0) != -1

            when {
                oversoldReversal -> {
                    bSc += 34; sSc = (sSc - 24).coerceAtLeast(0)
                    bWhy.add("SNIPER-PAST"); stratTag = "SNIPER▲"
                }
                overboughtReversal -> {
                    sSc += 34; bSc = (bSc - 24).coerceAtLeast(0)
                    sWhy.add("SNIPER-TEPA"); stratTag = "SNIPER▼"
                }
                else -> {
                    if (rsi in 47.0..73.0 && rsi >= prevRsi - 0.5) { bSc += 12; bWhy.add("RSI${rsi.toInt()}") }
                    else if (rsi in 27.0..53.0 && rsi <= prevRsi + 0.5) { sSc += 12; sWhy.add("RSI${rsi.toInt()}") }

                    if (stK > stD && stK < 82.0) { bSc += 8; bWhy.add("ST▲") }
                    else if (stK < stD && stK > 18.0) { sSc += 8; sWhy.add("ST▼") }
                }
            }

            if (chasingTop) bSc -= 16
            if (chasingBot) sSc -= 16

            // 6. Tarixiy naqsh + O'rganuvchi xotira bonusi
            if (upProb >= 66) { bSc += 10; bWhy.add("Tarix:$upProb%") }
            if (dnProb >= 66) { sSc += 10; sWhy.add("Tarix:$dnProb%") }

            val memBonus = getMemoryBonus(baseSym)
            if (bSc >= sSc) bSc += memBonus else sSc += memBonus

            bSc = bSc.coerceIn(0, 100)
            sSc = sSc.coerceIn(0, 100)

            val m5St = webPick?.superTrendDir ?: 0
            val allowBuy = m5St >= 0 || oversoldReversal || bSc >= 90
            val allowSell = m5St <= 0 || overboughtReversal || sSc >= 90

            val act = when (brainMode) {
                BrainMode.SNIPER_REVERSAL -> when {
                    oversoldReversal || (allowBuy && bSc >= minConfidenceThreshold && bSc >= sSc + 15) -> "BUY"
                    overboughtReversal || (allowSell && sSc >= minConfidenceThreshold && sSc >= bSc + 15) -> "SELL"
                    else -> "WAIT"
                }
                BrainMode.TREND_HUNTER -> when {
                    allowBuy && bSc >= minConfidenceThreshold && bSc >= sSc + 15 && ema9 > ema21 -> "BUY"
                    allowSell && sSc >= minConfidenceThreshold && sSc >= bSc + 15 && ema9 < ema21 -> "SELL"
                    else -> "WAIT"
                }
                else -> when {
                    allowBuy && bSc >= minConfidenceThreshold && bSc >= sSc + 12 -> "BUY"
                    allowSell && sSc >= minConfidenceThreshold && sSc >= bSc + 12 -> "SELL"
                    else -> "WAIT"
                }
            }

            val topSc = max(bSc, sSc)
            val edge = if (bSc >= sSc) upProb else dnProb
            if (MarketIntelEngine.lastUpdateMs == 0L && (topSc > bestAssetScore || bestAssetSymbol == curSym)) {
                bestAssetSymbol = curSym
                bestAssetScore = max(topSc, 65)
                bestAssetSummary = "$curSym ($bestAssetScore% - ${reg.shortLabel})"
            }

            val why = when {
                act == "BUY" -> "BUY X$batch ($topSc%): ${bWhy.take(4).joinToString("+")}"
                act == "SELL" -> "SELL X$batch ($topSc%): ${sWhy.take(4).joinToString("+")}"
                bSc >= sSc -> "Kuzatuv ▲ ($bSc%/$minConfidenceThreshold%): ${bWhy.take(3).joinToString("+")}"
                else -> "Kuzatuv ▼ ($sSc%/$minConfidenceThreshold%): ${sWhy.take(3).joinToString("+")}"
            }
            return ExnessSignal(
                curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50,
                rsi, stK, stD, bbPct, macd, atr, sup, res, edge, reg, topSc, why, cnt, minTicks, act,
                adx = m5Adx, strategyTag = stratTag
            )
        }
    }

    private fun calcEma(p: List<Double>, per: Int): Double {
        if (p.isEmpty()) return 0.0
        val n = max(1, min(per, p.size))
        val k = 2.0 / (n + 1)
        var e = p.take(n).average()
        for (i in n until p.size) e = p[i] * k + e * (1 - k)
        return e
    }

    private fun calcRsi(p: List<Double>, per: Int): Double {
        if (p.size < 3) return 50.0
        val n = max(2, min(per, p.size - 1))
        var g = 0.0; var l = 0.0
        for (i in p.size - n until p.size) {
            val d = p[i] - p[i - 1]
            if (d > 0) g += d else l += abs(d)
        }
        return if (l == 0.0) (if (g > 0.0) 95.0 else 50.0) else 100.0 - (100.0 / (1.0 + (g / n) / (l / n)))
    }

    private fun calcStoch(bars: List<MicroBar>, fb: List<Double>, per: Int): Pair<Double, Double> {
        val ks = mutableListOf<Double>()
        if (bars.size >= 4) {
            val w = min(per, bars.size)
            for (end in max(2, bars.size - 3) until bars.size) {
                val sl = bars.subList(max(0, end - w + 1), end + 1)
                val hi = sl.maxOf { it.high }; val lo = sl.minOf { it.low }
                ks.add(if (hi > lo) ((sl.last().close - lo) / (hi - lo)) * 100.0 else 50.0)
            }
        } else {
            val sl = fb.takeLast(min(per, fb.size))
            val hi = sl.maxOrNull() ?: 0.0; val lo = sl.minOrNull() ?: 0.0
            ks.add(if (hi > lo) (((sl.lastOrNull() ?: 0.0) - lo) / (hi - lo)) * 100.0 else 50.0)
        }
        return Pair(ks.last(), ks.average())
    }

    private fun calcBb(p: List<Double>, per: Int): Pair<Double, Double> {
        val sl = p.takeLast(max(2, per))
        val mean = sl.average()
        val sd = sqrt(sl.sumOf { (it - mean) * (it - mean) } / sl.size)
        val up = mean + 2.0 * sd; val lo = mean - 2.0 * sd
        val pct = if (up > lo) ((sl.last() - lo) / (up - lo)).coerceIn(0.0, 1.0) else 0.5
        return Pair(pct, if (mean > 0.0) (up - lo) / mean else 0.0)
    }

    private fun calcMacd(p: List<Double>): Pair<Double, Double> {
        if (p.size < 6) return Pair(0.0, 0.0)
        val ser = (max(4, p.size - 14)..p.size).map { i ->
            val sub = p.subList(0, i)
            calcEma(sub, min(12, sub.size)) - calcEma(sub, min(26, sub.size))
        }
        val cur = ser.last() - calcEma(ser, min(9, ser.size))
        val prv = if (ser.size >= 2) ser[ser.size - 2] - calcEma(ser.dropLast(1), min(9, ser.size - 1)) else cur
        return Pair(cur, prv)
    }

    private fun calcAtr(bars: List<MicroBar>, per: Int): Double {
        if (bars.size < 2) return 0.0
        var sum = 0.0; var cnt = 0
        for (i in max(1, bars.size - per) until bars.size) {
            val c = bars[i]; val pc = bars[i - 1].close
            sum += max(c.high - c.low, max(abs(c.high - pc), abs(c.low - pc)))
            cnt++
        }
        return if (cnt > 0) sum / cnt else 0.0
    }
}

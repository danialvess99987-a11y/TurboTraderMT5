package com.turbotrader.app

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.*

enum class BrainMode(val title: String) {
    AUTONOMOUS("🧠 ONGLI AVTO (Quant v16)"),
    TREND_HUNTER("⚡ TREND HUNTER (Impuls)"),
    SNIPER_REVERSAL("🎯 SNIPER (Ekstremum qaytish)"),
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
data class WebAssetPick(val baseSymbol: String, val mt5Symbol: String, val score: Int, val direction: String, val atrPct: Double, val rsi: Double, val source: String)

data class ExnessSignal(
    val symbol: String, val timeframe: String, val detectedLot: Double,
    val bid: Double, val ask: Double, val spread: Double,
    val ema9: Double, val ema21: Double, val ema50: Double,
    val rsi: Double, val stochK: Double, val stochD: Double,
    val bbPercent: Double, val macdHist: Double, val atr: Double,
    val supportLevel: Double, val resistanceLevel: Double,
    val historicalEdgePct: Int, val regime: MarketRegime,
    val confidence: Int, val reasoning: String,
    val tickCount: Int, val minTicksRequired: Int, val action: String
)

object MarketIntelEngine {
    // QAT'IY CHEGARA: Faqat 9 ta ruxsat etilgan aktiv!
    val ALLOWED_BASES = linkedSetOf(
        "BTCUSD", "ETHUSD", "ETHBTC", "XAUUSD", "USOIL", "XAGUSD", "EURUSD", "USDJPY", "GBPUSD"
    )

    fun normalizeBase(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clean = raw.uppercase(Locale.US).replace(Regex("[^A-Z0-9]"), "")
        return ALLOWED_BASES.firstOrNull { clean.startsWith(it) } ?: ""
    }

    fun isAllowedAsset(raw: String?): Boolean = normalizeBase(raw).isNotEmpty()
    fun toMt5Symbol(base: String): String = "${base}m"

    private val started = AtomicBoolean(false)
    private var job: Job? = null

    val latestPicks = ConcurrentHashMap<String, WebAssetPick>()
    @Volatile var liveRecommendation = "🌐 9 aktiv bozor tahlili yuklanmoqda..."
    @Volatile var topWebBase = ""
    @Volatile var topWebSymbol = ""
    @Volatile var topWebScore = 0
    @Volatile var lastUpdateMs = 0L

    // Kripto (24/7 ochiq) — Binance 5m shamchalar
    private val binancePairs = listOf(
        Triple("BTCUSDT", "BTCUSD", "BTCUSDm"),
        Triple("ETHUSDT", "ETHUSD", "ETHUSDm"),
        Triple("ETHBTC", "ETHBTC", "ETHBTCm")
    )

    // Oltin, Neft, Kumush va Forex (bozor ochiqligini timestamp bilan tekshiradi) — Yahoo Finance 5m
    private val yahooPairs = listOf(
        Triple("GC=F", "XAUUSD", "XAUUSDm"),
        Triple("CL=F", "USOIL", "USOILm"),
        Triple("SI=F", "XAGUSD", "XAGUSDm"),
        Triple("EURUSD=X", "EURUSD", "EURUSDm"),
        Triple("USDJPY=X", "USDJPY", "USDJPYm"),
        Triple("GBPUSD=X", "GBPUSD", "GBPUSDm")
    )

    fun getPickFor(rawSym: String?): WebAssetPick? {
        val base = normalizeBase(rawSym)
        return if (base.isNotEmpty()) latestPicks[base] else null
    }

    fun getTopPick(excludedBases: Set<String> = emptySet()): WebAssetPick? {
        return latestPicks.values
            .filter { it.baseSymbol in ALLOWED_BASES && it.baseSymbol !in excludedBases }
            .maxByOrNull { it.score }
    }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        job = CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                try {
                    refreshLiveMarket()
                } catch (_: SecurityException) {
                    liveRecommendation = "🌐 AndroidManifest da INTERNET ruxsati yo‘q!"
                } catch (_: Exception) {
                    if (lastUpdateMs == 0L) liveRecommendation = "🌐 Internet aloqasi kutilmoqda..."
                }
                delay(30_000L)
            }
        }
    }

    private suspend fun refreshLiveMarket() = coroutineScope {
        val binanceDeferred = binancePairs.map { (bSym, base, mt5Sym) ->
            async(Dispatchers.IO) { fetchBinance5m(bSym, base, mt5Sym) }
        }
        val yahooDeferred = yahooPairs.map { (ySym, base, mt5Sym) ->
            async(Dispatchers.IO) { fetchYahoo5m(ySym, base, mt5Sym) }
        }

        val fresh = mutableMapOf<String, WebAssetPick>()
        for (item in binanceDeferred.awaitAll().filterNotNull()) {
            fresh[item.baseSymbol] = item
        }
        for (item in yahooDeferred.awaitAll().filterNotNull()) {
            fresh[item.baseSymbol] = item
        }

        if (fresh.isNotEmpty()) {
            latestPicks.clear()
            latestPicks.putAll(fresh)

            val ranked = fresh.values.sortedByDescending { it.score }
            val top1 = ranked[0]
            val top2 = ranked.getOrNull(1)
            topWebBase = top1.baseSymbol
            topWebSymbol = top1.mt5Symbol
            topWebScore = top1.score
            lastUpdateMs = System.currentTimeMillis()

            liveRecommendation = if (top2 != null) {
                "🌐 ${top1.mt5Symbol} (${top1.score}% ${top1.direction}) | ${top2.mt5Symbol} (${top2.score}%)"
            } else {
                "🌐 ${top1.mt5Symbol} (${top1.score}% ${top1.direction} | RSI:${top1.rsi.toInt()})"
            }
            TurboEngine.bestAssetSummary = liveRecommendation
        }
    }

    private fun fetchBinance5m(binanceSym: String, base: String, mt5Sym: String): WebAssetPick? {
        val urls = listOf(
            "https://api.binance.com/api/v3/klines?symbol=$binanceSym&interval=5m&limit=20",
            "https://data-api.binance.vision/api/v3/klines?symbol=$binanceSym&interval=5m&limit=20"
        )
        for (u in urls) {
            val body = httpGet(u) ?: continue
            try {
                val arr = JSONArray(body)
                if (arr.length() < 15) continue
                val closes = mutableListOf<Double>()
                val highs = mutableListOf<Double>()
                val lows = mutableListOf<Double>()
                val vols = mutableListOf<Double>()
                for (i in 0 until arr.length()) {
                    val row = arr.getJSONArray(i)
                    val h = row.optString(2).toDoubleOrNull() ?: continue
                    val l = row.optString(3).toDoubleOrNull() ?: continue
                    val c = row.optString(4).toDoubleOrNull() ?: continue
                    val v = row.optString(5).toDoubleOrNull() ?: 0.0
                    highs.add(h); lows.add(l); closes.add(c); vols.add(v)
                }
                return scoreCandles(base, mt5Sym, highs, lows, closes, vols, "BINANCE")
            } catch (_: Exception) {}
        }
        return null
    }

    private fun fetchYahoo5m(yahooSym: String, base: String, mt5Sym: String): WebAssetPick? {
        val url = "https://query1.finance.yahoo.com/v8/finance/chart/$yahooSym?interval=5m&range=1d"
        val body = httpGet(url) ?: return null
        return try {
            val result = JSONObject(body).optJSONObject("chart")?.optJSONArray("result")?.optJSONObject(0) ?: return null
            val tsArr = result.optJSONArray("timestamp") ?: return null
            if (tsArr.length() < 15) return null
            val lastTs = tsArr.optLong(tsArr.length() - 1, 0L)
            val nowSec = System.currentTimeMillis() / 1000L
            // Bozor yopiq bo'lsa (oxirgi shamcha 40 daqiqadan eski) ro'yxatga qo'shilmaydi
            if (lastTs == 0L || nowSec - lastTs > 2400L) return null

            val quote = result.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0) ?: return null
            val hArr = quote.optJSONArray("high") ?: return null
            val lArr = quote.optJSONArray("low") ?: return null
            val cArr = quote.optJSONArray("close") ?: return null
            val vArr = quote.optJSONArray("volume")

            val highs = mutableListOf<Double>()
            val lows = mutableListOf<Double>()
            val closes = mutableListOf<Double>()
            val vols = mutableListOf<Double>()
            val start = max(0, cArr.length() - 22)
            for (i in start until cArr.length()) {
                if (cArr.isNull(i) || hArr.isNull(i) || lArr.isNull(i)) continue
                val c = cArr.optDouble(i, 0.0)
                val h = hArr.optDouble(i, 0.0)
                val l = lArr.optDouble(i, 0.0)
                val v = if (vArr != null && !vArr.isNull(i)) vArr.optDouble(i, 0.0) else 0.0
                if (c > 0.0 && h >= l) {
                    highs.add(h); lows.add(l); closes.add(c); vols.add(v)
                }
            }
            if (closes.size < 14) return null
            scoreCandles(base, mt5Sym, highs, lows, closes, vols, "YAHOO")
        } catch (_: Exception) {
            null
        }
    }

    private fun scoreCandles(
        base: String,
        mt5Sym: String,
        highs: List<Double>,
        lows: List<Double>,
        closes: List<Double>,
        vols: List<Double>,
        src: String
    ): WebAssetPick? {
        val n = closes.size
        if (n < 14) return null
        val last = closes.last()
        if (last <= 0.0) return null

        val ema5 = ema(closes, 5)
        val ema13 = ema(closes, 13)
        val rsi = rsi(closes, 14)

        var atrSum = 0.0
        val atrN = min(10, n - 1)
        for (i in n - atrN until n) {
            val tr = max(highs[i] - lows[i], max(abs(highs[i] - closes[i - 1]), abs(lows[i] - closes[i - 1])))
            atrSum += tr
        }
        val atr = atrSum / atrN
        val atrPct = (atr / last) * 100.0

        val trendUp = ema5 > ema13 && last > ema5
        val trendDn = ema5 < ema13 && last < ema5
        val trendStrength = if (atr > 0.0) abs(ema5 - ema13) / atr else 0.0

        val avgVol = vols.dropLast(2).takeLast(10).average()
        val curVol = vols.takeLast(2).average()
        val volRatio = if (avgVol > 0.0) curVol / avgVol else 1.0

        val last3Up = closes[n - 1] > closes[n - 2] && closes[n - 2] > closes[n - 3]
        val last3Dn = closes[n - 1] < closes[n - 2] && closes[n - 2] < closes[n - 3]

        var sc = 42
        if (trendUp || trendDn) {
            sc += when {
                trendStrength >= 0.85 -> 24
                trendStrength >= 0.45 -> 18
                else -> 11
            }
        }
        val isForex = base in setOf("EURUSD", "GBPUSD", "USDJPY")
        val idealLow = if (isForex) 0.025 else 0.065
        val idealHigh = if (isForex) 0.28 else 0.85
        sc += when {
            atrPct in idealLow..idealHigh -> 18
            atrPct > idealHigh -> 12
            atrPct > idealLow * 0.5 -> 8
            else -> -6
        }
        if ((trendUp && rsi in 53.0..74.0) || (trendDn && rsi in 26.0..47.0)) sc += 12
        else if (rsi <= 25.0 || rsi >= 75.0) sc += 9
        if ((trendUp && last3Up) || (trendDn && last3Dn)) sc += 6
        if (volRatio >= 1.35) sc += 8 else if (volRatio >= 1.05) sc += 4

        val dir = when {
            trendUp || (rsi <= 25.0 && closes[n - 1] > closes[n - 2]) -> "BUY ▲"
            trendDn || (rsi >= 75.0 && closes[n - 1] < closes[n - 2]) -> "SELL ▼"
            else -> "FLET ↔"
        }

        return WebAssetPick(base, mt5Sym, sc.coerceIn(20, 98), dir, atrPct, rsi, src)
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 4500
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13)")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode == 200) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else null
        } catch (se: SecurityException) {
            throw se
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    private fun ema(p: List<Double>, per: Int): Double {
        val n = max(1, min(per, p.size))
        val k = 2.0 / (n + 1)
        var e = p.take(n).average()
        for (i in n until p.size) e = p[i] * k + e * (1 - k)
        return e
    }

    private fun rsi(p: List<Double>, per: Int): Double {
        if (p.size < 3) return 50.0
        val n = max(2, min(per, p.size - 1))
        var g = 0.0; var l = 0.0
        for (i in p.size - n until p.size) {
            val d = p[i] - p[i - 1]
            if (d > 0) g += d else l += abs(d)
        }
        return if (l == 0.0) (if (g > 0.0) 95.0 else 50.0) else 100.0 - (100.0 / (1.0 + (g / n) / (l / n)))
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
    private var curSym = "EXNESS MT5"
    private var curTf = "M5"

    var brainMode = BrainMode.AUTONOMOUS
    var maxAllowedLot = 0.05
    var minConfidenceThreshold = 80
    var minTicks = 6

    @Volatile var bestAssetSummary = "🌐 9 aktiv bozor tahlili yuklanmoqda..."
    @Volatile var bestAssetSymbol = ""
    @Volatile var bestAssetScore = 0

    fun getBestRecommendation(): String {
        return if (MarketIntelEngine.lastUpdateMs > 0L) {
            MarketIntelEngine.liveRecommendation
        } else {
            bestAssetSummary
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

    fun onExnessTick(symbol: String?, timeframe: String?, lot: Double, bid: Double, ask: Double): ExnessSignal {
        if (!symbol.isNullOrBlank()) curSym = symbol
        if (!timeframe.isNullOrBlank()) curTf = timeframe
        val m = memMap.getOrPut(curSym) { SymMem() }
        val cBid = if (bid > 0.0) bid else ask
        val cAsk = if (ask > 0.0) ask else bid
        val rawMid = (cBid + cAsk) / 2.0
        val spread = max(0.0, cAsk - cBid)
        val nowMs = System.currentTimeMillis()

        // QAT'IY 9 TA AKTIV FILTRI
        if (!MarketIntelEngine.isAllowedAsset(curSym)) {
            return ExnessSignal(
                curSym, curTf, lot, cBid, cAsk, spread, rawMid, rawMid, rawMid,
                50.0, 50.0, 50.0, 0.5, 0.0, 0.0, rawMid, rawMid, 50,
                MarketRegime.RANGING, 0,
                "$curSym ruxsat etilgan 9 aktivda emas! Avto-almashish kutilmoqda...",
                0, minTicks, "NOT_ALLOWED"
            )
        }

        synchronized(m) {
            if (m.prices.size >= 3) {
                val prev = m.prices.last()
                if (abs(rawMid - prev) / prev > 0.025) {
                    if (++m.outliers < 3) {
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
                if (m.prices.size > 400) m.prices.removeAt(0)

                for (p in m.patterns) {
                    if (!p.done && ++p.ticks >= 10) {
                        p.done = true
                        p.up = mid > p.entry
                    }
                }

                val lastBar = m.bars.lastOrNull()
                if (lastBar == null || nowMs - lastBar.startMs >= barDurationMs) {
                    m.bars.add(MicroBar(nowMs, mid, mid, mid, mid, 1))
                    if (m.bars.size > 120) m.bars.removeAt(0)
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

            if (lot > 0.0 && lot * 3.0 > maxAllowedLot + 0.0001) {
                return ExnessSignal(
                    curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50,
                    rsi, stK, stD, bbPct, macd, atr, sup, res, 50,
                    MarketRegime.VOLATILE_DANGER, 0,
                    "XAVF: 3x${lot} = ${String.format(Locale.US, "%.2f", lot * 3)} lot limitdan ($maxAllowedLot) katta!",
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
            val thr = if (atr > 0.0) atr * 0.28 else mid * 0.00010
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
                if (m.patterns.size > 140) m.patterns.removeAt(0)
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

            var bSc = 0; var sSc = 0
            val bWhy = mutableListOf<String>(); val sWhy = mutableListOf<String>()

            if (ema9 > ema21) {
                bSc += if (ema21 >= ema50 && mid >= ema9) 24 else 18
                bWhy.add("EMA▲")
            } else if (ema9 < ema21) {
                sSc += if (ema21 <= ema50 && mid <= ema9) 24 else 18
                sWhy.add("EMA▼")
            }

            if (macd > 0.0 && macd >= prevMacd * 0.90) { bSc += 18; bWhy.add("MACD+") }
            else if (macd < 0.0 && macd <= prevMacd * 0.90) { sSc += 18; sWhy.add("MACD-") }

            if (buyFlowPct >= 60) { bSc += 18; bWhy.add("Oqim:$buyFlowPct%") }
            else if (sellFlowPct >= 60) { sSc += 18; sWhy.add("Oqim:$sellFlowPct%") }

            val overboughtReversal = rsi >= 78.0 && bbPct >= 0.88 && (turnDn || stK < stD)
            val oversoldReversal = rsi <= 22.0 && bbPct <= 0.12 && (turnUp || stK > stD)

            when {
                oversoldReversal -> {
                    bSc += 40; sSc = (sSc - 25).coerceAtLeast(0)
                    bWhy.add("SNIPER-PAST(RSI${rsi.toInt()})")
                }
                overboughtReversal -> {
                    sSc += 40; bSc = (bSc - 25).coerceAtLeast(0)
                    sWhy.add("SNIPER-TEPA(RSI${rsi.toInt()})")
                }
                else -> {
                    if (rsi in 48.0..76.0 && rsi >= prevRsi - 0.5) { bSc += 14; bWhy.add("RSI${rsi.toInt()}") }
                    else if (rsi in 24.0..52.0 && rsi <= prevRsi + 0.5) { sSc += 14; sWhy.add("RSI${rsi.toInt()}") }

                    if (stK > stD && stK < 85.0) { bSc += 10; bWhy.add("ST▲") }
                    else if (stK < stD && stK > 15.0) { sSc += 10; sWhy.add("ST▼") }
                }
            }

            if (upProb >= 70) { bSc += 14; bWhy.add("Tarix:$upProb%") }
            else if (upProb >= 58) { bSc += 8; bWhy.add("Tarix:$upProb%") }

            if (dnProb >= 70) { sSc += 14; sWhy.add("Tarix:$dnProb%") }
            else if (dnProb >= 58) { sSc += 8; sWhy.add("Tarix:$dnProb%") }

            // Internet 5m signali bilan jonli uyg'unlik (Confluence Boost: +18 ballgacha)
            val webPick = MarketIntelEngine.getPickFor(curSym)
            if (webPick != null && webPick.score >= 70) {
                val boost = if (webPick.score >= 82) 18 else 12
                if (webPick.direction.startsWith("BUY") && buyFlowPct >= 50) {
                    bSc += boost
                    bWhy.add("Web:${webPick.score}%▲")
                } else if (webPick.direction.startsWith("SELL") && sellFlowPct >= 50) {
                    sSc += boost
                    sWhy.add("Web:${webPick.score}%▼")
                }
            }

            bSc = bSc.coerceIn(0, 100)
            sSc = sSc.coerceIn(0, 100)

            val act = when (brainMode) {
                BrainMode.SNIPER_REVERSAL -> when {
                    oversoldReversal || (bSc >= minConfidenceThreshold && bSc >= sSc + 15) -> "BUY"
                    overboughtReversal || (sSc >= minConfidenceThreshold && sSc >= bSc + 15) -> "SELL"
                    else -> "WAIT"
                }
                BrainMode.TREND_HUNTER -> when {
                    bSc >= minConfidenceThreshold && bSc >= sSc + 15 && ema9 > ema21 -> "BUY"
                    sSc >= minConfidenceThreshold && sSc >= bSc + 15 && ema9 < ema21 -> "SELL"
                    else -> "WAIT"
                }
                else -> when {
                    bSc >= minConfidenceThreshold && bSc >= sSc + 12 -> "BUY"
                    sSc >= minConfidenceThreshold && sSc >= bSc + 12 -> "SELL"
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
                act == "BUY" -> "BUY X3 ($topSc%): ${bWhy.joinToString("+")}"
                act == "SELL" -> "SELL X3 ($topSc%): ${sWhy.joinToString("+")}"
                bSc >= sSc -> "Kuzatuv ▲ ($bSc%/$minConfidenceThreshold%): ${bWhy.joinToString("+")}"
                else -> "Kuzatuv ▼ ($sSc%/$minConfidenceThreshold%): ${sWhy.joinToString("+")}"
            }
            return ExnessSignal(
                curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50,
                rsi, stK, stD, bbPct, macd, atr, sup, res, edge, reg, topSc, why, cnt, minTicks, act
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

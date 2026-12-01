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
    SIGNAL_ONLY("👁 FAQAT SIGNAL (Qo‘lda bosish)"),
    PROFIT_VALIDATED("📊 PROFIT v7 (tarixiy tekshiruv + xarajat)"),
    SCALP_RESEARCH("🛡 SCALP X (tekshirilgan signal, avto-ochish yo‘q)"),
    GPT_STRATEGY("GPT STRATEGY (M5/M15/H1 + AI filtr)")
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
    val source: String,
    val observedAtMs: Long = 0L,
    val researchSummary: String = "",
    val forecastSummary: String = "",
    val validatedEdge: ProfitResearch.Evidence? = null,
    val validationSummary: String = "PROFIT: namuna yetarli emas",
    val institutionalSummary: String = "X LAB: tarix kutilmoqda",
    val modelSummary: String = "ONNX: tasdiqlangan model yo‘q",
    val scalpEvidence: ScalpResearch.Evidence? = null,
    val structure: MarketStructure.Report? = null,
    val fusionSummary: String = "FUSION: tarix kutilmoqda",
    val gptEvidence: GptScalpStrategy.Evidence? = null,
    val gptBrokerSymbol: String? = null,
    val gptBrokerStructure: MarketStructure.Report? = null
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val networkBound = AtomicBoolean(false)
    private val wakeChannel = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private var consecutiveFailures = 0
    private data class HistoryCalculation(val bars:List<AdaptiveResearch.Bar>,val costOk:Boolean,val pick:WebAssetPick)
    private val historyCalculations=HashMap<String,HistoryCalculation>()

    val latestPicks = ConcurrentHashMap<String, WebAssetPick>()
    @Volatile var liveRecommendation = "🌐 8 aktiv Quant tahlili yuklanmoqda..."
    @Volatile var topWebBase = ""
    @Volatile var topWebSymbol = ""
    @Volatile var topWebScore = 0
    @Volatile var lastUpdateMs = 0L
    @Volatile var isNetworkOnline = true

    private val binancePairs = listOf(
        Triple("BTCUSDT", "BTCUSD", "BTCUSDm"),
        Triple("ETHBTC", "ETHBTC", "ETHBTCm")
    )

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
        return if (base.isNotEmpty()) latestPicks[base]?.takeIf { isFresh(it) && ((it.source in setOf("MT5_HISTORY","MT5_LIVE_SAMPLED"))== (TurboEngine.brainMode==BrainMode.GPT_STRATEGY)) } else null
    }

    private fun isFresh(pick: WebAssetPick): Boolean {
        val age = System.currentTimeMillis() - pick.observedAtMs
        return age in 0L..360_000L
    }

    fun validatedCandidate(pick: WebAssetPick): Boolean =
        pick.score >= 74 && pick.validatedEdge?.let { ProfitResearch.agrees(it, QuantCoordinator.side(pick.direction), 0.0) } == true

    fun getTopPick(excludedBases: Set<String> = emptySet()): WebAssetPick? {
        val now = System.currentTimeMillis()
        if (TurboEngine.brainMode == BrainMode.GPT_STRATEGY) {
            return latestPicks.values.filter { isFresh(it) && it.source in setOf("MT5_HISTORY","MT5_LIVE_SAMPLED") && it.baseSymbol !in excludedBases &&
                !TurboEngine.isAssetInCooldown(it.baseSymbol,now) && it.score>=74 && GptScalpStrategy.fresh(it.gptEvidence,now) }
                .maxByOrNull { it.gptEvidence!!.worstLower }?.let { p ->
                    p.copy(direction=if(p.gptEvidence!!.setup.side==1)"BUY" else "SELL")
                }
        }
        return latestPicks.values
            .filter {
                isFresh(it) && it.source !in setOf("MT5_HISTORY","MT5_LIVE_SAMPLED") && (it.direction.startsWith("BUY") || it.direction.startsWith("SELL")) && it.baseSymbol in ALLOWED_BASES &&
                    it.baseSymbol !in excludedBases &&
                    !TurboEngine.isAssetInCooldown(it.baseSymbol, now) &&
                    (TurboEngine.brainMode != BrainMode.PROFIT_VALIDATED || validatedCandidate(it))
            }
            .sortedWith(compareByDescending<WebAssetPick> {
                if (TurboEngine.brainMode == BrainMode.PROFIT_VALIDATED) it.validatedEdge?.stressMeanBps ?: Double.NEGATIVE_INFINITY
                else (it.score + TurboEngine.getMemoryBonus(it.baseSymbol)).toDouble()
            }.thenBy { it.baseSymbol }).firstOrNull()
    }

    fun bindNetworkMonitor(context: Context) {
        OnDeviceModel.bind(context)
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

    fun forceRefreshNow() {
        start()
        wakeChannel.trySend(Unit)
    }

    @Synchronized fun start() {
        FreeMarketMonitor.start()
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) {
                val ok = try {
                    withTimeoutOrNull(14_000L) { refreshLiveMarket() } ?: false
                } catch (_: SecurityException) {
                    liveRecommendation = "🌐 AndroidManifest da INTERNET ruxsati yo‘q!"
                    false
                } catch (_: Exception) {
                    false
                }

                if (ok) {
                    val wasOffline = !isNetworkOnline
                    // Local history calculations do not prove that the internet is available.
                    if(TurboEngine.brainMode!=BrainMode.GPT_STRATEGY)isNetworkOnline = true
                    consecutiveFailures = 0
                    if (wasOffline && isNetworkOnline) {
                        TurboEngine.onNetworkReconnected()
                        Mt5AccessibilityService.instance?.onNetworkRestored()
                    }
                } else {
                    if (TurboEngine.brainMode!=BrainMode.GPT_STRATEGY && ++consecutiveFailures >= 2) {
                        isNetworkOnline = false
                        liveRecommendation = "🌐 Internet qayta ulanmoqda..."
                    }
                }

                val waitMs = if (!isNetworkOnline) 6_000L else 25_000L
                withTimeoutOrNull(waitMs) { wakeChannel.receive() }
            }
        }
    }

    private suspend fun refreshLiveMarket(): Boolean = coroutineScope {
        if(TurboEngine.brainMode==BrainMode.GPT_STRATEGY){
            val current=Mt5AccessibilityService.latestSignal?.symbol
            val symbols=(listOfNotNull(current)+BrokerHistoryStore.symbols()+LiveMt5History.symbols()+(binancePairs+yahooPairs).map{it.third})
                .distinctBy{normalizeBase(it)}
            val now=System.currentTimeMillis()
            for(symbol in symbols){
                val base=normalizeBase(symbol)
                if(base.isEmpty())continue
                val sampled=LiveMt5History.snapshot(symbol)
                val local=sampled.map{it.bar}
                val imported=BrokerHistoryStore.snapshot(symbol)
                // Use one provenance at a time; no native/sample candle blending.
                val nativeFresh=imported!=null && imported.bars.size>=42 && now-imported.bars.last().timeMs in 300000L..600000L
                val sampledFresh=local.size>=42 && now-local.last().timeMs in 300000L..600000L
                // Prefer broker-native evidence; never hide complete native data behind a small OCR sample.
                val useLocal=sampledFresh && (!nativeFresh || (imported!!.bars.size<750 && local.size>=750))
                val bars=if(useLocal)local else if(nativeFresh)imported!!.bars else continue
                val source=if(useLocal)"MT5_LIVE_SAMPLED" else "MT5_HISTORY"
                if(bars.size<42||now-bars.last().timeMs !in 300000L..600000L)continue
                val recent=bars.takeLast(42)
                if(!AdaptiveResearch.valid(recent))continue
                // High sampled spread invalidates evidence rather than understating costs.
                val costOk=!useLocal || sampled.all{it.maxSpreadBps<=GptScalpStrategy.STRESS_BPS}
                val key=BrokerHistoryFormat.exactSymbol(symbol)?:continue
                val cacheKey=source+":"+key
                val previous=historyCalculations[cacheKey]
                val result=if(previous!=null && previous.bars==bars && previous.costOk==costOk)previous.pick else withContext(Dispatchers.Default){
                    val pick=analyzeInstitutionalM5(base,symbol,recent.map{it.open},recent.map{it.high},recent.map{it.low},
                        recent.map{it.close},List(recent.size){0.0},source)?:return@withContext null
                    val evidence=if(costOk)GptScalpStrategy.cached(cacheKey,bars,now) else null
                    pick.copy(observedAtMs=bars.last().timeMs+300000L,gptEvidence=evidence,
                        gptBrokerSymbol=key,gptBrokerStructure=MarketStructure.analyze(bars,now))
                }?:continue
                historyCalculations[cacheKey]=HistoryCalculation(bars,costOk,result)
                if(TurboEngine.brainMode==BrainMode.GPT_STRATEGY && latestPicks[base]!=result)publishPick(result)
            }
            // Missing history is not a network outage. Connectivity callback/GPT still check network.
            return@coroutineScope true
        }
        // Independent requests publish as soon as they complete; no clear/putAll gap.
        val requests = binancePairs.map { (s,b,m) ->
            async(Dispatchers.IO) { fetchBinance5m(s,b,m)?.also { publishPick(it) } }
        } + yahooPairs.map { (s,b,m) ->
            async(Dispatchers.IO) { fetchYahoo5m(s,b,m)?.also { publishPick(it) } }
        }
        requests.awaitAll().any { it != null }
    }

    @Synchronized private fun publishPick(pick: WebAssetPick) {
        if (!isFresh(pick)) return
        latestPicks[pick.baseSymbol] = pick
        latestPicks.entries.removeIf { !isFresh(it.value) }
        val ranked = latestPicks.values.filter {
            isFresh(it) && QuantCoordinator.side(it.direction) != null &&
                !TurboEngine.isAssetInCooldown(it.baseSymbol)
        }.sortedWith(compareByDescending<WebAssetPick> { it.score + TurboEngine.getMemoryBonus(it.baseSymbol) }.thenBy { it.baseSymbol })
        val top = ranked.firstOrNull()
        val next = ranked.getOrNull(1)
        topWebBase = top?.baseSymbol.orEmpty()
        topWebSymbol = top?.mt5Symbol.orEmpty()
        topWebScore = top?.score ?: 0
        lastUpdateMs = System.currentTimeMillis()
        liveRecommendation = if (top == null) "8 aktiv | mos signal yo'q" else
            "🌐 ${top.mt5Symbol} (${top.score}/100 ${top.direction})" +
            (next?.let { " | ${it.mt5Symbol} (${it.score}/100)" } ?: "")
        TurboEngine.bestAssetSummary = liveRecommendation
    }

    private fun forecastSummary(bars: List<AdaptiveResearch.Bar>): String {
        val f = PredictiveEngine.estimate(bars, 5.0) ?: return "M5 prognoz: namuna yetarli emas"
        return "M5 reference ${if(f.side>0) "BUY" else "SELL"} | n=${f.samples} | tarixiy ${(f.posterior*100).toInt()}% | pastki 95% ${(f.lower95*100).toInt()}% (5bp model)"
    }

    private fun researchSummary(bars: List<AdaptiveResearch.Bar>): String {
        // A deliberately short, illustrative sample; never used to claim live edge.
        if (bars.size < 24 || !AdaptiveResearch.valid(bars)) return "M5 research: yetarli uzluksiz tarix yo'q"
        val results = AdaptiveResearch.Strategy.values().mapNotNull { s ->
            AdaptiveResearch.backtest(bars, s, 5.0, max(20, bars.size * 2 / 3))?.let { s to it }
        }
        val best = results.filter { it.second.trades > 0 }.maxByOrNull { it.second.netBps }
        return if (best == null) "M5 research: bitim yo'q" else
            "M5 reference sample: ${best.first} n=${best.second.trades} net=${String.format(Locale.US,"%.1f",best.second.netBps)}bp; cost=5bp"
    }

    private fun validatedPick(pick:WebAssetPick, bars:List<AdaptiveResearch.Bar>, observed:Long):WebAssetPick {
        val evidence = ProfitResearch.evaluate(bars, observed)
        val now=System.currentTimeMillis()
        val native=BrokerHistoryStore.snapshot(pick.mt5Symbol)
        val nativeEvidence=native?.let{GptScalpStrategy.cached("MT5_NATIVE:"+it.symbol,it.bars,now)}
        return pick.copy(observedAtMs=observed, researchSummary=researchSummary(bars.takeLast(42)),
            forecastSummary=forecastSummary(bars.takeLast(42)), validatedEdge=evidence,
            validationSummary=evidence?.summary() ?: "PROFIT: dalil yetarli emas yoki xarajatdan keyin manfiy",
            institutionalSummary=InstitutionalLab.cachedReport(pick.baseSymbol,bars,observed),
            modelSummary=OnDeviceModel.report(pick.baseSymbol,bars,observed),
            scalpEvidence=ScalpResearch.cached(pick.baseSymbol+":"+pick.source,bars,System.currentTimeMillis()),
            structure=MarketStructure.analyze(bars,System.currentTimeMillis()),
            fusionSummary=StrategyFusion.summary(bars,System.currentTimeMillis()),
            gptEvidence=nativeEvidence,gptBrokerSymbol=native?.symbol,
            gptBrokerStructure=native?.let{MarketStructure.analyze(it.bars,now)})
    }

    private fun fetchBinance5m(binanceSym: String, base: String, mt5Sym: String): WebAssetPick? {
        val urls = listOf(
            "https://api.binance.com/api/v3/klines?symbol=$binanceSym&interval=5m&limit=1000",
            "https://data-api.binance.vision/api/v3/klines?symbol=$binanceSym&interval=5m&limit=1000"
        )
        for (u in urls) {
            val body = httpGet(u) ?: continue
            try {
                val arr = JSONArray(body)
                if (arr.length() < 22) continue
                val observed = arr.getJSONArray(arr.length() - 1).optLong(0, 0L)
                if (System.currentTimeMillis() - observed !in 0L..360_000L) continue
                val research = mutableListOf<AdaptiveResearch.Bar>()
                val opens = mutableListOf<Double>()
                val highs = mutableListOf<Double>()
                val lows = mutableListOf<Double>()
                val closes = mutableListOf<Double>()
                val vols = mutableListOf<Double>()
                for (i in 0 until arr.length()) {
                    val row = arr.getJSONArray(i)
                    val o = row.optString(1).toDoubleOrNull() ?: continue
                    val h = row.optString(2).toDoubleOrNull() ?: continue
                    val l = row.optString(3).toDoubleOrNull() ?: continue
                    val c = row.optString(4).toDoubleOrNull() ?: continue
                    val v = row.optString(5).toDoubleOrNull() ?: 0.0
                    opens.add(o); highs.add(h); lows.add(l); closes.add(c); vols.add(v)
                    val ts = row.optLong(0, 0L)
                    if (ts > 0 && ts + 300_000L <= System.currentTimeMillis()) research.add(AdaptiveResearch.Bar(ts,o,h,l,c))
                }
                return analyzeInstitutionalM5(base, mt5Sym, opens.takeLast(40), highs.takeLast(40), lows.takeLast(40), closes.takeLast(40), vols.takeLast(40), "BINANCE")?.let { validatedPick(it,research,observed) }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun fetchYahoo5m(yahooSym: String, base: String, mt5Sym: String): WebAssetPick? {
        val url = "https://query1.finance.yahoo.com/v8/finance/chart/$yahooSym?interval=5m&range=5d"
        val body = httpGet(url) ?: return null
        return try {
            val result = JSONObject(body).optJSONObject("chart")?.optJSONArray("result")?.optJSONObject(0) ?: return null
            val tsArr = result.optJSONArray("timestamp") ?: return null
            if (tsArr.length() < 22) return null
            val lastTs = tsArr.optLong(tsArr.length() - 1, 0L)
            val nowSec = System.currentTimeMillis() / 1000L
            if (lastTs == 0L || nowSec - lastTs !in 0L..360L) return null

            val quote = result.optJSONObject("indicators")?.optJSONArray("quote")?.optJSONObject(0) ?: return null
            val oArr = quote.optJSONArray("open") ?: return null
            val hArr = quote.optJSONArray("high") ?: return null
            val lArr = quote.optJSONArray("low") ?: return null
            val cArr = quote.optJSONArray("close") ?: return null
            val vArr = quote.optJSONArray("volume")

            val research = mutableListOf<AdaptiveResearch.Bar>()
            val opens = mutableListOf<Double>()
            val highs = mutableListOf<Double>()
            val lows = mutableListOf<Double>()
            val closes = mutableListOf<Double>()
            val vols = mutableListOf<Double>()
            val start = max(0, cArr.length() - 1500)
            for (i in start until cArr.length()) {
                if (cArr.isNull(i) || hArr.isNull(i) || lArr.isNull(i) || oArr.isNull(i)) continue
                val o = oArr.optDouble(i, 0.0)
                val h = hArr.optDouble(i, 0.0)
                val l = lArr.optDouble(i, 0.0)
                val c = cArr.optDouble(i, 0.0)
                val v = if (vArr != null && !vArr.isNull(i)) vArr.optDouble(i, 0.0) else 0.0
                if (c > 0.0 && o > 0.0 && h >= l) {
                    opens.add(o); highs.add(h); lows.add(l); closes.add(c); vols.add(v)
                    val ts = tsArr.optLong(i,0L)*1000L
                    if (ts > 0 && ts + 300_000L <= System.currentTimeMillis()) research.add(AdaptiveResearch.Bar(ts,o,h,l,c))
                }
            }
            if (closes.size < 20) return null
            analyzeInstitutionalM5(base, mt5Sym, opens.takeLast(42), highs.takeLast(42), lows.takeLast(42), closes.takeLast(42), vols.takeLast(42), "YAHOO")?.let { validatedPick(it,research,lastTs*1000L) }
        } catch (_: Exception) {
            null
        }
    }

    private fun analyzeInstitutionalM5(
        base: String, mt5Sym: String, opens: List<Double>, highs: List<Double>,
        lows: List<Double>, closes: List<Double>, vols: List<Double>, src: String
    ): WebAssetPick? {
        val n = closes.size
        if (n < 20) return null
        val last = closes.last()
        if (last <= 0.0) return null

        val ema9 = ema(closes, 9)
        val ema21 = ema(closes, 21)
        val rsi = rsi(closes, 14)

        var tpVolSum = 0.0; var volSum = 0.0; var tpSum = 0.0
        for (i in 0 until n) {
            val tp = (highs[i] + lows[i] + closes[i]) / 3.0
            tpSum += tp
            if (vols[i] > 0.0) { tpVolSum += tp * vols[i]; volSum += vols[i] }
        }
        val vwap = if (volSum > 0.0) tpVolSum / volSum else tpSum / n
        val aboveVwap = last >= vwap

        val trs = DoubleArray(n)
        for (i in 1 until n) {
            trs[i] = max(highs[i] - lows[i], max(abs(highs[i] - closes[i - 1]), abs(lows[i] - closes[i - 1])))
        }
        val atr10 = trs.takeLast(10).average()
        val atrPct = (atr10 / last) * 100.0
        val stDir = calcSuperTrendDir(highs, lows, closes, trs, 10, 2.2)
        val (adx, plusDi, minusDi) = calcAdx(highs, lows, trs, 14)

        val bbSlice = closes.takeLast(20)
        val bbMean = bbSlice.average()
        val bbSd = sqrt(bbSlice.sumOf { (it - bbMean) * (it - bbMean) } / bbSlice.size)
        val bbUp = bbMean + 2.0 * bbSd
        val bbLo = bbMean - 2.0 * bbSd
        val kcMid = ema(closes, 20)
        val kcUp = kcMid + 1.5 * atr10
        val kcLo = kcMid - 1.5 * atr10

        val prevBbSlice = closes.dropLast(1).takeLast(20)
        val prevMean = prevBbSlice.average()
        val prevSd = sqrt(prevBbSlice.sumOf { (it - prevMean) * (it - prevMean) } / prevBbSlice.size)
        val wasSqueeze = (prevMean + 2.0 * prevSd < kcUp) && (prevMean - 2.0 * prevSd > kcLo)
        val squeezeBreak = when {
            wasSqueeze && last > bbUp -> 1
            wasSqueeze && last < bbLo -> -1
            else -> 0
        }

        val o2 = opens[n - 1]; val h2 = highs[n - 1]; val l2 = lows[n - 1]; val c2 = closes[n - 1]
        val o1 = opens[n - 2]; val c1 = closes[n - 2]
        val body2 = abs(c2 - o2)
        val rng2 = max(1e-9, h2 - l2)
        val upperWick = h2 - max(o2, c2)
        val lowerWick = min(o2, c2) - l2

        val bullEngulf = c1 < o1 && c2 > o2 && c2 > o1 && o2 <= c1
        val bearEngulf = c1 > o1 && c2 < o2 && c2 < o1 && o2 >= c1
        val bullPin = lowerWick >= body2 * 2.0 && (c2 - l2) / rng2 >= 0.65
        val bearPin = upperWick >= body2 * 2.0 && (h2 - c2) / rng2 >= 0.65

        val avgVol = vols.dropLast(2).takeLast(12).average()
        val volRatio = if (avgVol > 0.0) vols.takeLast(2).average() / avgVol else 1.0

        var buyPts = 36; var sellPts = 36
        var tag = ""

        if (stDir > 0) buyPts += 16 else sellPts += 16
        if (aboveVwap) buyPts += 10 else sellPts += 10
        if (ema9 > ema21 && last >= ema9 * 0.999) buyPts += 10
        if (ema9 < ema21 && last <= ema9 * 1.001) sellPts += 10

        if (adx >= 22.0) {
            val adxBonus = if (adx >= 30.0) 14 else 9
            if (plusDi > minusDi) buyPts += adxBonus else sellPts += adxBonus
        }

        if (squeezeBreak == 1) { buyPts += 14; tag = "SQZ" }
        else if (squeezeBreak == -1) { sellPts += 14; tag = "SQZ" }

        if (bullEngulf || bullPin) { buyPts += 10; if (tag.isEmpty()) tag = if (bullEngulf) "ENG" else "PIN" }
        if (bearEngulf || bearPin) { sellPts += 10; if (tag.isEmpty()) tag = if (bearEngulf) "ENG" else "PIN" }

        if (rsi in 50.0..71.0) buyPts += 7 else if (rsi > 76.0) buyPts -= 10
        if (rsi in 29.0..50.0) sellPts += 7 else if (rsi < 24.0) sellPts -= 10
        if (volRatio >= 1.30) {
            if (buyPts >= sellPts) buyPts += 6 else sellPts += 6
        }

        val isForex = base in setOf("EURUSD", "GBPUSD", "USDJPY")
        val minAtrPct = if (isForex) 0.018 else 0.045
        if (atrPct < minAtrPct) { buyPts -= 14; sellPts -= 14 }

        val topScore = max(buyPts, sellPts).coerceIn(20, 98)
        val dir = when {
            buyPts >= sellPts + 10 -> "BUY ▲"
            sellPts >= buyPts + 10 -> "SELL ▼"
            else -> "FLET ↔"
        }

        return WebAssetPick(base, mt5Sym, topScore, dir, atrPct, rsi, adx, stDir, aboveVwap, squeezeBreak, tag, src)
    }

    private fun calcSuperTrendDir(
        highs: List<Double>, lows: List<Double>, closes: List<Double>, trs: DoubleArray, period: Int, mult: Double
    ): Int {
        var finalUp = Double.MAX_VALUE
        var finalLo = 0.0
        var dir = 1
        for (i in period until closes.size) {
            var sum = 0.0
            for (j in i - period + 1..i) sum += trs[j]
            val atr = sum / period
            val hl2 = (highs[i] + lows[i]) / 2.0
            val basicUp = hl2 + mult * atr
            val basicLo = hl2 - mult * atr

            finalUp = if (i == period || basicUp < finalUp || closes[i - 1] > finalUp) basicUp else finalUp
            finalLo = if (i == period || basicLo > finalLo || closes[i - 1] < finalLo) basicLo else finalLo

            dir = when {
                dir == -1 && closes[i] > finalUp -> 1
                dir == 1 && closes[i] < finalLo -> -1
                else -> dir
            }
        }
        return dir
    }

    private fun calcAdx(highs: List<Double>, lows: List<Double>, trs: DoubleArray, period: Int): Triple<Double, Double, Double> {
        val n = highs.size
        if (n <= period + 2) return Triple(15.0, 20.0, 20.0)
        var sTr = 0.0; var sPlus = 0.0; var sMinus = 0.0
        val dxList = mutableListOf<Double>()
        var lastPdi = 20.0; var lastMdi = 20.0

        for (i in 1 until n) {
            val upMove = highs[i] - highs[i - 1]
            val dnMove = lows[i - 1] - lows[i]
            val pDm = if (upMove > dnMove && upMove > 0.0) upMove else 0.0
            val mDm = if (dnMove > upMove && dnMove > 0.0) dnMove else 0.0

            if (i <= period) {
                sTr += trs[i]; sPlus += pDm; sMinus += mDm
            } else {
                sTr = sTr - (sTr / period) + trs[i]
                sPlus = sPlus - (sPlus / period) + pDm
                sMinus = sMinus - (sMinus / period) + mDm
            }
            if (i >= period && sTr > 1e-12) {
                lastPdi = 100.0 * (sPlus / sTr)
                lastMdi = 100.0 * (sMinus / sTr)
                val diSum = lastPdi + lastMdi
                if (diSum > 1e-12) dxList.add(100.0 * abs(lastPdi - lastMdi) / diSum)
            }
        }
        val adx = if (dxList.isNotEmpty()) dxList.takeLast(min(period, dxList.size)).average() else 15.0
        return Triple(adx, lastPdi, lastMdi)
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                useCaches = false
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13)")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Connection", "close")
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
    private val perfMap = ConcurrentHashMap<String, AssetPerformance>()
    private var curSym = "EXNESS MT5"
    private var curTf = "M5"

    @Volatile var brainMode = BrainMode.SCALP_RESEARCH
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
        if (brainMode == BrainMode.GPT_STRATEGY) {
            val p=MarketIntelEngine.getTopPick()
            return p?.let{"GPT STRATEGY: "+it.mt5Symbol+" | "+it.gptEvidence!!.summary()} ?: "GPT STRATEGY: ${LiveMt5History.summary(Mt5AccessibilityService.latestSignal?.symbol)}"
        }
        if (brainMode == BrainMode.SCALP_RESEARCH) {
            val now=System.currentTimeMillis()
            val best=MarketIntelEngine.ALLOWED_BASES.mapNotNull { MarketIntelEngine.getPickFor(it) }
                .filter { ScalpResearch.fresh(it.scalpEvidence,now) && MarketStructure.supports(it.structure,it.scalpEvidence!!.side,0.1,now) }
                .maxByOrNull { it.scalpEvidence!!.worstLower }
            return best?.let { "SCALP X: ${it.mt5Symbol} | ${it.scalpEvidence!!.summary()}" }
                ?: "SCALP X: statistik dalil yetarli emas — savdo yo‘q"
        }
        if (brainMode == BrainMode.PROFIT_VALIDATED && MarketIntelEngine.isNetworkOnline) {
            val pick = MarketIntelEngine.getTopPick()
            return pick?.let { "PROFIT: ${it.mt5Symbol} ${it.direction} | ${it.validationSummary}" }
                ?: "PROFIT: xarajatdan keyin tasdiqlangan signal yo‘q"
        }
        return if (MarketIntelEngine.lastUpdateMs > 0L || !MarketIntelEngine.isNetworkOnline) {
            if (MarketIntelEngine.isNetworkOnline && MarketIntelEngine.getTopPick() == null)
                "8 aktiv | yangi mos signal yo‘q"
            else MarketIntelEngine.liveRecommendation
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

    fun onExnessTick(symbol: String?, timeframe: String?, lot: Double, bid: Double, ask: Double): ExnessSignal {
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

            val barDurationMs = when (curTf) { "M1" -> 60_000L; "M5" -> 300_000L; else -> 900_000L }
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
                val barStart = nowMs / barDurationMs * barDurationMs
                if (lastBar == null || lastBar.startMs != barStart) {
                    m.bars.add(MicroBar(barStart, mid, mid, mid, mid, 1))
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

            if (lot > 0.0 && !OrderBatchPolicy.allows(lot, Mt5AccessibilityService.ordersPerSignal, maxAllowedLot)) {
                return ExnessSignal(
                    curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50,
                    rsi, stK, stD, bbPct, macd, atr, sup, res, 50,
                    MarketRegime.VOLATILE_DANGER, 0,
                    "XAVF: ${Mt5AccessibilityService.ordersPerSignal}x${lot} = ${String.format(Locale.US, "%.2f", lot * Mt5AccessibilityService.ordersPerSignal)} lot limitdan ($maxAllowedLot) katta!",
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
                BrainMode.GPT_STRATEGY -> {
                    val cost=if(rawMid>0.0)spread/rawMid*10000 else Double.POSITIVE_INFINITY
                    val side=when {
                        ema9>ema21 && macd>0 && buyFlowPct>=55 && !chasingTop &&
                            bSc>=minConfidenceThreshold && bSc>=sSc+12 && m5Adx>=20 -> 1
                        ema9<ema21 && macd<0 && sellFlowPct>=55 && !chasingBot &&
                            sSc>=minConfidenceThreshold && sSc>=bSc+12 && m5Adx>=20 -> -1
                        else -> 0
                    }
                    if(curTf=="M5" && webPick!=null && webPick.gptBrokerSymbol!=null && webPick.gptBrokerSymbol==BrokerHistoryFormat.exactSymbol(curSym) &&
                        GptScalpStrategy.allows(webPick.gptEvidence,side,cost,nowMs) &&
                        MarketStructure.supports(webPick.gptBrokerStructure,side,cost,nowMs))
                        if(side==1)"BUY" else "SELL" else "WAIT"
                }
                BrainMode.SCALP_RESEARCH -> {
                    val evidence=webPick?.scalpEvidence
                    val cost=if(rawMid>0.0) spread/rawMid*10000 else Double.POSITIVE_INFINITY
                    val localSide=if(ema9>ema21 && macd>0 && buyFlowPct>=55 && !chasingTop) 1
                        else if(ema9<ema21 && macd<0 && sellFlowPct>=55 && !chasingBot) -1 else 0
                    if(curTf=="M5" && ScalpResearch.agrees(evidence,localSide,cost,nowMs) &&
                        MarketStructure.supports(webPick?.structure,localSide,cost,nowMs))
                        if(localSide==1) "BUY" else "SELL" else "WAIT"
                }
                BrainMode.PROFIT_VALIDATED -> {
                    val direction = if (allowBuy && bSc >= minConfidenceThreshold && bSc >= sSc + 12) "BUY"
                        else if (allowSell && sSc >= minConfidenceThreshold && sSc >= bSc + 12) "SELL" else "WAIT"
                    val spreadBps = if(rawMid > 0.0) spread/rawMid*10_000.0 else Double.POSITIVE_INFINITY
                    if(webPick != null && MarketIntelEngine.validatedCandidate(webPick) &&
                        ProfitResearch.agrees(webPick.validatedEdge, direction, spreadBps)) direction else "WAIT"
                }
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
                brainMode == BrainMode.GPT_STRATEGY -> "GPT STRATEGY: $act | "+(webPick?.gptEvidence?.summary()?:"tarixiy dalil yetarli emas")+" | "+(webPick?.source?:"MT5 LIVE") +" + AI filtr"
                brainMode == BrainMode.SCALP_RESEARCH -> "SCALP X: $act | ${webPick?.scalpEvidence?.summary() ?: "mustaqil tarixiy dalil yo‘q"} | ${webPick?.structure?.summary() ?: "STRUCTURE: ma’lumot yetarli emas"} | signal-only"
                act == "BUY" -> "BUY X${Mt5AccessibilityService.ordersPerSignal} ($topSc%): ${bWhy.take(4).joinToString("+")}"
                act == "SELL" -> "SELL X${Mt5AccessibilityService.ordersPerSignal} ($topSc%): ${sWhy.take(4).joinToString("+")}"
                brainMode == BrainMode.PROFIT_VALIDATED -> "PROFIT: ${webPick?.validationSummary ?: "yangi tarix yo‘q"} | lokal signal/xarajat tekshiruvi"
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

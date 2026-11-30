package com.turbotrader.app

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

enum class BrainMode(val title: String) {
    AUTONOMOUS("🧠 ONGLI AVTO (AI Rejim)"),
    TREND_HUNTER("⚡ TREND HUNTER (Impuls)"),
    SNIPER_REVERSAL("🎯 SNIPER (Kanaldan qaytish)"),
    SIGNAL_ONLY("👁 FAQAT SIGNAL (Qo‘lda bosish)")
}

enum class MarketRegime(val shortLabel: String) {
    STRONG_UP("TREND ▲"),
    STRONG_DOWN("TREND ▼"),
    RANGING("FLET ↔"),
    VOLATILE_DANGER("XAVFLI ⚠"),
    WARMING("TAHLIL ⏳")
}

data class MicroBar(val open: Double, var high: Double, var low: Double, var close: Double, var ticks: Int)
data class HistPattern(val regime: MarketRegime, val rsiZ: Int, val bbZ: Int, val macdD: Int, val entry: Double, var ticks: Int = 0, var done: Boolean = false, var up: Boolean = false)
data class QuoteRawItem(val symbol: String, val bid: Double, val ask: Double, val dayLow: Double, val dayHigh: Double)
data class AssetScanResult(val symbol: String, val bid: Double, val ask: Double, val score: Int, val summary: String)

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

object TurboEngine {

    private class SymMem {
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
    var minTicks = 12

    @Volatile var bestAssetSummary = "Kotirovki oynasini oching"
    @Volatile var bestAssetSymbol = ""
    @Volatile var bestAssetScore = 0

    fun reset() {
        memMap[curSym]?.let { synchronized(it) { it.prices.clear(); it.bars.clear(); it.outliers = 0 } }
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
            if (it.bid <= 0.0 || it.ask < it.bid) continue
            val spPct = ((it.ask - it.bid) / it.bid) * 100.0
            if (spPct > 0.35) continue
            val m = memMap.getOrPut(it.symbol) { SymMem() }
            var sc = 50 + when { spPct <= 0.02 -> 35; spPct <= 0.05 -> 26; spPct <= 0.12 -> 15; else -> 5 }
            if (it.dayHigh > it.dayLow && it.dayLow > 0.0) {
                if (((it.dayHigh - it.dayLow) / it.dayLow) * 100.0 >= 0.4) sc += 15
                val pos = (it.bid - it.dayLow) / (it.dayHigh - it.dayLow)
                sc += if (pos >= 0.80 || pos <= 0.20) 15 else 8
            }
            m.quoteMom = if (m.lastQuoteBid > 0.0 && it.bid != m.lastQuoteBid) min(100, m.quoteMom + 12) else max(40, m.quoteMom - 2)
            m.lastQuoteBid = it.bid
            if (m.quoteMom >= 60) sc += 15
            val fSc = sc.coerceIn(10, 99)
            out.add(AssetScanResult(it.symbol, it.bid, it.ask, fSc, if (fSc >= 82) "Zo‘r impuls" else "Faol"))
        }
        val sorted = out.sortedByDescending { it.score }
        sorted.firstOrNull()?.let {
            bestAssetSymbol = it.symbol; bestAssetScore = it.score
            bestAssetSummary = "${it.symbol} (${it.score}% - ${it.summary})"
        }
        return sorted
    }

    fun onExnessTick(symbol: String?, timeframe: String?, lot: Double, bid: Double, ask: Double): ExnessSignal {
        if (!symbol.isNullOrBlank()) curSym = symbol
        if (!timeframe.isNullOrBlank()) curTf = timeframe
        val m = memMap.getOrPut(curSym) { SymMem() }
        val cBid = if (bid > 0.0) bid else ask
        val cAsk = if (ask > 0.0) ask else bid
        val mid = (cBid + cAsk) / 2.0
        val spread = max(0.0, cAsk - cBid)

        synchronized(m) {
            if (m.prices.size >= 3) {
                val prev = m.prices.last()
                if (abs(mid - prev) / prev > 0.03) {
                    if (++m.outliers < 3) Mt5AccessibilityService.latestSignal?.takeIf { it.symbol == curSym }?.let { return it }
                    else { m.prices.clear(); m.bars.clear(); m.outliers = 0 }
                } else m.outliers = 0
            }

            val barTicks = when (curTf) { "M1" -> 3; "M5" -> 4; else -> 5 }
            if (m.prices.isEmpty() || m.prices.last() != mid) {
                m.prices.add(mid)
                if (m.prices.size > 360) m.prices.removeAt(0)
                for (p in m.patterns) if (!p.done && ++p.ticks >= 8) { p.done = true; p.up = mid > p.entry }

                if (m.bars.isEmpty() || m.bars.last().ticks >= barTicks) {
                    m.bars.add(MicroBar(mid, mid, mid, mid, 1))
                    if (m.bars.size > 90) m.bars.removeAt(0)
                } else {
                    m.bars.last().apply { high = max(high, mid); low = min(low, mid); close = mid; ticks++ }
                }
            }

            val cnt = m.prices.size
            if (cnt < minTicks) {
                return ExnessSignal(curSym, curTf, lot, cBid, cAsk, spread, mid, mid, mid, 50.0, 50.0, 50.0, 0.5, 0.0, 0.0, mid, mid, 50, MarketRegime.WARMING, 0, "$curSym tarixi yig‘ilmoqda ($cnt/$minTicks)...", cnt, minTicks, "WARMING")
            }

            val ema9 = calcEma(m.prices, 9)
            val ema21 = calcEma(m.prices, min(21, cnt))
            val ema50 = calcEma(m.prices, min(50, cnt))
            val prevP = m.prices.dropLast(min(2, cnt - 1))
            val rsi = calcRsi(m.prices, min(14, cnt - 1))
            val prevRsi = calcRsi(prevP, min(14, prevP.size - 1))
            val (stK, stD) = calcStoch(m.bars, m.prices, 14)
            val (bbPct, bbBw) = calcBb(m.prices, min(20, cnt))
            val (macd, prevMacd) = calcMacd(m.prices)
            val atr = calcAtr(m.bars, 14)
            val look = m.prices.takeLast(min(60, cnt))
            val sup = look.minOrNull() ?: mid
            val res = look.maxOrNull() ?: mid

            if (lot > 0.0 && lot > maxAllowedLot) {
                return ExnessSignal(curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50, rsi, stK, stD, bbPct, macd, atr, sup, res, 50, MarketRegime.VOLATILE_DANGER, 0, "XAVF: Lot ($lot) limitdan ($maxAllowedLot) katta!", cnt, minTicks, "LOT_BLOCKED")
            }

            val spreadPct = if (mid > 0.0) (spread / mid) * 100.0 else 0.0
            if (spreadPct > 0.25 && atr > 0.0 && spread > atr * 3.0 && m.bars.size >= 8) {
                return ExnessSignal(curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50, rsi, stK, stD, bbPct, macd, atr, sup, res, 50, MarketRegime.VOLATILE_DANGER, 0, "Himoya: Spred qimmat, kutilmoqda...", cnt, minTicks, "SPREAD_HIGH")
            }

            val gap = abs(ema9 - ema21)
            val thr = if (atr > 0.0) atr * 0.30 else mid * 0.00012
            val reg = when {
                ema9 > ema21 && ema21 >= ema50 && gap >= thr -> MarketRegime.STRONG_UP
                ema9 < ema21 && ema21 <= ema50 && gap >= thr -> MarketRegime.STRONG_DOWN
                bbBw < 0.0012 || gap < thr -> MarketRegime.RANGING
                ema9 > ema21 -> MarketRegime.STRONG_UP
                else -> MarketRegime.STRONG_DOWN
            }

            val rZ = if (rsi < 35.0) 0 else if (rsi > 65.0) 2 else 1
            val bZ = if (bbPct < 0.25) 0 else if (bbPct > 0.75) 2 else 1
            val mD = if (macd >= 0.0) 1 else -1
            if (m.patterns.isEmpty() || m.patterns.last().ticks >= 3) {
                m.patterns.add(HistPattern(reg, rZ, bZ, mD, mid))
                if (m.patterns.size > 120) m.patterns.removeAt(0)
            }
            val matched = m.patterns.filter { it.done && it.regime == reg && it.macdD == mD && (it.rsiZ == rZ || it.bbZ == bZ) }
            val upProb = if (matched.size >= 3) ((matched.count { it.up }.toDouble() / matched.size) * 100.0).toInt() else 55
            val dnProb = if (matched.size >= 3) 100 - upProb else 55

            val upTick = m.prices[cnt - 1] >= m.prices[cnt - 3]
            val dnTick = m.prices[cnt - 1] <= m.prices[cnt - 3]

            var bSc = 0; var sSc = 0
            val bWhy = mutableListOf<String>(); val sWhy = mutableListOf<String>()

            // 1. EMA Trend tuzilmasi (25 ball)
            if (ema9 > ema21) { bSc += if (mid > ema50) 25 else 20; bWhy.add("EMA9>21") }
            else if (ema9 < ema21) { sSc += if (mid < ema50) 25 else 20; sWhy.add("EMA9<21") }

            // 2. MACD Impuls (20 ball)
            if (macd > 0.0 && macd >= prevMacd * 0.92) { bSc += 20; bWhy.add("MACD+") }
            else if (macd < 0.0 && macd <= prevMacd * 0.92) { sSc += 20; sWhy.add("MACD-") }

            // 3. RSI Impuls + Ekstremum Qaytish (22 ball)
            if (rsi in 45.0..77.0 && rsi >= prevRsi - 0.8) { bSc += 22; bWhy.add("RSI${rsi.toInt()}") }
            else if (rsi <= 26.0) { bSc += 25; bWhy.add("RSI${rsi.toInt()}▲") } // Kuchli pastdan qaytish

            if (rsi in 23.0..55.0 && rsi <= prevRsi + 0.8) { sSc += 22; sWhy.add("RSI${rsi.toInt()}") }
            else if (rsi >= 74.0) { sSc += 25; sWhy.add("RSI${rsi.toInt()}▼") } // Kuchli yuqoridan qaytish

            // 4. Stochastic %K / %D (18 ball)
            if (stK > stD && stK < 85.0) { bSc += 18; bWhy.add("ST▲") }
            else if (stK < stD && stK > 15.0) { sSc += 18; sWhy.add("ST▼") }

            // 5. Tarixiy naqsh ustunligi (20 ballgacha)
            if (upProb >= 75) { bSc += 20; bWhy.add("Tarix:$upProb%") }
            else if (upProb >= 58) { bSc += 12; bWhy.add("Tarix:$upProb%") }

            if (dnProb >= 75) { sSc += 20; sWhy.add("Tarix:$dnProb%") }
            else if (dnProb >= 58) { sSc += 12; sWhy.add("Tarix:$dnProb%") }

            // 6. Bollinger kanal chetlari va tik harakati (10 ball)
            if (bbPct <= 0.15 && upTick) { bSc += 10; bWhy.add("BB-Past") }
            else if (upTick && ema9 > ema21) { bSc += 5 }

            if (bbPct >= 0.85 && dnTick) { sSc += 10; sWhy.add("BB-Yuqori") }
            else if (dnTick && ema9 < ema21) { sSc += 5 }

            bSc = bSc.coerceIn(0, 100); sSc = sSc.coerceIn(0, 100)

            val act = when (brainMode) {
                BrainMode.SNIPER_REVERSAL -> when {
                    (bbPct <= 0.22 && rsi <= 35.0 && stK > stD) || (bSc >= minConfidenceThreshold && bSc > sSc + 12) -> "BUY"
                    (bbPct >= 0.78 && rsi >= 65.0 && stK < stD) || (sSc >= minConfidenceThreshold && sSc > bSc + 12) -> "SELL"
                    else -> "WAIT"
                }
                else -> when {
                    bSc >= minConfidenceThreshold && bSc > sSc + 10 -> "BUY"
                    sSc >= minConfidenceThreshold && sSc > bSc + 10 -> "SELL"
                    else -> "WAIT"
                }
            }

            val topSc = max(bSc, sSc)
            val edge = if (bSc >= sSc) upProb else dnProb
            if (topSc > bestAssetScore || bestAssetSymbol == curSym) {
                bestAssetSymbol = curSym; bestAssetScore = max(topSc, 65)
                bestAssetSummary = "$curSym ($bestAssetScore% - ${reg.shortLabel})"
            }

            val why = when {
                act == "BUY" -> "BUY ($topSc%): ${bWhy.joinToString("+")}"
                act == "SELL" -> "SELL ($topSc%): ${sWhy.joinToString("+")}"
                bSc >= sSc -> "Kuzatuv ▲ ($bSc%/$minConfidenceThreshold%): ${bWhy.joinToString("+")}"
                else -> "Kuzatuv ▼ ($sSc%/$minConfidenceThreshold%): ${sWhy.joinToString("+")}"
            }
            return ExnessSignal(curSym, curTf, lot, cBid, cAsk, spread, ema9, ema21, ema50, rsi, stK, stD, bbPct, macd, atr, sup, res, edge, reg, topSc, why, cnt, minTicks, act)
        }
    }

    private fun calcEma(p: List<Double>, per: Int): Double {
        if (p.isEmpty()) return 0.0
        val n = max(1, min(per, p.size)); val k = 2.0 / (n + 1); var e = p.take(n).average()
        for (i in n until p.size) e = p[i] * k + e * (1 - k)
        return e
    }

    private fun calcRsi(p: List<Double>, per: Int): Double {
        if (p.size < 3) return 50.0
        val n = max(2, min(per, p.size - 1)); var g = 0.0; var l = 0.0
        for (i in p.size - n until p.size) { val d = p[i] - p[i - 1]; if (d > 0) g += d else l += abs(d) }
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
        val sl = p.takeLast(max(2, per)); val mean = sl.average()
        val sd = sqrt(sl.sumOf { (it - mean) * (it - mean) } / sl.size)
        val up = mean + 2.0 * sd; val lo = mean - 2.0 * sd
        val pct = if (up > lo) ((sl.last() - lo) / (up - lo)).coerceIn(0.0, 1.0) else 0.5
        return Pair(pct, if (mean > 0.0) (up - lo) / mean else 0.0)
    }

    private fun calcMacd(p: List<Double>): Pair<Double, Double> {
        if (p.size < 6) return Pair(0.0, 0.0)
        val ser = (max(4, p.size - 12)..p.size).map { i ->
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
            sum += max(c.high - c.low, max(abs(c.high - pc), abs(c.low - pc))); cnt++
        }
        return if (cnt > 0) sum / cnt else 0.0
    }
}

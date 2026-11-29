package com.turbotrader.app

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class ScalpStrategy(val title: String) {
    HYBRID("HYBRID PRO (6 Indikator)"),
    TURBO("TURBO SCALP (EMA + MACD)"),
    SNIPER("SNIPER REVERSAL (BB + Stoch)")
}

data class MicroBar(
    val open: Double,
    var high: Double,
    var low: Double,
    var close: Double,
    var ticks: Int
)

data class ExnessSignal(
    val symbol: String,
    val bid: Double,
    val ask: Double,
    val spread: Double,
    val ema9: Double,
    val ema21: Double,
    val rsi: Double,
    val stochK: Double,
    val stochD: Double,
    val bbUpper: Double,
    val bbLower: Double,
    val bbPercent: Double,
    val macdHist: Double,
    val atr: Double,
    val confluenceScore: Int,
    val tickCount: Int,
    val minTicksRequired: Int,
    val strategyName: String,
    val action: String // "BUY", "SELL", "WAIT", "WARMING", "SPREAD_HIGH"
)

object TurboEngine {

    private val tickPrices = mutableListOf<Double>()
    private val bars = mutableListOf<MicroBar>()
    private var currentSymbol = "EXNESS MT5"

    var currentStrategy: ScalpStrategy = ScalpStrategy.HYBRID
    var minTicks: Int = 12

    fun reset() {
        synchronized(tickPrices) {
            tickPrices.clear()
            bars.clear()
        }
    }

    fun formatPrice(price: Double): String {
        if (price <= 0.0) return "---"
        return when {
            price >= 10000.0 && price == price.toLong().toDouble() -> String.format(Locale.US, "%.0f", price)
            price >= 100.0 -> String.format(Locale.US, "%.2f", price)
            price >= 1.0 -> String.format(Locale.US, "%.5f", price)
            else -> String.format(Locale.US, "%.6f", price)
        }
    }

    fun onExnessTick(symbol: String?, bid: Double, ask: Double): ExnessSignal {
        if (!symbol.isNullOrBlank() && symbol != currentSymbol) {
            currentSymbol = symbol
            reset()
        }

        val cleanBid = if (bid > 0.0) bid else ask
        val cleanAsk = if (ask > 0.0) ask else bid
        val mid = (cleanBid + cleanAsk) / 2.0
        val spread = max(0.0, cleanAsk - cleanBid)

        synchronized(tickPrices) {
            // Faqat narx o'zgarganda yangi tik qo'shish
            if (tickPrices.isEmpty() || tickPrices.last() != mid) {
                tickPrices.add(mid)
                if (tickPrices.size > 300) {
                    tickPrices.removeAt(0)
                }

                // Har 4 ta tikdan 1 ta mikro-shamcha (Micro-Candle) shakllantirish
                if (bars.isEmpty() || bars.last().ticks >= 4) {
                    bars.add(MicroBar(mid, mid, mid, mid, 1))
                    if (bars.size > 80) {
                        bars.removeAt(0)
                    }
                } else {
                    val lastBar = bars.last()
                    lastBar.high = max(lastBar.high, mid)
                    lastBar.low = min(lastBar.low, mid)
                    lastBar.close = mid
                    lastBar.ticks += 1
                }
            }

            val count = tickPrices.size
            if (count < minTicks) {
                return ExnessSignal(
                    symbol = currentSymbol,
                    bid = cleanBid,
                    ask = cleanAsk,
                    spread = spread,
                    ema9 = mid,
                    ema21 = mid,
                    rsi = 50.0,
                    stochK = 50.0,
                    stochD = 50.0,
                    bbUpper = mid,
                    bbLower = mid,
                    bbPercent = 0.5,
                    macdHist = 0.0,
                    atr = 0.0,
                    confluenceScore = 0,
                    tickCount = count,
                    minTicksRequired = minTicks,
                    strategyName = currentStrategy.name,
                    action = "WARMING"
                )
            }

            // Indikatorlar hisob-kitobi
            val ema9 = calculateEMA(tickPrices, 9)
            val ema21 = calculateEMA(tickPrices, min(21, count))
            val prevPrices = tickPrices.dropLast(1)
            val prevEma9 = calculateEMA(prevPrices, 9)
            val prevEma21 = calculateEMA(prevPrices, min(21, prevPrices.size))

            val rsi = calculateRSI(tickPrices, min(14, count - 1))
            val (stochK, stochD) = calculateStochastic(bars, tickPrices, 14)
            val (bbUpper, _, bbLower, bbPercent) = calculateBollinger(tickPrices, min(20, count), 2.0)
            val (macdHist, prevMacdHist) = calculateMACD(tickPrices)
            val atr = calculateATR(bars, 14)

            // Spread filtri: agar spread ATR dan 2.5 baravar katta bo'lsa (bozor notinch), kutamiz
            if (atr > 0.0 && spread > atr * 2.5 && bars.size >= 8) {
                return ExnessSignal(
                    symbol = currentSymbol,
                    bid = cleanBid,
                    ask = cleanAsk,
                    spread = spread,
                    ema9 = ema9,
                    ema21 = ema21,
                    rsi = rsi,
                    stochK = stochK,
                    stochD = stochD,
                    bbUpper = bbUpper,
                    bbLower = bbLower,
                    bbPercent = bbPercent,
                    macdHist = macdHist,
                    atr = atr,
                    confluenceScore = 0,
                    tickCount = count,
                    minTicksRequired = minTicks,
                    strategyName = currentStrategy.name,
                    action = "SPREAD_HIGH"
                )
            }

            // Oxirgi 3 ta tik impulsi
            val p1 = tickPrices[count - 3]
            val p2 = tickPrices[count - 2]
            val p3 = tickPrices[count - 1]
            val tickUp = p3 > p2 && p2 >= p1
            val tickDown = p3 < p2 && p2 <= p1

            // BUY va SELL uchun Confluence Score (0..100%)
            var buyScore = 0
            var sellScore = 0

            // 1. EMA 9 / 21 (25 ball)
            if (ema9 > ema21) buyScore += 25 else if (ema9 < ema21) sellScore += 25

            // 2. MACD Histogram impulsi (20 ball)
            if (macdHist > 0.0 && macdHist >= prevMacdHist) buyScore += 20
            else if (macdHist < 0.0 && macdHist <= prevMacdHist) sellScore += 20

            // 3. RSI (20 ball)
            if (rsi in 50.0..70.0 || rsi < 28.0) buyScore += 20
            if (rsi in 30.0..50.0 || rsi > 72.0) sellScore += 20

            // 4. Stochastic %K / %D (20 ball)
            if (stochK > stochD && stochK < 80.0) buyScore += 20
            else if (stochK < stochD && stochK > 20.0) sellScore += 20

            // 5. Bollinger Bands + Tik impulsi (15 ball)
            if ((bbPercent <= 0.25 || tickUp) && bbPercent < 0.90) buyScore += 15
            if ((bbPercent >= 0.75 || tickDown) && bbPercent > 0.10) sellScore += 15

            val action = when (currentStrategy) {
                ScalpStrategy.HYBRID -> when {
                    buyScore >= 75 && tickUp && rsi < 74.0 -> "BUY"
                    sellScore >= 75 && tickDown && rsi > 26.0 -> "SELL"
                    else -> "WAIT"
                }

                ScalpStrategy.TURBO -> when {
                    ((prevEma9 <= prevEma21 && ema9 > ema21) || (ema9 > ema21 && tickUp)) &&
                    macdHist >= 0.0 && rsi in 48.0..70.0 -> "BUY"

                    ((prevEma9 >= prevEma21 && ema9 < ema21) || (ema9 < ema21 && tickDown)) &&
                    macdHist <= 0.0 && rsi in 30.0..52.0 -> "SELL"

                    else -> "WAIT"
                }

                ScalpStrategy.SNIPER -> when {
                    bbPercent <= 0.18 && rsi <= 36.0 && stochK <= 30.0 && stochK > stochD -> "BUY"
                    bbPercent >= 0.82 && rsi >= 64.0 && stochK >= 70.0 && stochK < stochD -> "SELL"
                    else -> "WAIT"
                }
            }

            val topScore = max(buyScore, sellScore)

            return ExnessSignal(
                symbol = currentSymbol,
                bid = cleanBid,
                ask = cleanAsk,
                spread = spread,
                ema9 = ema9,
                ema21 = ema21,
                rsi = rsi,
                stochK = stochK,
                stochD = stochD,
                bbUpper = bbUpper,
                bbLower = bbLower,
                bbPercent = bbPercent,
                macdHist = macdHist,
                atr = atr,
                confluenceScore = topScore,
                tickCount = count,
                minTicksRequired = minTicks,
                strategyName = currentStrategy.name,
                action = action
            )
        }
    }

    private fun calculateEMA(prices: List<Double>, period: Int): Double {
        if (prices.isEmpty()) return 0.0
        val p = max(1, min(period, prices.size))
        val k = 2.0 / (p + 1)
        var ema = prices.take(p).average()
        for (i in p until prices.size) {
            ema = prices[i] * k + ema * (1 - k)
        }
        return ema
    }

    private fun calculateRSI(prices: List<Double>, period: Int): Double {
        if (prices.size < 3) return 50.0
        val p = max(2, min(period, prices.size - 1))
        var gains = 0.0
        var losses = 0.0
        for (i in prices.size - p until prices.size) {
            val diff = prices[i] - prices[i - 1]
            if (diff > 0) gains += diff else losses += abs(diff)
        }
        if (losses == 0.0) return if (gains > 0.0) 95.0 else 50.0
        val rs = (gains / p) / (losses / p)
        return 100.0 - (100.0 / (1.0 + rs))
    }

    private fun calculateStochastic(bars: List<MicroBar>, fallbackPrices: List<Double>, period: Int): Pair<Double, Double> {
        val kHistory = mutableListOf<Double>()
        if (bars.size >= 4) {
            val window = min(period, bars.size)
            for (endIdx in max(2, bars.size - 3) until bars.size) {
                val startIdx = max(0, endIdx - window + 1)
                val slice = bars.subList(startIdx, endIdx + 1)
                val highest = slice.maxOf { it.high }
                val lowest = slice.minOf { it.low }
                val close = slice.last().close
                val k = if (highest > lowest) ((close - lowest) / (highest - lowest)) * 100.0 else 50.0
                kHistory.add(k)
            }
        } else {
            val slice = fallbackPrices.takeLast(min(period, fallbackPrices.size))
            val highest = slice.maxOrNull() ?: 0.0
            val lowest = slice.minOrNull() ?: 0.0
            val close = slice.lastOrNull() ?: 0.0
            val k = if (highest > lowest) ((close - lowest) / (highest - lowest)) * 100.0 else 50.0
            kHistory.add(k)
        }
        val currentK = kHistory.last()
        val currentD = kHistory.average()
        return Pair(currentK, currentD)
    }

    private data class BollingerResult(val upper: Double, val mid: Double, val lower: Double, val percentB: Double)

    private fun calculateBollinger(prices: List<Double>, period: Int, mult: Double): BollingerResult {
        val slice = prices.takeLast(max(2, period))
        val mean = slice.average()
        val variance = slice.sumOf { (it - mean) * (it - mean) } / slice.size
        val stdDev = sqrt(variance)
        val upper = mean + mult * stdDev
        val lower = mean - mult * stdDev
        val last = slice.last()
        val pctB = if (upper > lower) (last - lower) / (upper - lower) else 0.5
        return BollingerResult(upper, mean, lower, pctB.coerceIn(0.0, 1.0))
    }

    private fun calculateMACD(prices: List<Double>): Pair<Double, Double> {
        if (prices.size < 6) return Pair(0.0, 0.0)
        val macdSeries = mutableListOf<Double>()
        val start = max(4, prices.size - 12)
        for (i in start..prices.size) {
            val sub = prices.subList(0, i)
            val ema12 = calculateEMA(sub, min(12, sub.size))
            val ema26 = calculateEMA(sub, min(26, sub.size))
            macdSeries.add(ema12 - ema26)
        }
        val currentMacd = macdSeries.last()
        val signalLine = calculateEMA(macdSeries, min(9, macdSeries.size))
        val hist = currentMacd - signalLine

        val prevHist = if (macdSeries.size >= 2) {
            val prevMacd = macdSeries[macdSeries.size - 2]
            val prevSig = calculateEMA(macdSeries.dropLast(1), min(9, macdSeries.size - 1))
            prevMacd - prevSig
        } else hist

        return Pair(hist, prevHist)
    }

    private fun calculateATR(bars: List<MicroBar>, period: Int): Double {
        if (bars.size < 2) return 0.0
        val start = max(1, bars.size - period)
        var trSum = 0.0
        var count = 0
        for (i in start until bars.size) {
            val curr = bars[i]
            val prevClose = bars[i - 1].close
            val tr = max(curr.high - curr.low, max(abs(curr.high - prevClose), abs(curr.low - prevClose)))
            trSum += tr
            count++
        }
        return if (count > 0) trSum / count else 0.0
    }
}

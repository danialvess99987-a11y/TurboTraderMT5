package com.turbotrader.app

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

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

data class MicroBar(
    val open: Double,
    var high: Double,
    var low: Double,
    var close: Double,
    var ticks: Int
)

data class ExnessSignal(
    val symbol: String,
    val timeframe: String,
    val detectedLot: Double,
    val bid: Double,
    val ask: Double,
    val spread: Double,
    val ema9: Double,
    val ema21: Double,
    val ema50: Double,
    val rsi: Double,
    val stochK: Double,
    val stochD: Double,
    val bbPercent: Double,
    val macdHist: Double,
    val atr: Double,
    val regime: MarketRegime,
    val confidence: Int,
    val reasoning: String,
    val tickCount: Int,
    val minTicksRequired: Int,
    val action: String // "BUY", "SELL", "WAIT", "WARMING", "SPREAD_HIGH", "LOT_BLOCKED"
)

object TurboEngine {

    private val tickPrices = mutableListOf<Double>()
    private val bars = mutableListOf<MicroBar>()
    private var currentSymbol = "EXNESS MT5"
    private var currentTimeframe = "M5"
    private var outlierStreak = 0

    var brainMode: BrainMode = BrainMode.AUTONOMOUS
    var maxAllowedLot: Double = 0.05
    var minTicks: Int = 12

    fun reset() {
        synchronized(tickPrices) {
            tickPrices.clear()
            bars.clear()
            outlierStreak = 0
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

    fun onExnessTick(
        symbol: String?,
        timeframe: String?,
        detectedLot: Double,
        bid: Double,
        ask: Double
    ): ExnessSignal {
        if (!symbol.isNullOrBlank() && symbol != currentSymbol) {
            currentSymbol = symbol
            reset()
        }
        if (!timeframe.isNullOrBlank()) {
            currentTimeframe = timeframe
        }

        val cleanBid = if (bid > 0.0) bid else ask
        val cleanAsk = if (ask > 0.0) ask else bid
        val mid = (cleanBid + cleanAsk) / 2.0
        val spread = max(0.0, cleanAsk - cleanBid)

        synchronized(tickPrices) {
            // OCR xato raqam sakrashidan himoya (Median/Outlier Guard)
            if (tickPrices.size >= 3) {
                val lastValid = tickPrices.last()
                val jumpRatio = abs(mid - lastValid) / lastValid
                if (jumpRatio > 0.03) {
                    outlierStreak++
                    if (outlierStreak < 3) {
                        // Xato kadrni e'tiborsiz qoldiramiz
                        val fallback = Mt5AccessibilityService.latestSignal
                        if (fallback != null) return fallback
                    } else {
                        // Haqiqiy keskin o'zgarish tasdiqlandi
                        reset()
                    }
                } else {
                    outlierStreak = 0
                }
            }

            // Taymfreyimga qarab mikro-shamcha o'lchamini moslash
            val ticksPerBar = when (currentTimeframe) {
                "M1" -> 3
                "M5" -> 4
                else -> 5
            }

            if (tickPrices.isEmpty() || tickPrices.last() != mid) {
                tickPrices.add(mid)
                if (tickPrices.size > 360) {
                    tickPrices.removeAt(0)
                }

                if (bars.isEmpty() || bars.last().ticks >= ticksPerBar) {
                    bars.add(MicroBar(mid, mid, mid, mid, 1))
                    if (bars.size > 90) {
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
                    timeframe = currentTimeframe,
                    detectedLot = detectedLot,
                    bid = cleanBid,
                    ask = cleanAsk,
                    spread = spread,
                    ema9 = mid,
                    ema21 = mid,
                    ema50 = mid,
                    rsi = 50.0,
                    stochK = 50.0,
                    stochD = 50.0,
                    bbPercent = 0.5,
                    macdHist = 0.0,
                    atr = 0.0,
                    regime = MarketRegime.WARMING,
                    confidence = 0,
                    reasoning = "Bozor ritmi o‘rganilmoqda ($count/$minTicks tik)...",
                    tickCount = count,
                    minTicksRequired = minTicks,
                    action = "WARMING"
                )
            }

            // 8 ta indikator hisob-kitobi
            val ema9 = calculateEMA(tickPrices, 9)
            val ema21 = calculateEMA(tickPrices, min(21, count))
            val ema50 = calculateEMA(tickPrices, min(50, count))

            val prevPrices = tickPrices.dropLast(1)
            val prevEma9 = calculateEMA(prevPrices, 9)
            val prevEma21 = calculateEMA(prevPrices, min(21, prevPrices.size))

            val rsi = calculateRSI(tickPrices, min(14, count - 1))
            val prevRsi = calculateRSI(prevPrices, min(14, prevPrices.size - 1))

            val (stochK, stochD) = calculateStochastic(bars, tickPrices, 14)
            val (bbPercent, bbBandwidth) = calculateBollinger(tickPrices, min(20, count), 2.0)
            val (macdHist, prevMacdHist) = calculateMACD(tickPrices)
            val atr = calculateATR(bars, 14)

            // 1. Lot xavfsizlik tekshiruvi
            if (detectedLot > 0.0 && detectedLot > maxAllowedLot) {
                return ExnessSignal(
                    symbol = currentSymbol,
                    timeframe = currentTimeframe,
                    detectedLot = detectedLot,
                    bid = cleanBid,
                    ask = cleanAsk,
                    spread = spread,
                    ema9 = ema9,
                    ema21 = ema21,
                    ema50 = ema50,
                    rsi = rsi,
                    stochK = stochK,
                    stochD = stochD,
                    bbPercent = bbPercent,
                    macdHist = macdHist,
                    atr = atr,
                    regime = MarketRegime.VOLATILE_DANGER,
                    confidence = 0,
                    reasoning = "XAVF: MT5 lot ($detectedLot) limitdan ($maxAllowedLot) katta!",
                    tickCount = count,
                    minTicksRequired = minTicks,
                    action = "LOT_BLOCKED"
                )
            }

            // 2. Spread himoya filtri
            if (atr > 0.0 && spread > atr * 2.8 && bars.size >= 8) {
                return ExnessSignal(
                    symbol = currentSymbol,
                    timeframe = currentTimeframe,
                    detectedLot = detectedLot,
                    bid = cleanBid,
                    ask = cleanAsk,
                    spread = spread,
                    ema9 = ema9,
                    ema21 = ema21,
                    ema50 = ema50,
                    rsi = rsi,
                    stochK = stochK,
                    stochD = stochD,
                    bbPercent = bbPercent,
                    macdHist = macdHist,
                    atr = atr,
                    regime = MarketRegime.VOLATILE_DANGER,
                    confidence = 0,
                    reasoning = "Himoya: Exness spredi kengaygan, kutilmoqda...",
                    tickCount = count,
                    minTicksRequired = minTicks,
                    action = "SPREAD_HIGH"
                )
            }

            // 3. Bozor rejimini ongli aniqlash (Trend vs Flet)
            val emaGap = abs(ema9 - ema21)
            val trendThreshold = if (atr > 0.0) atr * 0.35 else mid * 0.00015
            val regime = when {
                ema9 > ema21 && ema21 >= ema50 && emaGap >= trendThreshold -> MarketRegime.STRONG_UP
                ema9 < ema21 && ema21 <= ema50 && emaGap >= trendThreshold -> MarketRegime.STRONG_DOWN
                bbBandwidth < 0.0015 || emaGap < trendThreshold -> MarketRegime.RANGING
                ema9 > ema21 -> MarketRegime.STRONG_UP
                else -> MarketRegime.STRONG_DOWN
            }

            // Oxirgi 3 tik momentumi
            val p1 = tickPrices[count - 3]
            val p2 = tickPrices[count - 2]
            val p3 = tickPrices[count - 1]
            val tickUp = p3 > p2 && p2 >= p1
            val tickDown = p3 < p2 && p2 <= p1

            // 4. Vaznli ishonch ballari (0..100%)
            var buyScore = 0
            var sellScore = 0
            val buyReasons = mutableListOf<String>()
            val sellReasons = mutableListOf<String>()

            // EMA 9/21/50 (25 ball)
            if (ema9 > ema21) {
                buyScore += if (mid > ema50) 25 else 18
                buyReasons.add("EMA9>21")
            } else if (ema9 < ema21) {
                sellScore += if (mid < ema50) 25 else 18
                sellReasons.add("EMA9<21")
            }

            // MACD Impuls (20 ball)
            if (macdHist > 0.0 && macdHist >= prevMacdHist) {
                buyScore += 20
                buyReasons.add("MACD+")
            } else if (macdHist < 0.0 && macdHist <= prevMacdHist) {
                sellScore += 20
                sellReasons.add("MACD-")
            }

            // RSI va uning yo'nalishi (20 ball)
            if ((rsi in 48.0..68.0 && rsi >= prevRsi) || rsi <= 28.0) {
                buyScore += 20
                buyReasons.add(String.format(Locale.US, "RSI %.0f", rsi))
            }
            if ((rsi in 32.0..52.0 && rsi <= prevRsi) || rsi >= 72.0) {
                sellScore += 20
                sellReasons.add(String.format(Locale.US, "RSI %.0f", rsi))
            }

            // Stochastic %K / %D (20 ball)
            if (stochK > stochD && stochK < 80.0) {
                buyScore += 20
                buyReasons.add("Stoch▲")
            } else if (stochK < stochD && stochK > 20.0) {
                sellScore += 20
                sellReasons.add("Stoch▼")
            }

            // Bollinger Bands + Tik impulsi (15 ball)
            if ((bbPercent <= 0.25 && tickUp) || (tickUp && bbPercent < 0.85)) {
                buyScore += 15
                buyReasons.add("Impuls▲")
            }
            if ((bbPercent >= 0.75 && tickDown) || (tickDown && bbPercent > 0.15)) {
                sellScore += 15
                sellReasons.add("Impuls▼")
            }

            // 5. Tanlangan strategiya yoki Ongli Avto-rejim bo'yicha qaror
            val effectiveStrategy = when (brainMode) {
                BrainMode.AUTONOMOUS, BrainMode.SIGNAL_ONLY -> {
                    if (regime == MarketRegime.RANGING) BrainMode.SNIPER_REVERSAL else BrainMode.TREND_HUNTER
                }
                else -> brainMode
            }

            val rawDecision = when (effectiveStrategy) {
                BrainMode.TREND_HUNTER -> when {
                    buyScore >= 75 && tickUp && bbPercent < 0.92 && rsi < 72.0 -> "BUY"
                    sellScore >= 75 && tickDown && bbPercent > 0.08 && rsi > 28.0 -> "SELL"
                    else -> "WAIT"
                }
                BrainMode.SNIPER_REVERSAL -> when {
                    bbPercent <= 0.20 && rsi <= 36.0 && stochK <= 32.0 && stochK > stochD -> "BUY"
                    bbPercent >= 0.80 && rsi >= 64.0 && stochK >= 68.0 && stochK < stochD -> "SELL"
                    else -> "WAIT"
                }
                else -> "WAIT"
            }

            val topScore = max(buyScore, sellScore)
            val reasonText = when {
                rawDecision == "BUY" -> "BUY (${topScore}%): ${buyReasons.joinToString("+")}"
                rawDecision == "SELL" -> "SELL (${topScore}%): ${sellReasons.joinToString("+")}"
                buyScore > sellScore -> "Kuzatuv ▲ (${buyScore}%): ${buyReasons.joinToString("+")}"
                sellScore > buyScore -> "Kuzatuv ▼ (${sellScore}%): ${sellReasons.joinToString("+")}"
                else -> "Muvozanat: aniq impuls kutilmoqda"
            }

            return ExnessSignal(
                symbol = currentSymbol,
                timeframe = currentTimeframe,
                detectedLot = detectedLot,
                bid = cleanBid,
                ask = cleanAsk,
                spread = spread,
                ema9 = ema9,
                ema21 = ema21,
                ema50 = ema50,
                rsi = rsi,
                stochK = stochK,
                stochD = stochD,
                bbPercent = bbPercent,
                macdHist = macdHist,
                atr = atr,
                regime = regime,
                confidence = topScore,
                reasoning = reasonText,
                tickCount = count,
                minTicksRequired = minTicks,
                action = rawDecision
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
        return Pair(kHistory.last(), kHistory.average())
    }

    private fun calculateBollinger(prices: List<Double>, period: Int, mult: Double): Pair<Double, Double> {
        val slice = prices.takeLast(max(2, period))
        val mean = slice.average()
        val variance = slice.sumOf { (it - mean) * (it - mean) } / slice.size
        val stdDev = sqrt(variance)
        val upper = mean + mult * stdDev
        val lower = mean - mult * stdDev
        val last = slice.last()
        val pctB = if (upper > lower) ((last - lower) / (upper - lower)).coerceIn(0.0, 1.0) else 0.5
        val bandwidth = if (mean > 0.0) (upper - lower) / mean else 0.0
        return Pair(pctB, bandwidth)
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

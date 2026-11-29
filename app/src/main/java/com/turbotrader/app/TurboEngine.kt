package com.turbotrader.app

import kotlin.math.abs

data class ExnessSignal(
    val symbol: String,
    val bid: Double,
    val ask: Double,
    val emaFast: Double,
    val emaSlow: Double,
    val rsi: Double,
    val tickCount: Int,
    val minTicksRequired: Int,
    val action: String // "BUY", "SELL", "WAIT", "WARMING"
)

object TurboEngine {

    private val priceHistory = mutableListOf<Double>()
    private var currentSymbol = "EXNESS MT5"
    var minTicks = 15

    fun reset() {
        synchronized(priceHistory) {
            priceHistory.clear()
        }
    }

    fun onExnessTick(symbol: String?, bid: Double, ask: Double): ExnessSignal {
        if (!symbol.isNullOrBlank() && symbol != currentSymbol) {
            currentSymbol = symbol
            reset()
        }

        val midPrice = if (bid > 0.0 && ask > 0.0) (bid + ask) / 2.0 else maxOf(bid, ask)

        synchronized(priceHistory) {
            if (priceHistory.isEmpty() || priceHistory.last() != midPrice) {
                priceHistory.add(midPrice)
                if (priceHistory.size > 120) {
                    priceHistory.removeAt(0)
                }
            }

            val count = priceHistory.size
            if (count < minTicks) {
                return ExnessSignal(
                    symbol = currentSymbol,
                    bid = bid,
                    ask = ask,
                    emaFast = midPrice,
                    emaSlow = midPrice,
                    rsi = 50.0,
                    tickCount = count,
                    minTicksRequired = minTicks,
                    action = "WARMING"
                )
            }

            val ema9 = calculateEMA(priceHistory, 9)
            val ema21 = calculateEMA(priceHistory, minOf(21, count))
            val prevList = priceHistory.dropLast(1)
            val prevEma9 = calculateEMA(prevList, 9)
            val prevEma21 = calculateEMA(prevList, minOf(21, prevList.size))
            val rsi = calculateRSI(priceHistory, minOf(14, count - 1))

            // Momentum: oxirgi 3 ta narx ketma-ket bir tomonga yurganini tekshirish
            val p1 = priceHistory[count - 3]
            val p2 = priceHistory[count - 2]
            val p3 = priceHistory[count - 1]
            val rising = p3 > p2 && p2 >= p1
            val falling = p3 < p2 && p2 <= p1

            val action = when {
                (prevEma9 <= prevEma21 && ema9 > ema21 && rsi in 48.0..72.0) ||
                (ema9 > ema21 && rising && rsi in 55.0..70.0) -> "BUY"

                (prevEma9 >= prevEma21 && ema9 < ema21 && rsi in 28.0..52.0) ||
                (ema9 < ema21 && falling && rsi in 30.0..45.0) -> "SELL"

                else -> "WAIT"
            }

            return ExnessSignal(
                symbol = currentSymbol,
                bid = bid,
                ask = ask,
                emaFast = ema9,
                emaSlow = ema21,
                rsi = rsi,
                tickCount = count,
                minTicksRequired = minTicks,
                action = action
            )
        }
    }

    private fun calculateEMA(prices: List<Double>, period: Int): Double {
        if (prices.isEmpty()) return 0.0
        val p = maxOf(1, minOf(period, prices.size))
        val k = 2.0 / (p + 1)
        var ema = prices.take(p).average()
        for (i in p until prices.size) {
            ema = prices[i] * k + ema * (1 - k)
        }
        return ema
    }

    private fun calculateRSI(prices: List<Double>, period: Int): Double {
        if (prices.size < 3) return 50.0
        val p = maxOf(2, minOf(period, prices.size - 1))
        var gains = 0.0
        var losses = 0.0
        for (i in prices.size - p until prices.size) {
            val diff = prices[i] - prices[i - 1]
            if (diff > 0) gains += diff else losses += abs(diff)
        }
        if (losses == 0.0) return 100.0
        val rs = (gains / p) / (losses / p)
        return 100.0 - (100.0 / (1.0 + rs))
    }
}

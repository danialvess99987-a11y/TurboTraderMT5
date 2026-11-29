package com.turbotrader.app

import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

data class MarketSignal(
    val symbol: String,
    val price: Double,
    val emaFast: Double,
    val emaSlow: Double,
    val rsi: Double,
    val action: String
)

object TurboEngine {

    fun analyze(symbol: String, interval: String = "1m"): MarketSignal {
        val url = URL("https://api.binance.com/api/v3/klines?symbol=$symbol&interval=$interval&limit=60")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000

        val response = conn.inputStream.bufferedReader().use { it.readText() }
        val jsonArray = JSONArray(response)
        val closes = mutableListOf<Double>()

        for (i in 0 until jsonArray.length()) {
            val candle = jsonArray.getJSONArray(i)
            closes.add(candle.getString(4).toDouble())
        }

        val price = closes.last()
        val ema9 = calculateEMA(closes, 9)
        val ema21 = calculateEMA(closes, 21)
        val prevEma9 = calculateEMA(closes.dropLast(1), 9)
        val prevEma21 = calculateEMA(closes.dropLast(1), 21)
        val rsi = calculateRSI(closes, 14)

        val action = when {
            prevEma9 <= prevEma21 && ema9 > ema21 && rsi in 48.0..68.0 -> "BUY"
            prevEma9 >= prevEma21 && ema9 < ema21 && rsi in 32.0..52.0 -> "SELL"
            else -> "WAIT"
        }

        return MarketSignal(symbol, price, ema9, ema21, rsi, action)
    }

    private fun calculateEMA(prices: List<Double>, period: Int): Double {
        val k = 2.0 / (period + 1)
        var ema = prices.take(period).average()
        for (i in period until prices.size) {
            ema = prices[i] * k + ema * (1 - k)
        }
        return ema
    }

    private fun calculateRSI(prices: List<Double>, period: Int): Double {
        var gains = 0.0
        var losses = 0.0
        for (i in prices.size - period until prices.size) {
            val diff = prices[i] - prices[i - 1]
            if (diff > 0) gains += diff else losses += abs(diff)
        }
        if (losses == 0.0) return 100.0
        val rs = (gains / period) / (losses / period)
        return 100.0 - (100.0 / (1.0 + rs))
    }
}

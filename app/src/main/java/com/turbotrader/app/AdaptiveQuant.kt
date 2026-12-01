package com.turbotrader.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** Deterministic coordination; scores are ordinal, not probabilities. */
object QuantCoordinator {
    enum class Route { LOCAL, WAIT_SIGNAL, SWITCH_ASSET, WAIT_DIRECTION, MANAGE_POSITIONS }
    data class Candidate(val base: String, val direction: String, val score: Int)
    fun side(value: String): String? = when {
        value.startsWith("BUY") -> "BUY"
        value.startsWith("SELL") -> "SELL"
        else -> null
    }
    fun route(autoSwitch: Boolean, current: String, candidate: Candidate?, localAction: String,
              positionsOpen: Boolean, waitUntilClosed: Boolean): Route {
        if (positionsOpen && waitUntilClosed) return Route.MANAGE_POSITIONS
        if (!autoSwitch) return Route.LOCAL
        if (candidate == null || candidate.score < 74 || side(candidate.direction) == null) return Route.WAIT_SIGNAL
        if (candidate.base != current) return Route.SWITCH_ASSET
        if (side(localAction) != side(candidate.direction)) return Route.WAIT_DIRECTION
        return Route.LOCAL
    }
}

/** Research engine on completed reference-feed bars, never a broker fill or a live forecast. */
object AdaptiveResearch {
    data class Bar(val timeMs: Long, val open: Double, val high: Double, val low: Double, val close: Double)
    enum class Strategy { TREND, MOMENTUM, BREAKOUT, REVERSION }
    data class Vote(val strategy: Strategy, val side: Int)
    data class Result(val trades: Int, val wins: Int, val netBps: Double, val maxDrawdownBps: Double,
                      val profitFactor: Double?)
    fun valid(bars: List<Bar>): Boolean = bars.isNotEmpty() && bars.all {
        it.timeMs > 0 && it.open.isFinite() && it.open>0 && it.high.isFinite() && it.high>0 &&
        it.low.isFinite() && it.low>0 && it.close.isFinite() && it.close>0 &&
        it.high >= max(it.open,it.close) && it.low <= minOf(it.open,it.close) && it.high >= it.low
    } && (1 until bars.size).all { bars[it].timeMs - bars[it-1].timeMs == 300_000L }

    // For index i, all inputs stop at the close of i. Entry occurs at i+1 open.
    fun votes(bars: List<Bar>, i: Int): List<Vote> {
        if (i < 20 || i >= bars.size) return emptyList()
        val c = bars[i].close
        val fast = (i-4..i).sumOf { bars[it].close } / 5
        val slow = (i-19..i).sumOf { bars[it].close } / 20
        val prior = bars.subList(i-20,i)
        val high = prior.maxOf { it.high }
        val low = prior.minOf { it.low }
        val sd = sqrt((i-19..i).sumOf { (bars[it].close-slow)*(bars[it].close-slow) } / 20)
        val atr = (i-13..i).sumOf { j ->
            max(bars[j].high-bars[j].low,max(abs(bars[j].high-bars[j-1].close),abs(bars[j].low-bars[j-1].close)))
        } / 14
        if (atr <= 0.0 || !atr.isFinite()) return emptyList()
        val trend = if (fast-slow > atr*0.3) 1 else if (slow-fast > atr*0.3) -1 else 0
        val change = c-bars[i-3].close
        val impulse = if (change > atr) 1 else if (change < -atr) -1 else 0
        val breakout = if (c > high) 1 else if (c < low) -1 else 0
        val reversal = if (abs(fast-slow) < atr*0.3 && sd > 0) {
            if (c < slow-1.5*sd && c > bars[i-1].close) 1
            else if (c > slow+1.5*sd && c < bars[i-1].close) -1 else 0
        } else 0
        return listOf(Vote(Strategy.TREND,trend),Vote(Strategy.MOMENTUM,impulse),
            Vote(Strategy.BREAKOUT,breakout),Vote(Strategy.REVERSION,reversal))
    }
    // Fixed one-bar horizon, non-overlapping positions, explicit all-in round-trip cost.
    // Percentage returns are not account-dollar basket TP/SL.
    fun backtest(bars: List<Bar>, strategy: Strategy, costBps: Double, startIndex: Int = 20): Result? {
        if (bars.size < 22 || !valid(bars) || !costBps.isFinite() || costBps < 0) return null
        var trades=0; var wins=0; var net=0.0; var peak=0.0; var drawdown=0.0
        var gains=0.0; var losses=0.0
        for (i in max(20,startIndex)..bars.lastIndex-1) {
            val side=votes(bars,i).firstOrNull { it.strategy == strategy }?.side ?: 0
            if(side==0) continue
            val next=bars[i+1]
            val pnl=side*(next.close-next.open)/next.open*10_000-costBps
            trades++; net+=pnl
            if(pnl>0){ wins++; gains+=pnl } else losses-=pnl
            peak=max(peak,net); drawdown=max(drawdown,peak-net)
        }
        return Result(trades,wins,net,drawdown,if(losses>0) gains/losses else null)
    }
}

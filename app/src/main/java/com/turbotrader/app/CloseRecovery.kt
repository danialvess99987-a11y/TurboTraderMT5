package com.turbotrader.app

import kotlin.math.abs

/** Bounded navigation verification; no changes to the strategy or basket thresholds. */
object CloseRecovery {
    fun captureInterval(fast:Boolean):Long = if(fast) 40L else 400L
    fun exactLabel(raw:String,labels:List<String>):Boolean {
        val normalized=raw.trim().trimEnd(':').trim()
        return labels.any { normalized.equals(it,ignoreCase=true) }
    }
    fun stageTimeout(postClose:Boolean):Long = if(postClose) 20_000L else 10_000L
    fun emptyTrade(hasRows:Boolean,pnl:Double?,hasMarginLabel:Boolean,balance:Double?,equity:Double?,margin:Double?):Boolean {
        if(hasRows || (pnl != null && (!pnl.isFinite() || abs(pnl) > 0.000001))) return false
        if(margin != null && (!margin.isFinite() || abs(margin) >= 0.005)) return false
        val balanced = balance != null && equity != null && balance.isFinite() && equity.isFinite() &&
            abs(balance-equity) < 0.005
        if(balance != null && equity != null && !balanced) return false
        // Explicit zero floating P/L is not proof by itself: an open position may break even.
        if(pnl != null) return balanced && margin != null && margin.isFinite() && abs(margin) < 0.005
        return hasMarginLabel || (balanced && (margin == null || (margin.isFinite() && abs(margin) < 0.005)))
    }
    fun nextEmptyCount(previous:Int,empty:Boolean):Int = if(empty) (previous+1).coerceAtMost(2) else 0
    fun canRetry(lastTap:Long,now:Long,attempts:Int):Boolean =
        attempts in 0..3 && (lastTap == 0L || now-lastTap >= 500L)
}

/** Bounded diagnostic, not a benchmark or an execution latency promise. */
class FrameLatency {
    private val times = ArrayDeque<Long>()
    @Synchronized fun record(ms:Long) {
        if(ms < 0) return
        if(times.size >= 120) times.removeFirst()
        times.addLast(ms)
    }
    @Synchronized fun summary():String {
        if(times.isEmpty()) return "OCR: namuna yo‘q"
        val sorted=times.sorted()
        fun percentile(p:Double):Long = sorted[(kotlin.math.ceil(p*sorted.size).toInt()-1).coerceIn(0,sorted.lastIndex)]
        return "OCR: n=${sorted.size} p50=${percentile(0.5)}ms p95=${percentile(0.95)}ms"
    }
}

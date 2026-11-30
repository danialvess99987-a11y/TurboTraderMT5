package com.turbotrader.app

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Reference-feed research only. Select on training, test only the selected strategy
 * on a later holdout. One-bar returns, not MT5 fills or dollar basket TP/SL.
 */
object ProfitResearch {
    const val BASE_COST_BPS = 5.0
    const val STRESS_COST_BPS = 10.0
    const val MIN_BARS = 240
    const val MIN_TRADES = 30
    data class Stats(val count:Int,val mean:Double,val factor:Double?,val drawdown:Double,val lowerMean:Double)
    data class Evidence(val strategy:AdaptiveResearch.Strategy,val side:Int,val train:Stats,val holdout:Stats,
                        val stress:Stats,val completedAt:Long) {
        val stressMeanBps get() = stress.mean
        fun summary():String = java.lang.String.format(java.util.Locale.US,
            "%s n=%d PF=%s net=%.2fbp | stress=%.2fbp",
            strategy.name,holdout.count,holdout.factor?.let { java.lang.String.format(java.util.Locale.US,"%.2f",it) } ?: "N/A",
            holdout.mean,stress.mean)
    }
    private fun validBar(b:AdaptiveResearch.Bar):Boolean =
        b.timeMs>0 && listOf(b.open,b.high,b.low,b.close).all { it.isFinite() && it>0 } &&
        b.high>=max(b.open,b.close) && b.low<=minOf(b.open,b.close)
    // No invented bars across market closures, malformed data or missing intervals.
    private fun contiguous(b:List<AdaptiveResearch.Bar>,i:Int,end:Int):Boolean {
        if(i<20 || end>=b.size) return false
        for(j in i-20..end) {
            if(!validBar(b[j])) return false
            if(j>i-20 && b[j].timeMs-b[j-1].timeMs!=300_000L) return false
        }
        return true
    }
    fun stats(gross:List<Double>,cost:Double):Stats? {
        if(gross.isEmpty() || !cost.isFinite() || cost<0 || gross.any{!it.isFinite()})return null
        val xs=gross.map{it-cost}
        val mean=xs.average()
        val gains=xs.filter{it>0}.sum()
        val loss=-xs.filter{it<0}.sum()
        var total=0.0;var peak=0.0;var dd=0.0
        for(x in xs){total+=x;peak=max(peak,total);dd=max(dd,peak-total)}
        val variance=if(xs.size>1) xs.sumOf{(it-mean)*(it-mean)}/(xs.size-1) else 0.0
        return Stats(xs.size,mean,if(loss>0)gains/loss else null,dd,mean-1.96*sqrt(variance/xs.size))
    }
    private fun passes(s:Stats):Boolean = s.count>=MIN_TRADES && s.mean>0 && s.lowerMean>0 &&
        (s.factor==null || s.factor>=1.20)
    fun evaluate(input:List<AdaptiveResearch.Bar>,observed:Long):Evidence? {
        val b=input.takeLast(1500)
        if(b.size<MIN_BARS || observed<=0 || b.last().timeMs+300_000L>observed ||
            observed-b.last().timeMs>600_000L || b.zipWithNext().any{(x,y)->y.timeMs<=x.timeMs})return null
        if(!contiguous(b,b.lastIndex,b.lastIndex))return null
        val cut=b.size*2/3
        val train=AdaptiveResearch.Strategy.values().associateWith{mutableListOf<Double>()}
        val test=AdaptiveResearch.Strategy.values().associateWith{mutableListOf<Double>()}
        for(i in 20 until b.lastIndex){
            if(!contiguous(b,i,i+1))continue
            // Training exit must precede first holdout bar; purge the boundary trade.
            val map=if(i+1<cut)train else if(i>=cut)test else continue
            val next=b[i+1]
            for(v in AdaptiveResearch.votes(b,i)) if(v.side!=0)
                map.getValue(v.strategy).add(v.side*(next.close-next.open)/next.open*10_000)
        }
        val selected=train.mapNotNull{(k,v)->stats(v,BASE_COST_BPS)?.takeIf(::passes)?.let{k to it}}
            .maxWithOrNull(compareBy<Pair<AdaptiveResearch.Strategy,Stats>>{it.second.lowerMean}.thenBy{-it.second.drawdown})
            ?:return null
        val hold=stats(test.getValue(selected.first),BASE_COST_BPS)?.takeIf(::passes)?:return null
        val stress=stats(test.getValue(selected.first),STRESS_COST_BPS)?.takeIf(::passes)?:return null
        val direction=AdaptiveResearch.votes(b,b.lastIndex).firstOrNull{it.strategy==selected.first}?.side?:0
        if(direction==0)return null
        return Evidence(selected.first,direction,selected.second,hold,stress,b.last().timeMs+300_000L)
    }
    fun agrees(e:Evidence?,direction:String?,spreadBps:Double):Boolean =
        e!=null && spreadBps.isFinite() && spreadBps>=0 && spreadBps<=STRESS_COST_BPS &&
            ((e.side==1 && direction=="BUY") || (e.side==-1 && direction=="SELL"))
}

package com.turbotrader.app

import com.tictactec.ta.lib.Core
import com.tictactec.ta.lib.MInteger
import com.tictactec.ta.lib.RetCode
import org.ta4j.core.BaseBarSeriesBuilder
import org.ta4j.core.indicators.EMAIndicator
import org.ta4j.core.indicators.helpers.ClosePriceIndicator
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.Duration
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Bounded shadow research. No Accessibility, trading, settings, order or close calls.
 * External reference candles only, not broker fills. Research estimates are not signals.
 */
object InstitutionalLab {
    data class Feature(val emaGap:Double,val rsi:Double,val atrBps:Double,val momentum:Double,
                       val breakout:Int,val higherTrend:Int)
    data class Sample(val index:Int,val feature:Feature,val nextReturnBps:Double)
    data class Rule(val family:String,val threshold:Double,val side:(Feature)->Int)
    data class Report(val name:String,val candidates:Int,val validation:ProfitResearch.Stats,
                      val test:ProfitResearch.Stats,val stress:ProfitResearch.Stats) {
        fun display():String=String.format(Locale.US,
            "X LAB (sinov): %s | %d variant | n=%d | PF=%s | net %.2fbp | stress %.2fbp",
            name,candidates,test.count,test.factor?.let{String.format(Locale.US,"%.2f",it)}?:"N/A",test.mean,stress.mean)
    }
    private data class Cache(val last:Long,val report:String)
    private val cache=ConcurrentHashMap<String,Cache>()
    private fun valid(b:AdaptiveResearch.Bar)=b.timeMs>0 &&
        listOf(b.open,b.high,b.low,b.close).all{it.isFinite()&&it>0} &&
        b.high>=max(b.open,b.close)&&b.low<=minOf(b.open,b.close)
    /** Split on gaps; no backfilling missing or closed-market intervals. */
    private fun segments(b:List<AdaptiveResearch.Bar>):List<Pair<Int,List<AdaptiveResearch.Bar>>> {
        val out=mutableListOf<Pair<Int,List<AdaptiveResearch.Bar>>>()
        var start=0
        for(i in b.indices) {
            if(!valid(b[i]) || (i>start && b[i].timeMs-b[i-1].timeMs!=300_000L)){
                if(i>start)out.add(start to b.subList(start,i))
                start=if(valid(b[i])) i else i+1
            }
        }
        if(start<b.size)out.add(start to b.subList(start,b.size))
        return out
    }
    /** Actual library calls: TA-Lib RSI/ATR and Ta4j EMA. All features causal. */
    fun samples(b:List<AdaptiveResearch.Bar>):List<Sample> {
        val result=mutableListOf<Sample>()
        for((offset,seg) in segments(b)){
            if(seg.size<62)continue
            val close=seg.map{it.close}.toDoubleArray()
            val high=seg.map{it.high}.toDoubleArray()
            val low=seg.map{it.low}.toDoubleArray()
            val rsi=DoubleArray(seg.size);val atr=DoubleArray(seg.size)
            val rb=MInteger();val rn=MInteger();val ab=MInteger();val an=MInteger()
            val core=Core()
            if(core.rsi(0,seg.lastIndex,close,14,rb,rn,rsi)!=RetCode.Success)continue
            if(core.atr(0,seg.lastIndex,high,low,close,14,ab,an,atr)!=RetCode.Success)continue
            val series=BaseBarSeriesBuilder().withName("reference").build()
            for(bar in seg)series.addBar(Duration.ofMinutes(5),ZonedDateTime.ofInstant(Instant.ofEpochMilli(bar.timeMs+300_000L),ZoneOffset.UTC),
                bar.open,bar.high,bar.low,bar.close,0.0)
            val cp=ClosePriceIndicator(series)
            val fast=EMAIndicator(cp,9);val slow=EMAIndicator(cp,26)
            for(i in 60 until seg.lastIndex){
                if(i-rb.value !in 0 until rn.value || i-ab.value !in 0 until an.value)continue
                val c=close[i]
                val gap=(fast.getValue(i).doubleValue()-slow.getValue(i).doubleValue())/c*10_000
                val atrBps=atr[i-ab.value]/c*10_000
                val r=rsi[i-rb.value]
                val mom=(c/close[i-3]-1)*10_000
                val prior=seg.subList(i-20,i)
                val breakSide=if(c>prior.maxOf{it.high})1 else if(c<prior.minOf{it.low})-1 else 0
                // 60-minute movement proxy from twelve completed M5 bars, not an H1 order book.
                val trend=if(c>close[i-12])1 else if(c<close[i-12])-1 else 0
                val ret=(seg[i+1].close/seg[i+1].open-1)*10_000
                if(listOf(gap,atrBps,r,mom,ret).all{it.isFinite()} && atrBps>0)
                    result.add(Sample(offset+i,Feature(gap,r,atrBps,mom,breakSide,trend),ret))
            }
        }
        return result
    }
    private fun sign(x:Double)=if(x>0)1 else if(x<0)-1 else 0
    fun rules():List<Rule> {
        val out=mutableListOf<Rule>()
        for(k in listOf(0.15,0.3,0.5,0.75)){
            out.add(Rule("EMA",k){f->if(abs(f.emaGap)>k*f.atrBps)sign(f.emaGap) else 0})
            out.add(Rule("MOM",k){f->if(abs(f.momentum)>k*f.atrBps)sign(f.momentum) else 0})
            out.add(Rule("BREAK",k){f->if(abs(f.momentum)>k*f.atrBps && f.breakout==f.higherTrend)f.breakout else 0})
        }
        for(k in listOf(20.0,25.0,30.0,35.0)){
            out.add(Rule("RSI",k){f->if(abs(f.emaGap)>0.5*f.atrBps)0 else if(f.rsi<k)1 else if(f.rsi>100-k)-1 else 0})
        }
        return out
    }
    private fun returns(s:List<Sample>,r:Rule)=s.mapNotNull{v->r.side(v.feature).takeIf{it!=0}?.let{it*v.nextReturnBps}}
    private fun good(s:ProfitResearch.Stats?)=s!=null && s.count>=30 && s.mean>0 && s.lowerMean>0 &&
        (s.factor==null || s.factor>=1.2)
    /** Tune on train only; validate one finalist, then evaluate untouched last block. */
    fun evaluate(b:List<AdaptiveResearch.Bar>):Report? {
        if(b.size<360 || b.zipWithNext().any{(a,c)->a.timeMs>=c.timeMs})return null
        val samples=samples(b)
        val cut1=b.size/2;val cut2=b.size*3/4
        val train=samples.filter{it.index+1<cut1}
        val validation=samples.filter{it.index>=cut1 && it.index+1<cut2}
        val test=samples.filter{it.index>=cut2}
        val rules=rules()
        val finalist=rules.mapNotNull{r->ProfitResearch.stats(returns(train,r),5.0)
            ?.takeIf{good(it)}?.let{r to it}}
            .maxByOrNull{it.second.lowerMean}?.first?:return null
        val v=ProfitResearch.stats(returns(validation,finalist),5.0)?.takeIf{good(it)}?:return null
        val gross=returns(test,finalist)
        val t=ProfitResearch.stats(gross,5.0)?:return null
        val stress=ProfitResearch.stats(gross,10.0)?:return null
        if(!good(t)||!good(stress))return null
        return Report("${finalist.family}-${finalist.threshold}",rules.size,v,t,stress)
    }
    /** Per-asset, completed-bar cache; failure affects the report only, never existing trading. */
    fun cachedReport(base:String,bars:List<AdaptiveResearch.Bar>,observed:Long):String {
        val completed=bars.filter{it.timeMs+300_000L<=observed}.takeLast(1500)
        val last=completed.lastOrNull()?.timeMs?:return "X LAB: tarix yo‘q"
        if(observed-last>600_000L)return "X LAB: tarix eskirgan"
        cache[base]?.takeIf{it.last==last}?.let{return it.report}
        val report=try{
            evaluate(completed)?.display()?:"X LAB (16 variant): mustaqil sinovda dalil yetarli emas"
        }catch(e:Exception){"X LAB: tahlil xatosi ${e.javaClass.simpleName}"}
        catch(e:LinkageError){"X LAB: kutubxona mos emas"}
        cache[base]=Cache(last,report)
        return report
    }
}

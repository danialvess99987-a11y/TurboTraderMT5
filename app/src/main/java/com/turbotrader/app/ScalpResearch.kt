package com.turbotrader.app

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

/**
 * Predeclared M5/M15 hypotheses. No indicator-vote pileup; select one setup on early
 * data, then reject unless both later disjoint blocks clear stressed costs.
 * Reference next-bar return is not actual MT5 basket P&L. Observation only.
 */
object ScalpResearch {
    const val COST_BPS=10.0
    const val MIN_BARS=600
    const val MIN_BLOCK_TRADES=20
    private const val STEP=300_000L
    enum class Setup { TREND_PULLBACK, BREAKOUT, RANGE_REVERSION, EFFICIENT_TREND, STRICT_BREAKOUT, VOLATILITY_BREAKOUT, SESSION_BREAKOUT, MACD_MOMENTUM, RSI_RECOVERY }
    data class Stats(val n:Int,val mean:Double,val lower:Double,val pf:Double,val drawdown:Double)
    data class Evidence(val setup:Setup,val side:Int,val train:Stats,val validation:Stats,val holdout:Stats,val at:Long){
        val worstLower get()=min(validation.lower,holdout.lower)
        fun summary()=String.format(Locale.US,"%s %s | n=%d/%d | PF=%.2f/%.2f | net=%.2f/%.2fbp @10bp",
            setup.name,if(side==1)"BUY" else "SELL",validation.n,holdout.n,
            validation.pf,holdout.pf,validation.mean,holdout.mean)
    }
    private data class Cache(val last:Long,val size:Int,val result:Evidence?)
    private val cache=ConcurrentHashMap<String,Cache>()
    fun cached(key:String,input:List<AdaptiveResearch.Bar>,observed:Long):Evidence?{
        val b=input.filter{it.timeMs+STEP<=observed}.takeLast(1500)
        val last=b.lastOrNull()?.timeMs?:return null
        if(observed-last !in STEP..2*STEP)return null
        val c=cache[key]
        if(c!=null&&c.last==last&&c.size==b.size)return c.result
        val result=evaluate(b,observed)
        cache[key]=Cache(last,b.size,result)
        return result
    }
    fun stats(gross:List<Double>,cost:Double=COST_BPS):Stats?{
        if(gross.size<2||gross.any{!it.isFinite()}||!cost.isFinite()||cost<0)return null
        val net=gross.map{it-cost}
        val mean=net.average()
        val wins=net.filter{it>0}.sum();val loss=-net.filter{it<0}.sum()
        // Group chronological returns into blocks of five to reduce false precision
        // from clustered signals. Conservative heuristic, not a calibrated CI.
        val groups=net.chunked(5).filter{it.size==5}.map{it.average()}
        if(groups.size<2)return null
        val gm=groups.average()
        val se=sqrt(groups.sumOf{(it-gm)*(it-gm)}/(groups.size-1)/groups.size)
        var total=0.0;var peak=0.0;var dd=0.0
        for(v in net){total+=v;peak=max(peak,total);dd=max(dd,peak-total)}
        val pf=if(loss>0)wins/loss else if(wins>0)100.0 else 0.0
        return Stats(net.size,mean,min(mean,gm)-2.5*se,pf,dd)
    }
    fun passes(s:Stats):Boolean=s.n>=MIN_BLOCK_TRADES&&s.mean>0&&s.lower>0&&s.pf>=1.5&&s.drawdown<=s.mean*s.n
    private fun contiguous(b:List<AdaptiveResearch.Bar>,i:Int):Boolean{
        if(i<59||i>=b.size)return false
        return AdaptiveResearch.valid(b.subList(i-59,i+1))
    }
    private fun ema(a:List<Double>,span:Int):Double{
        val alpha=2.0/(span+1);var v=a.first()
        for(x in a.drop(1))v+=alpha*(x-v)
        return v
    }
    /** Only completed M15 aggregates whose final M5 bar is at or before decision i. */
    private fun m15(b:List<AdaptiveResearch.Bar>,i:Int):List<Double>{
        val out=mutableListOf<Double>()
        for(j in i-59..i-2){
            val a=b[j];val z=b[j+2]
            if(a.timeMs%900_000L==0L&&z.timeMs-a.timeMs==2*STEP)out.add(z.close)
        }
        return out
    }
    fun signals(b:List<AdaptiveResearch.Bar>,i:Int):Map<Setup,Int>{
        if(!contiguous(b,i))return emptyMap()
        val window=b.subList(i-59,i+1)
        val cs=window.map{it.close};val c=cs.last();val prev=cs[cs.lastIndex-1]
        val e9=ema(cs,9);val e21=ema(cs,21);val e50=ema(cs,50)
        val trs=(i-13..i).map{j->max(b[j].high-b[j].low,max(abs(b[j].high-b[j-1].close),abs(b[j].low-b[j-1].close)))}
        val atr=trs.average();if(atr<=0||!atr.isFinite())return emptyMap()
        // Avoid very quiet markets and abnormal current candle expansion.
        if(atr/c*10000< COST_BPS || trs.last()>atr*2.5)return emptyMap()
        var gain=0.0;var loss=0.0;var plus=0.0;var minus=0.0
        for(j in i-13..i){
            val delta=b[j].close-b[j-1].close
            gain+=max(delta,0.0);loss+=max(-delta,0.0)
            val up=b[j].high-b[j-1].high;val dn=b[j-1].low-b[j].low
            if(up>dn&&up>0)plus+=up
            if(dn>up&&dn>0)minus+=dn
        }
        val rsi=if(gain+loss==0.0)50.0 else 100*gain/(gain+loss)
        // Directional movement imbalance (DX), not full smoothed ADX.
        val dx=if(plus+minus==0.0)0.0 else 100*abs(plus-minus)/(plus+minus)
        val higher=m15(b,i);if(higher.size<12)return emptyMap()
        val hiFast=ema(higher,4);val hiSlow=ema(higher,12)
        val up=e9>e21&&e21>e50&&hiFast>hiSlow&&plus>minus
        val down=e9<e21&&e21<e50&&hiFast<hiSlow&&minus>plus
        val prior=b.subList(i-20,i)
        val ceiling=prior.maxOf{it.high};val floor=prior.minOf{it.low}
        val last=b[i]
        val mean=cs.takeLast(20).average()
        val sd=sqrt(cs.takeLast(20).sumOf{(it-mean)*(it-mean)}/20)
        val pull=when{
            up&&dx>=25&&rsi in 48.0..68.0&&last.low<=e9+atr*.15&&c>e9&&c>prev&&c-e21<atr*1.5->1
            down&&dx>=25&&rsi in 32.0..52.0&&last.high>=e9-atr*.15&&c<e9&&c<prev&&e21-c<atr*1.5->-1
            else->0
        }
        val breakout=when{
            up&&dx>=25&&rsi in 50.0..75.0&&c>ceiling&&c-ceiling<=atr*.5->1
            down&&dx>=25&&rsi in 25.0..50.0&&c<floor&&floor-c<=atr*.5->-1
            else->0
        }
        val rev=when{
            dx<20&&abs(e9-e21)<atr*.3&&abs(hiFast-hiSlow)<atr*.5&&sd>0&&last.low<mean-2*sd&&c>mean-2*sd&&c>prev&&rsi<45->1
            dx<20&&abs(e9-e21)<atr*.3&&abs(hiFast-hiSlow)<atr*.5&&sd>0&&last.high>mean+2*sd&&c<mean+2*sd&&c<prev&&rsi>55->-1
            else->0
        }
        val old=mapOf(Setup.TREND_PULLBACK to pull,Setup.BREAKOUT to breakout,Setup.RANGE_REVERSION to rev)
        return old + StrategyFusion.signals(b,i)
    }
    private data class Key(val setup:Setup,val side:Int)
    fun evaluate(input:List<AdaptiveResearch.Bar>,observed:Long):Evidence?{
        val b=input.takeLast(1500)
        if(b.size<MIN_BARS||observed<=0||b.zipWithNext().any{(a,z)->z.timeMs<=a.timeMs}||
            observed-b.last().timeMs !in STEP..2*STEP||!contiguous(b,b.lastIndex))return null
        val cut1=b.size/2;val cut2=b.size*3/4
        val train=mutableMapOf<Key,MutableList<Double>>()
        val valBlock=mutableMapOf<Key,MutableList<Double>>()
        val test=mutableMapOf<Key,MutableList<Double>>()
        for(i in 59 until b.lastIndex){
            // Entry next open; exit next close. Exclude trades crossing block boundaries.
            val next=b[i+1]
            if(next.timeMs-b[i].timeMs!=STEP||!AdaptiveResearch.valid(listOf(next)))continue
            val dest=when{ i+1<cut1->train; i>=cut1&&i+1<cut2->valBlock; i>=cut2->test;else->continue }
            for((setup,side) in signals(b,i)){
                if(side==0)continue
                dest.getOrPut(Key(setup,side)){mutableListOf()}.add(side*(next.close/next.open-1)*10000)
            }
        }
        // Freeze exactly one training winner; no fallback search through holdouts.
        val chosen=train.mapNotNull{(k,v)->stats(v)?.takeIf(::passes)?.let{k to it}}
            .maxWithOrNull(compareBy<Pair<Key,Stats>>{it.second.lower}.thenBy{-it.second.drawdown})?:return null
        val key=chosen.first
        val va=stats(valBlock[key].orEmpty())?.takeIf(::passes)?:return null
        val te=stats(test[key].orEmpty())?.takeIf(::passes)?:return null
        if(signals(b,b.lastIndex)[key.setup]!=key.side)return null
        return Evidence(key.setup,key.side,chosen.second,va,te,b.last().timeMs+STEP)
    }
    fun fresh(e:Evidence?,now:Long):Boolean=e!=null&&now-e.at in 0L..STEP
    fun agrees(e:Evidence?,side:Int,spread:Double,now:Long):Boolean=
        e!=null&&fresh(e,now)&&side!=0&&e.side==side&&spread.isFinite()&&spread>0&&spread<=COST_BPS/2
}

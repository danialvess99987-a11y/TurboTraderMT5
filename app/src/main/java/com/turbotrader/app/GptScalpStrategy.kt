package com.turbotrader.app

import kotlin.math.*
import java.util.concurrent.ConcurrentHashMap

/** Fixed, independently defined M5 trend continuation hypothesis.
 * Reference candles only. The one-bar holding proxy is NOT actual basket TP/SL P&L.
 * No grid, averaging down, model-generated direction or parameter search.
 */
object GptScalpStrategy {
    const val STEP=300000L
    const val WARMUP=180
    const val STRESS_BPS=10.0
    const val MIN_TRADES=12
    data class Setup(val side:Int,val atrBps:Double,val efficiency:Double,val trigger:String)
    data class Evidence(val setup:Setup,val train:ScalpResearch.Stats,val validation:ScalpResearch.Stats,
                        val holdout:ScalpResearch.Stats,val closedAt:Long) {
        val worstLower get()=min(validation.lower,holdout.lower)
        fun summary()=java.lang.String.format(java.util.Locale.US,
            "%s %s | n=%d/%d/%d PF=%.2f/%.2f | net %.2f/%.2f bp",
            setup.trigger,if(setup.side==1)"BUY" else "SELL",train.n,validation.n,holdout.n,
            validation.pf,holdout.pf,validation.mean,holdout.mean)
    }
    private data class Cached(val bars:List<AdaptiveResearch.Bar>,val result:Evidence?)
    private val cache=ConcurrentHashMap<String,Cached>()
    private fun ema(a:List<Double>,n:Int):Double{
        val k=2.0/(n+1);var v=a.first()
        for(x in a.drop(1))v+=k*(x-v)
        return v
    }
    private fun aggregate(w:List<AdaptiveResearch.Bar>,n:Int):List<Double>{
        return (0..w.size-n).filter{w[it].timeMs%(n*STEP)==0L}
            .map{w[it+n-1].close}
    }
    fun signal(b:List<AdaptiveResearch.Bar>,i:Int):Setup?{
        if(i<WARMUP-1||i>=b.size)return null
        val w=b.subList(i-WARMUP+1,i+1)
        if(!AdaptiveResearch.valid(w))return null
        val c=w.map{it.close};val last=w.last();val price=c.last()
        val trs=(1 until w.size).map{j->max(w[j].high-w[j].low,max(abs(w[j].high-c[j-1]),abs(w[j].low-c[j-1])))}
        val atr=trs.takeLast(14).average()
        val normal=trs.dropLast(14).takeLast(72).average()
        if(!atr.isFinite()||!normal.isFinite()||atr<=0||normal<=0)return null
        val bps=atr/price*10000
        if(bps<STRESS_BPS*1.5||atr/normal !in .70..2.20||trs.last()>2*atr)return null
        val m15=aggregate(w,3);val h1=aggregate(w,12)
        if(m15.size<30||h1.size<12)return null
        val f=ema(c,9);val m=ema(c,21);val slow=ema(c,50)
        val side=when{
            f>m&&m>slow&&ema(m15,6)>ema(m15,18)&&ema(h1,3)>ema(h1,8)->1
            f<m&&m<slow&&ema(m15,6)<ema(m15,18)&&ema(h1,3)<ema(h1,8)->-1
            else->return null
        }
        if(abs(f-slow)<.35*atr||abs(price-m)>1.5*atr)return null
        val moves=c.takeLast(25).zipWithNext{a,z->abs(z-a)}.sum()
        val er=if(moves>0)abs(price-c[c.size-25])/moves else 0.0
        if(er<.35)return null
        val ds=c.takeLast(15).zipWithNext{a,z->z-a}
        val up=ds.sumOf{max(it,0.0)};val dn=ds.sumOf{max(-it,0.0)}
        val rsi=if(up+dn>0)100*up/(up+dn) else 50.0
        val p=c[c.lastIndex-1]
        if(side==1 && (rsi !in 48.0..70.0||price<=p||last.close<=last.open))return null
        if(side==-1 && (rsi !in 30.0..52.0||price>=p||last.close>=last.open))return null
        val prior=w.dropLast(1).takeLast(20)
        val high=prior.maxOf{it.high};val low=prior.minOf{it.low}
        val pull=if(side==1)last.low<=f+.15*atr&&price>f else last.high>=f-.15*atr&&price<f
        val breakout=if(side==1)price>high&&price-high<=.5*atr else price<low&&low-price<=.5*atr
        if(!pull&&!breakout)return null
        // Avoid chasing the bar close into an immediately opposing prior range boundary.
        if(!breakout && (if(side==1) high-price else price-low)<.5*atr)return null
        return Setup(side,bps,er,if(breakout)"BREAKOUT" else "PULLBACK")
    }
    private fun passes(s:ScalpResearch.Stats?)=s!=null&&s.n>=MIN_TRADES&&
        s.mean>0&&s.lower>0&&s.pf>=1.5&&s.drawdown<=s.mean*s.n
    fun evaluate(input:List<AdaptiveResearch.Bar>,now:Long):Evidence?{
        val b=input.filter{it.timeMs<=now-STEP}.takeLast(1500)
        if(b.size<750||now-b.last().timeMs !in STEP..2*STEP||
            b.zipWithNext().any{(a,z)->a.timeMs>=z.timeMs})return null
        val live=signal(b,b.lastIndex)?:return null
        val cut1=b.size/2;val cut2=b.size*3/4
        val groups=List(3){mutableListOf<Double>()}
        for(i in WARMUP-1 until b.lastIndex){
            val next=b[i+1]
            if(next.timeMs-b[i].timeMs!=STEP||!AdaptiveResearch.valid(listOf(next)))continue
            val g=when {i+1<cut1->0;i>=cut1&&i+1<cut2->1;i>=cut2->2;else->continue}
            val s=signal(b,i)?:continue
            // Fixed side-specific rule: other-side profits cannot mask losses.
            if(s.side!=live.side)continue
            groups[g].add(s.side*(next.close/next.open-1)*10000)
        }
        val stats=groups.map{ScalpResearch.stats(it,STRESS_BPS)}
        if(!stats.all(::passes))return null
        return Evidence(live,stats[0]!!,stats[1]!!,stats[2]!!,b.last().timeMs+STEP)
    }
    fun cached(key:String,input:List<AdaptiveResearch.Bar>,now:Long):Evidence?{
        val bars=input.filter{it.timeMs<=now-STEP}.takeLast(1500)
        val last=bars.lastOrNull()?.timeMs?:return null
        if(now-last !in STEP..2*STEP)return null
        cache[key]?.takeIf{it.bars==bars}?.let{return it.result}
        return evaluate(bars,now).also{cache[key]=Cached(bars.toList(),it)}
    }
    fun fresh(e:Evidence?,now:Long)=e!=null&&now-e.closedAt in 0L..STEP
    fun allows(e:Evidence?,side:Int,spreadBps:Double,now:Long):Boolean=
        e!=null&&fresh(e,now)&&side==e.setup.side&&spreadBps.isFinite()&&spreadBps>0&&
            spreadBps<=min(STRESS_BPS/2,e.setup.atrBps*.20)
}

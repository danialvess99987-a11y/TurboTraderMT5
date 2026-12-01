package com.turbotrader.app

import kotlin.math.*
import java.util.Locale

/** Numeric reference market data only. Never infer OHLC from a screenshot. */
object DigitalQuant {
    const val M1=60_000L
    const val M5=300_000L
    const val M15=900_000L
    data class Bar(val at:Long,val open:Double,val high:Double,val low:Double,val close:Double)
    data class Feed(val bars:List<Bar>,val interval:Long,val fetchedAt:Long)
    data class Indicators(val fast:Double,val slow:Double,val long:Double,val rsi:Double,val atr:Double,
                          val macd:Double,val adx:Double,val bb:Double,val low:Double,val high:Double,val trend:Int)
    data class Report(val source:String,val reference:Double,val referenceAt:Long,val fetchedAt:Long,
                      val side:String,val score:Int,val reason:String,val m1:Int,val m5:Int,val m15:Int,
                      val indicators:Indicators?=null)
    data class Decision(val side:String,val reason:String)
    private fun valid(b:Bar)=b.at>0 && listOf(b.open,b.high,b.low,b.close).all{it.isFinite()&&it>0} &&
        b.low<=min(b.open,b.close)&&b.high>=max(b.open,b.close)
    fun contiguous(feed:Feed,now:Long):List<Bar>{
        val p=feed.interval
        if(p !in listOf(M1,M5,M15)||feed.fetchedAt>now)return emptyList()
        val ordered=feed.bars.filter{valid(it)&&it.at%p==0L&&it.at+p<=now}.sortedBy{it.at}
        if(ordered.isEmpty()||now-(ordered.last().at+p)>p+30_000L)return emptyList()
        var start=0
        for(i in 1 until ordered.size)if(ordered[i].at-ordered[i-1].at!=p)start=i
        return ordered.drop(start)
    }
    fun aggregate15(bars:List<Bar>):List<Bar> = bars.groupBy{it.at/M15*M15}.toSortedMap().mapNotNull{(at,group)->
        val x=group.sortedBy{it.at}
        if(x.size!=3||x.indices.any{x[it].at!=at+it*M5}||x.any{!valid(it)})null
        else Bar(at,x.first().open,x.maxOf{it.high},x.minOf{it.low},x.last().close)
    }
    private fun ema(x:List<Double>,n:Int):Double {
        var v=x.first();val k=2.0/(n+1)
        for(i in 1 until x.size)v+=k*(x[i]-v)
        return v
    }
    private fun smooth(x:List<Double>,n:Int):List<Double>{
        if(x.size<n)return emptyList()
        var v=x.take(n).average();val a=mutableListOf(v)
        for(z in x.drop(n)){v+=(z-v)/n;a.add(v)}
        return a
    }
    private fun indicators(b:List<Bar>):Indicators?{
        if(b.size<30)return null
        val c=b.map{it.close}
        val fast=ema(c,9);val slow=ema(c,21);val long=ema(c,50)
        val tr=b.zipWithNext{a,z->max(z.high-z.low,max(abs(z.high-a.close),abs(z.low-a.close)))}
        val t=smooth(tr,14);val atr=t.lastOrNull()?:return null
        if(!atr.isFinite()||atr<=0)return null
        val d=c.zipWithNext{a,z->z-a}
        val up=smooth(d.map{max(it,0.0)},14).last();val dn=smooth(d.map{max(-it,0.0)},14).last()
        val rsi=if(up+dn==0.0)50.0 else 100*up/(up+dn)
        val plus=smooth(b.zipWithNext{a,z->val u=z.high-a.high;val v=a.low-z.low;if(u>v&&u>0)u else 0.0},14)
        val minus=smooth(b.zipWithNext{a,z->val u=z.high-a.high;val v=a.low-z.low;if(v>u&&v>0)v else 0.0},14)
        val dx=t.indices.map{i->val p=plus[i];val q=minus[i];if(p+q>0)100*abs(p-q)/(p+q) else 0.0}
        val adx=smooth(dx,14).lastOrNull()?:return null
        val last20=c.takeLast(20);val avg=last20.average();val sd=sqrt(last20.sumOf{(it-avg)*(it-avg)}/20)
        val bb=if(sd>0)(c.last()-(avg-2*sd))/(4*sd) else .5
        val trend=when{fast>slow&&fast>ema(c.dropLast(1),9)->1;fast<slow&&fast<ema(c.dropLast(1),9)->-1;else->0}
        return Indicators(fast,slow,long,rsi,atr,ema(c,12)-ema(c,26),adx,bb,b.takeLast(20).minOf{it.low},b.takeLast(20).maxOf{it.high},trend)
    }
    fun analyze(source:String,one:Feed,five:Feed,now:Long):Report {
        val a=contiguous(one,now).takeLast(120)
        val b=contiguous(five,now).takeLast(300)
        val z=aggregate15(b).takeLast(80)
        val live=one.bars.lastOrNull{valid(it)&&it.at%M1==0L&&now-it.at in 0L..90_000L}
        val freshAt=min(one.fetchedAt,five.fetchedAt)
        fun wait(reason:String)=Report(source,live?.close?:0.0,live?.at?:0L,freshAt,"WAIT",0,reason,a.size,b.size,z.size)
        if(one.interval!=M1||five.interval!=M5||live==null||now-freshAt !in 0L..45_000L)return wait("Yangi M1/M5 manba ma’lumoti yo‘q")
        if(a.size<35||b.size<90||z.size<30||now-(z.last().at+M15) !in 0L..(M15+30_000L))return wait("Uzluksiz tarix yetarli emas")
        val x=indicators(a)?:return wait("M1 ATR/indikator yaroqsiz")
        val y=indicators(b)?:return wait("M5 ATR/indikator yaroqsiz")
        val h=indicators(z)?:return wait("M15 ATR/indikator yaroqsiz")
        val trend=y.trend
        val aligned=trend!=0&&trend==h.trend
        val timing=trend!=0&&trend==x.trend
        val momentum=if(trend>0)y.macd>0&&y.rsi in 47.0..82.0 else trend<0&&y.macd<0&&y.rsi in 18.0..53.0
        val near=abs(live.close-y.fast)<=2.0*y.atr
        val impulse=trend*(live.close-a[a.lastIndex-2].close)>0
        val score=(if(aligned)30 else 0)+(if(timing)20 else 0)+(if(momentum)20 else 0)+(if(y.adx>=18)15 else 0)+(if(near)10 else 0)+(if(impulse)5 else 0)
        val side=if(aligned&&timing&&momentum&&near&&impulse&&y.adx>=18)if(trend>0)"BUY" else "SELL" else "WAIT"
        val reason=String.format(Locale.US,"%s | %d/100 | M1 %d M5 %d M15 %d | RSI %.1f ADX %.1f | %s",side,score,a.size,b.size,z.size,y.rsi,y.adx,source)
        return Report(source,live.close,live.at,freshAt,side,score,reason,a.size,b.size,z.size,y)
    }
    fun fresh(r:Report,now:Long)=now-r.fetchedAt in 0L..45_000L && now-r.referenceAt in 0L..90_000L
    fun brokerCheck(r:Report?,bid:Double,ask:Double,now:Long,threshold:Int):Decision{
        if(r==null||!fresh(r,now))return Decision("WAIT","Internet OHLC yangilanishi kutilmoqda")
        if(r.side !in listOf("BUY","SELL")||r.score<threshold)return Decision("WAIT",r.reason)
        val i=r.indicators?:return Decision("WAIT","Indikator mavjud emas")
        if(!bid.isFinite()||!ask.isFinite()||bid<=0||ask<=bid||!i.atr.isFinite()||i.atr<=0)return Decision("WAIT","MT5 BID/ASK tasdiqlanmadi")
        val mid=(bid+ask)/2
        if(abs(mid-r.reference)>min(2.0*i.atr,r.reference*.003))return Decision("WAIT","Manba va MT5 narxi farqli | "+r.reason)
        if(ask-bid>i.atr*.35)return Decision("WAIT","MT5 spread yuqori | "+r.reason)
        return Decision(r.side,r.reason+" | MT5 narx/spread OK")
    }
}

package com.turbotrader.app

import kotlin.math.*
import java.util.Locale

/** Deterministic screen-only hypothesis. Score measures rule agreement, not win probability.
 * OHLC values are pixel estimates; no volume, tick history or profit edge is fabricated.
 */
object ScreenMathStrategy {
    const val MIN_BARS=30
    data class Result(val action:String="WAIT",val reason:String="",val count:Int=0,val score:Int=0,
        val trend:Int=0,val ema9:Double=0.0,val ema21:Double=0.0,val rsi:Double=50.0,val atr:Double=0.0,
        val macd:Double=0.0,val adx:Double=0.0,val support:Double=0.0,val resistance:Double=0.0,
        val spreadAtr:Double=Double.POSITIVE_INFINITY,val impulse:Double=0.0)
    private fun ema(xs:List<Double>,n:Int):Double {
        val k=2.0/(n+1);var v=xs.first()
        for(x in xs.drop(1))v+=k*(x-v)
        return v
    }
    private fun smoothed(xs:List<Double>,n:Int):List<Double>{
        if(xs.size<n)return emptyList()
        var v=xs.take(n).average();val out=mutableListOf(v)
        for(x in xs.drop(n)){v+=(x-v)/n;out.add(v)}
        return out
    }
    fun evaluate(input:List<ChartPixelHistory.Candle>,bid:Double,ask:Double):Result{
        fun wait(s:String,n:Int=0)=Result(reason=s,count=n)
        if(!bid.isFinite()||!ask.isFinite()||bid<=0||ask<=bid)return wait("BID/ASK yaroqsiz")
        if(input.size<MIN_BARS)return wait("Grafikni kichraytiring: ${input.size}/$MIN_BARS yopilgan sham",input.size)
        val b=input.takeLast(80)
        if(b.any{ !listOf(it.open,it.high,it.low,it.close).all(Double::isFinite)||it.low<=0||it.high<max(it.open,it.close)||it.low>min(it.open,it.close) })
            return wait("OHLC yaroqsiz",b.size)
        val gaps=b.zipWithNext{a,z->z.x-a.x};val spacing=gaps.sorted()[gaps.size/2]
        if(spacing<2||gaps.any{it<spacing*.65||it>spacing*1.40})return wait("Sham oralig‘i uzilgan yoki grafik noaniq",b.size)
        val c=b.map{it.close};val last=b.last();val p=last.close
        val tr=b.zipWithNext{a,z->max(z.high-z.low,max(abs(z.high-a.close),abs(z.low-a.close)))}
        val atr=smoothed(tr,14).last()
        if(!atr.isFinite()||atr<=0)return wait("ATR yaroqsiz",b.size)
        val cost=ask-bid
        val f=ema(c,9);val m=ema(c,21);val prev=ema(c.dropLast(1),9)
        val delta=c.zipWithNext{a,z->z-a}
        val up=smoothed(delta.map{max(it,0.0)},14).last()
        val down=smoothed(delta.map{max(-it,0.0)},14).last()
        val rsi=if(up+down==0.0)50.0 else 100*up/(up+down)
        val macd=ema(c,12)-ema(c,26)
        val plus=b.zipWithNext{a,z->val u=z.high-a.high;val d=a.low-z.low;if(u>d&&u>0)u else 0.0}
        val minus=b.zipWithNext{a,z->val u=z.high-a.high;val d=a.low-z.low;if(d>u&&d>0)d else 0.0}
        val pp=smoothed(plus,14);val mm=smoothed(minus,14);val tt=smoothed(tr,14)
        val dx=pp.indices.map{i->val a=if(tt[i]>0)100*pp[i]/tt[i] else 0.0;val z=if(tt[i]>0)100*mm[i]/tt[i] else 0.0;if(a+z>0)100*abs(a-z)/(a+z) else 0.0}
        val adx=smoothed(dx,14).last()
        val prior=b.dropLast(1).takeLast(20);val hi=prior.maxOf{it.high};val lo=prior.minOf{it.low}
        val mid=(bid+ask)/2
        val slope=(f-prev)/atr
        val impulse=(mid-c[c.lastIndex-2])/atr
        val trend=when{f>m&&slope>0->1;f<m&&slope<0->-1;else->0}
        val momentum=if(trend==1)macd>0&&rsi in 47.0..85.0 else if(trend== -1)macd<0&&rsi in 15.0..53.0 else false
        val body=if(trend==1)last.close>last.open else if(trend== -1)last.close<last.open else false
        val breakout=if(trend==1)bid>hi&&bid-hi<=.65*atr else if(trend== -1)bid<lo&&lo-bid<=.65*atr else false
        val pullback=if(trend==1)last.low<=f+.25*atr&&bid>f&&hi-bid>=.35*atr else if(trend== -1)last.high>=f-.25*atr&&bid<f&&bid-lo>=.35*atr else false
        val continuation=if(trend==1)bid>f&&impulse>.15&&hi-bid>=.35*atr else if(trend== -1)bid<f&&impulse<-.15&&bid-lo>=.35*atr else false
        val retest=if(trend==1)bid>=f&&last.low<=f+.4*atr&&bid<=hi-.20*atr else if(trend== -1)bid<=f&&last.high>=f-.4*atr&&bid>=lo+.20*atr else false
        val structure=breakout||pullback||continuation||retest
        val stable=abs(f-m)>=.10*atr&&abs(bid-m)<=2.5*atr&&tr.last()<=2.5*atr
        val flow=trend!=0&&trend*impulse>0
        val spreadAtr=cost/atr
        val score=(if(trend!=0)25 else 0)+(if(momentum)20 else 0)+(if(adx>=18)15 else 0)+(if(body)10 else 0)+(if(structure)15 else 0)+(if(stable)10 else 0)+(if(flow)5 else 0)
        val block=when{
            spreadAtr>.35->"Spread ATR ning 35% dan katta"
            abs(bid-p)>atr*1.5->"Joriy kotirovka grafikdan uzoq"
            !stable->"Volatillik yoki narx uzoqlashgan"
            trend==0||!momentum||!structure||!flow||adx<18->"Setup yetarli emas"
            else->""
        }
        val action=if(block.isEmpty())if(trend==1)"BUY" else "SELL" else "WAIT"
        val setup=when{breakout->"BREAKOUT";pullback->"PULLBACK";continuation->"CONTINUATION";retest->"RETEST";else->"SETUP YO‘Q"}
        val reason=String.format(Locale.US,"%s | %d/100 | RSI %.1f ADX %.1f ATR %.5f | EMA9/21 %.5f/%.5f | SP/ATR %.0f%% | %s %s",action,score,rsi,adx,atr,f,m,spreadAtr*100,setup,block)
        return Result(action,reason,b.size,score,trend,f,m,rsi,atr,macd,adx,lo,hi,spreadAtr,impulse)
    }
}

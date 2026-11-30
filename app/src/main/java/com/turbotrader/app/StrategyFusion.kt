package com.turbotrader.app

import kotlin.math.*
import java.util.Locale

/**
 * Independently implemented hypotheses from public strategy descriptions.
 * M5 reference candles; closed H1 aggregates when enough contiguous history exists.
 * No imported proprietary code, no pending MT5 orders, no hedge/grid/martingale.
 * Every candidate enters ScalpResearch's same cost-aware chronological selection.
 */
object StrategyFusion {
    private const val STEP=300_000L
    data class Features(val atrBps:Double,val volRatio:Double,val efficiency:Double,
        val direction:Int,val rsi:Double,val trend:Int,val h1Trend:Int,
        val breakout:Int,val sessionBreak:Int,val macdCross:Int,val rsiRecovery:Int)
    private fun ema(values:List<Double>,span:Int):Double{
        var x=values.first();val a=2.0/(span+1)
        for(v in values.drop(1))x+=a*(v-x)
        return x
    }
    private fun rsi(values:List<Double>):Double{
        val ds=values.zipWithNext{a,b->b-a}.takeLast(14)
        val up=ds.sumOf{max(0.0,it)};val down=ds.sumOf{max(0.0,-it)}
        return if(up+down==0.0)50.0 else 100*up/(up+down)
    }
    private fun sign(x:Double)=if(x>0)1 else if(x<0)-1 else 0
    fun features(b:List<AdaptiveResearch.Bar>,i:Int):Features?{
        // 144 bars = twelve hours of uninterrupted M5 history. Never synthesize gaps.
        if(i<143||i>=b.size)return null
        val w=b.subList(i-143,i+1)
        if(!AdaptiveResearch.valid(w))return null
        val cs=w.map{it.close};val c=cs.last();val prev=cs[142]
        val trs=(1..143).map{j->max(w[j].high-w[j].low,max(abs(w[j].high-cs[j-1]),abs(w[j].low-cs[j-1])))}
        val atr=trs.takeLast(14).average()
        val normal=trs.dropLast(14).takeLast(96).average()
        if(atr<=0||normal<=0||!atr.isFinite()||!normal.isFinite())return null
        val moves=cs.takeLast(25).zipWithNext{a,z->abs(z-a)}.sum()
        val displacement=c-cs[119]
        val er=if(moves>0)abs(displacement)/moves else 0.0
        val f=ema(cs,20);val slow=ema(cs,60)
        val trend=if(abs(f-slow)>=atr*.30)sign(f-slow)else 0
        // H1 close series, only complete hour aggregates (12 M5 bars).
        val hourly=(0..132).filter{w[it].timeMs%3_600_000L==0L}.map{cs[it+11]}
        val h1=if(hourly.size>=8)sign(ema(hourly,3)-ema(hourly,8))else 0
        val prior=w.subList(123,143)
        val top=prior.maxOf{it.high};val bottom=prior.minOf{it.low}
        val breakout=when{
            c>top+atr*.12&&c>prev&&c-top<atr*1.5->1
            c<bottom-atr*.12&&c<prev&&bottom-c<atr*1.5->-1
            else->0
        }
        // Fixed UTC window research hypothesis, not DST-adjusted exchange sessions.
        val hour=(w.last().timeMs/3_600_000L%24).toInt()
        val session=if(hour in 7..16)breakout else 0
        val mac=ema(cs,12)-ema(cs,26)
        val priorMac=ema(cs.dropLast(1),12)-ema(cs.dropLast(1),26)
        val cross=when{mac>0&&priorMac<=0&&c>slow->1;mac<0&&priorMac>=0&&c<slow->-1;else->0}
        val rr=rsi(cs);val oldRsi=rsi(cs.dropLast(1))
        val recovery=when{oldRsi<35&&rr>=35&&c>prev->1;oldRsi>65&&rr<=65&&c<prev->-1;else->0}
        val direction=if(c>f&&c>prev)1 else if(c<f&&c<prev)-1 else 0
        return Features(atr/c*10000,atr/normal,er,direction,rr,trend,h1,breakout,session,cross,recovery)
    }
    fun candidates(f:Features):Map<ScalpResearch.Setup,Int>{
        if(!listOf(f.atrBps,f.volRatio,f.efficiency,f.rsi).all{it.isFinite()}||
            f.atrBps<ScalpResearch.COST_BPS||f.volRatio<.65)return emptyMap()
        val side=f.direction
        val aligned=side!=0&&side==f.trend&&side==f.h1Trend
        val healthy=if(side==1)f.rsi in 45.0..70.0 else f.rsi in 30.0..55.0
        // Directional efficiency, trend and momentum are not independent vote counts.
        val efficient=if(aligned&&healthy&&f.efficiency>=.50&&f.volRatio<=2.5)side else 0
        val strict=if(aligned&&healthy&&f.breakout==side&&f.efficiency>=.30&&f.volRatio<=2.5)side else 0
        // Closed-bar volatility breakout proxy for straddle research, NOT OCO emulation.
        val burst=if(f.volRatio in 1.8..3.5&&f.breakout!=0&&f.breakout==side&&f.efficiency>=.35)side else 0
        val session=if(aligned&&f.sessionBreak==side&&healthy&&f.efficiency>=.30)side else 0
        val momentum=if(aligned&&f.macdCross==side&&healthy&&f.volRatio<=2.5)side else 0
        val recovery=if(f.trend==0&&f.h1Trend!= -side&&side!=0&&f.rsiRecovery==side&&f.volRatio<=1.5)side else 0
        return mapOf(ScalpResearch.Setup.EFFICIENT_TREND to efficient,
            ScalpResearch.Setup.STRICT_BREAKOUT to strict,
            ScalpResearch.Setup.VOLATILITY_BREAKOUT to burst,
            ScalpResearch.Setup.SESSION_BREAKOUT to session,
            ScalpResearch.Setup.MACD_MOMENTUM to momentum,
            ScalpResearch.Setup.RSI_RECOVERY to recovery)
    }
    fun signals(b:List<AdaptiveResearch.Bar>,i:Int):Map<ScalpResearch.Setup,Int> =
        features(b,i)?.let(::candidates)?:emptyMap()
    fun summary(b:List<AdaptiveResearch.Bar>,now:Long):String{
        val closed=b.filter{it.timeMs+STEP<=now}
        if(closed.isEmpty()||now-closed.last().timeMs !in STEP..2*STEP)return "FUSION: yangi M5 yo‘q"
        val f=features(closed,closed.lastIndex)?:return "FUSION: uzluksiz M5/H1 tarixi yetarli emas"
        val active=candidates(f).filterValues{it!=0}
        return String.format(Locale.US,"FUSION 9 setup | ER %.2f | ATR ratio %.2f | H1 %d | raw %s (sinovdan oldin)",
            f.efficiency,f.volRatio,f.h1Trend,active.keys.joinToString("+").ifEmpty{"WAIT"})
    }
}

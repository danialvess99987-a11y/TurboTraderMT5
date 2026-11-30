package com.turbotrader.app

import kotlin.math.*
import java.util.Locale

/**
 * Original local research inspired by public categories of chart analysis.
 * No third-party proprietary code, no requests to their private services.
 * Reference OHLC, not MT5 fills. Empirical excursions are not price predictions.
 */
object MarketStructure {
    private const val STEP=300_000L
    const val MIN_MATCHES=24
    private const val ROUND_TRIP_STRESS=10.0
    enum class Pattern { BREAK_UP, BREAK_DOWN, REJECT_LOW, REJECT_HIGH, INSIDE, NONE }
    data class Shape(val pattern:Pattern,val trend:Int,val atrBps:Double,
                     val supportBps:Double,val resistanceBps:Double)
    data class Range(val samples:Int,val favorableMedian:Double,val adverseMedian:Double,
                     val netMean:Double,val groupedLower:Double)
    data class Report(val shape:Shape,val buy:Range?,val sell:Range?,val at:Long) {
        fun summary():String=String.format(Locale.US,
            "STRUCTURE %s | ATR %.1fbp | S/R %.1f/%.1fbp | BUY %s | SELL %s",
            shape.pattern.name,shape.atrBps,shape.supportBps,shape.resistanceBps,
            buy?.let{String.format(Locale.US,"n%d net%.1fbp",it.samples,it.netMean)}?:"N/A",
            sell?.let{String.format(Locale.US,"n%d net%.1fbp",it.samples,it.netMean)}?:"N/A")
    }
    // Causal local shape, uses exactly 40 completed bars, no future swing confirmation.
    fun shape(b:List<AdaptiveResearch.Bar>,i:Int):Shape? {
        if(i<39||i>=b.size)return null
        val w=b.subList(i-39,i+1)
        if(!AdaptiveResearch.valid(w))return null
        val c=w.last();val prior=w.subList(19,39)
        val atr=(26..39).map{j->
            max(w[j].high-w[j].low,max(abs(w[j].high-w[j-1].close),abs(w[j].low-w[j-1].close)))
        }.average()
        if(!atr.isFinite()||atr<=0)return null
        val floor=prior.minOf{it.low};val ceil=prior.maxOf{it.high}
        val short=w.takeLast(8).map{it.close}.average()
        val long=w.map{it.close}.average()
        val trend=if(short-long>atr*.6)1 else if(long-short>atr*.6)-1 else 0
        val body=c.close-c.open
        val lastRange=c.high-c.low
        val pattern=when{
            c.close>ceil&&body>atr*.2&&c.close-ceil<atr->Pattern.BREAK_UP
            c.close<floor&&body< -atr*.2&&floor-c.close<atr->Pattern.BREAK_DOWN
            c.low<=floor+atr*.15&&c.close>floor+atr*.3&&body>0&&min(c.open,c.close)-c.low>=abs(body)->Pattern.REJECT_LOW
            c.high>=ceil-atr*.15&&c.close<ceil-atr*.3&&body<0&&c.high-max(c.open,c.close)>=abs(body)->Pattern.REJECT_HIGH
            c.high<w[38].high&&c.low>w[38].low&&lastRange>0->Pattern.INSIDE
            else->Pattern.NONE
        }
        return Shape(pattern,trend,atr/c.close*10000,
            max(0.0,(c.close-floor)/c.close*10000),
            max(0.0,(ceil-c.close)/c.close*10000))
    }
    private fun median(x:List<Double>):Double{
        val a=x.sorted();val n=a.size
        return if(n%2==1)a[n/2] else (a[n/2-1]+a[n/2])/2
    }
    private data class Outcome(val favorable:Double,val adverse:Double,val gross:Double)
    private fun range(xs:List<Outcome>):Range? {
        if(xs.size<MIN_MATCHES)return null
        val net=xs.map{it.gross-ROUND_TRIP_STRESS}
        val means=net.chunked(4).filter{it.size==4}.map{it.average()}
        if(means.size<6)return null
        val avg=means.average()
        val se=sqrt(means.sumOf{(it-avg)*(it-avg)}/(means.size-1)/means.size)
        return Range(xs.size,median(xs.map{it.favorable}),median(xs.map{it.adverse}),
            net.average(),min(net.average(),avg)-2.5*se)
    }
    fun analyze(input:List<AdaptiveResearch.Bar>,now:Long):Report? {
        val b=input.takeLast(1500)
        if(b.size<120||b.zipWithNext().any{(a,z)->z.timeMs<=a.timeMs}||
            now-b.last().timeMs !in STEP..2*STEP)return null
        val current=shape(b,b.lastIndex)?:return null
        // Only past matches with their entire outcome known. Exact pattern/trend,
        // approximate volatility regime; no overlapping next-bar outcomes.
        val buys=mutableListOf<Outcome>();val sells=mutableListOf<Outcome>()
        for(i in 39 until b.lastIndex){
            val old=shape(b,i)?:continue
            if(old.pattern!=current.pattern||old.trend!=current.trend||
                old.atrBps/current.atrBps !in .5..2.0)continue
            val x=b[i+1]
            if(x.timeMs-b[i].timeMs!=STEP||!AdaptiveResearch.valid(listOf(x)))continue
            val up=(x.high/x.open-1)*10000
            val dn=(1-x.low/x.open)*10000
            val close=(x.close/x.open-1)*10000
            buys.add(Outcome(up,dn,close));sells.add(Outcome(dn,up,-close))
        }
        return Report(current,range(buys),range(sells),b.last().timeMs+STEP)
    }
    /** Extra fail-closed shadow gate; costs are reference-bps, not dollar basket P&L. */
    fun supports(report:Report?,side:Int,spreadBps:Double,now:Long):Boolean{
        val r=report?:return false
        if(now-r.at !in 0L..STEP||side !in listOf(-1,1)||!spreadBps.isFinite()||
            spreadBps<=0||spreadBps>ROUND_TRIP_STRESS/2)return false
        val s=r.shape
        if(side==1&&(s.pattern==Pattern.BREAK_DOWN||s.pattern==Pattern.REJECT_HIGH))return false
        if(side==-1&&(s.pattern==Pattern.BREAK_UP||s.pattern==Pattern.REJECT_LOW))return false
        val v=(if(side==1)r.buy else r.sell)?:return false
        val room=if(side==1)s.resistanceBps else s.supportBps
        val confirmedBreak=if(side==1)s.pattern==Pattern.BREAK_UP else s.pattern==Pattern.BREAK_DOWN
        return v.samples>=MIN_MATCHES&&v.netMean>0&&v.groupedLower>0&&
            v.favorableMedian>max(ROUND_TRIP_STRESS,spreadBps*3)&&
            v.favorableMedian>v.adverseMedian&&
            (confirmedBreak||room>max(ROUND_TRIP_STRESS,spreadBps*3))
    }
}

package com.turbotrader.app

import kotlin.math.abs

/** Closed-loop viewport repair. No order, indicator, or trading-score policy here. */
object ChartViewportQuality {
    enum class Issue { READY, TOO_FEW, TOO_DENSE, GAPS, AXIS, NO_CANDLES, PRICE_OFFSET, BAD_FRAME }
    data class Sample(val issue:Issue,val bars:Int=0,val spacing:Double=0.0)
    fun recentRun(bars:List<ChartPixelHistory.Candle>):List<ChartPixelHistory.Candle>{
        if(bars.size<3)return bars
        val gaps=bars.zipWithNext{a,b->b.x-a.x}
        val spacing=gaps.sorted()[gaps.size/2]
        if(spacing<2)return emptyList()
        var start=0
        for(i in gaps.indices)if(gaps[i]<spacing*.65||gaps[i]>spacing*1.40)start=i+1
        return bars.drop(start)
    }
    fun inspect(axis:Boolean,bars:List<ChartPixelHistory.Candle>,width:Int, result:ScreenMathStrategy.Result):Sample{
        val gaps=bars.zipWithNext{a,b->b.x-a.x}.sorted()
        val gap=if(gaps.isEmpty())0.0 else gaps[gaps.size/2].toDouble()
        if(!axis)return Sample(Issue.AXIS,bars.size,gap)
        if(bars.isEmpty())return Sample(Issue.NO_CANDLES)
        if(gap in 0.01..3.0)return Sample(Issue.TOO_DENSE,bars.size,gap)
        if(bars.size<ScreenMathStrategy.MIN_BARS){
            val enoughRoom=gap>0 && width/gap>=ScreenMathStrategy.MIN_BARS+3
            return Sample(if(enoughRoom && gap<=6.0)Issue.TOO_DENSE else Issue.TOO_FEW,bars.size,gap)
        }
        if(recentRun(bars).size<ScreenMathStrategy.MIN_BARS)return Sample(Issue.GAPS,bars.size,gap)
        if(result.reason.contains("kotirovka grafikdan uzoq"))return Sample(Issue.PRICE_OFFSET,bars.size,gap)
        if(result.atr<=0.0)return Sample(Issue.BAD_FRAME,bars.size,gap)
        return Sample(Issue.READY,bars.size,gap)
    }
}

class ChartAutoFit {
    enum class Move { ZOOM_OUT, ZOOM_IN, PAN_NEWEST }
    enum class State { READY, WAIT, MOVE, EXHAUSTED }
    data class Decision(val state:State,val move:Move?=null,val attempt:Int=0)
    private data class Trial(var attempts:Int=0,var lastAt:Long=0,var frame:Long=-1,
                             var previous:ChartViewportQuality.Sample?=null,var move:Move?=null,
                             var retryAt:Long=0)
    private val trials=mutableMapOf<String,Trial>()
    fun clear(){trials.clear()}
    fun decide(symbol:String,frame:Long,now:Long,s:ChartViewportQuality.Sample):Decision{
        if(s.issue==ChartViewportQuality.Issue.READY){trials.remove(symbol);return Decision(State.READY)}
        val t=trials.getOrPut(symbol){Trial()}
        if(t.retryAt>now)return Decision(State.EXHAUSTED,attempt=t.attempts)
        if(t.retryAt!=0L){trials.remove(symbol);return decide(symbol,frame,now,s)}
        if(frame<=t.frame|| (t.lastAt!=0L && now-t.lastAt<700L))return Decision(State.WAIT,attempt=t.attempts)
        if(s.issue==ChartViewportQuality.Issue.BAD_FRAME)return Decision(State.WAIT,attempt=t.attempts)
        if(t.attempts>=5){t.retryAt=now+30_000L;return Decision(State.EXHAUSTED,attempt=t.attempts)}
        val nominal=when(s.issue){
            ChartViewportQuality.Issue.TOO_FEW->Move.ZOOM_OUT
            ChartViewportQuality.Issue.TOO_DENSE->Move.ZOOM_IN
            ChartViewportQuality.Issue.GAPS->if(s.spacing>=8.0)Move.ZOOM_OUT else Move.ZOOM_IN
            ChartViewportQuality.Issue.PRICE_OFFSET->Move.PAN_NEWEST
            ChartViewportQuality.Issue.AXIS,ChartViewportQuality.Issue.NO_CANDLES->if(t.attempts%2==0)Move.ZOOM_OUT else Move.ZOOM_IN
            else->return Decision(State.WAIT,attempt=t.attempts)
        }
        val old=t.previous
        val unchanged=old!=null&&old.issue==s.issue&&abs(old.bars-s.bars)<=1&&abs(old.spacing-s.spacing)<=1.0
        val next=if(unchanged&&t.move==nominal&&nominal!=Move.PAN_NEWEST&&t.attempts>=1){
            if(nominal==Move.ZOOM_IN)Move.ZOOM_OUT else Move.ZOOM_IN
        }else nominal
        t.frame=frame;t.lastAt=now;t.previous=s;t.move=next;t.attempts++
        return Decision(State.MOVE,next,t.attempts)
    }
}

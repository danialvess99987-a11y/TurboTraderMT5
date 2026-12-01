package com.turbotrader.app

import kotlin.math.*

/** Bid OHLC from sampled screen quotes, not native MT5 OHLC or complete tick history. */
class LiveBarAccumulator {
    companion object {
        const val STEP=300000L
        const val EDGE=10000L
        const val MAX_GAP=12000L
        const val MIN_SAMPLES=30
    }
    data class Completed(val symbol:String,val bar:AdaptiveResearch.Bar,val samples:Int,val maxSpreadBps:Double)
    private data class Pending(val symbol:String,val bucket:Long,val first:Long,var last:Long,
        val open:Double,var high:Double,var low:Double,var close:Double,var count:Int,
        var maxSpread:Double,var gap:Boolean,var changes:Int)
    private var pending:Pending?=null
    private var reason="Birinchi to‘liq M5 sham kutilmoqda"
    fun progress():String = pending?.let{"namuna ${it.count} | M5 ${((it.last-it.bucket)/1000).coerceIn(0,299)}s/300s | "+reason}?:reason
    fun reset(){if(pending!=null)reason="Kadr/aktiv uzildi";pending=null}
    fun offer(symbol:String,at:Long,bid:Double,ask:Double):Completed?{
        val key=BrokerHistoryFormat.exactSymbol(symbol)?:run{reset();return null}
        if(at<=0||!bid.isFinite()||!ask.isFinite()||bid<=0||ask<=bid||(ask-bid)/bid>.03){
            reset();reason="Narx rad etildi";return null
        }
        val bucket=at/STEP*STEP
        val spread=(ask-bid)/bid*10000
        val old=pending
        if(old!=null&&at<=old.last)return null
        if(old!=null&&old.symbol==key&&old.bucket==bucket){
            if(at-old.last>MAX_GAP)old.gap=true
            if(bid!=old.close)old.changes++
            old.last=at;old.high=max(old.high,bid);old.low=min(old.low,bid);old.close=bid
            old.count++;old.maxSpread=max(old.maxSpread,spread)
            return null
        }
        pending=Pending(key,bucket,at,at,bid,bid,bid,bid,1,spread,false,0)
        reason=when{
            old==null -> "Birinchi to‘liq M5 sham kutilmoqda"
            old.symbol!=key -> "Aktiv almashdi"
            bucket-old.bucket!=STEP||at-old.last>MAX_GAP||old.gap -> "Kadrlar oralig‘i katta"
            old.first-old.bucket>EDGE||old.bucket+STEP-old.last>EDGE -> "Sham chegarasi to‘liq emas"
            old.count<MIN_SAMPLES -> "Namuna yetarli emas"
            old.changes<2 -> "Narx o‘zgarishi yetarli emas"
            else -> "Sham qabul qilindi"
        }
        if(old==null||old.symbol!=key||bucket-old.bucket!=STEP||at-old.last>MAX_GAP||
            old.first-old.bucket>EDGE||old.bucket+STEP-old.last>EDGE||
            old.gap||old.count<MIN_SAMPLES||old.changes<2)return null
        return Completed(key,AdaptiveResearch.Bar(old.bucket,old.open,old.high,old.low,old.close),
            old.count,old.maxSpread)
    }
}

package com.turbotrader.app

import kotlin.math.abs
import kotlin.math.sqrt

object PredictiveEngine {
    data class Estimate(val side:Int,val samples:Int,val wins:Int,val posterior:Double,val lower95:Double)
    private fun consensus(b:List<AdaptiveResearch.Bar>,i:Int):Int {
        val sum=AdaptiveResearch.votes(b,i).sumOf { it.side }
        return if(sum>=2) 1 else if(sum<=-2) -1 else 0
    }
    fun estimate(b:List<AdaptiveResearch.Bar>,costBps:Double):Estimate? {
        if(b.size<24 || !AdaptiveResearch.valid(b) || !costBps.isFinite() || costBps<0) return null
        val side=consensus(b,b.lastIndex)
        if(side==0) return null
        var n=0; var wins=0
        for(i in 20 until b.lastIndex){
            if(consensus(b,i)!=side) continue
            val next=b[i+1]; n++
            if(side*(next.close-next.open)/next.open*10000>costBps) wins++
        }
        if(n==0) return null
        val p=(wins+1.0)/(n+2.0); val ph=wins.toDouble()/n; val z=1.96
        val lo=(ph+z*z/(2*n)-z*sqrt(ph*(1-ph)/n+z*z/(4.0*n*n)))/(1+z*z/n)
        return Estimate(side,n,wins,p,lo.coerceIn(0.0,1.0))
    }
}
object RiskEngine {
    data class Basket(val tp:Double,val sl:Double,val breakEven:Double,val lossPct:Double?)
    fun basket(tp:Double,sl:Double,balance:Double):Basket? {
        if(!tp.isFinite()||!sl.isFinite()||tp<=0||sl<=0) return null
        return Basket(tp,sl,sl/(tp+sl),if(balance.isFinite()&&balance>0) sl/balance*100 else null)
    }
    fun withinLot(lot:Double,count:Int,max:Double):Boolean =
        lot.isFinite() && max.isFinite() && lot>0 && count>0 && max>0 && lot*count<=max+0.0001
    fun exitReason(pnl:Double,tp:Double,sl:Double)=VisionGuard.threshold(pnl,tp,sl)
}
object ExecutionEngine {
    data class Position(val symbol:String,val side:String,val lot:Double)
    data class Request(val symbol:String,val side:String,val lot:Double,val requested:Int,val sentAt:Long)
    data class Observation(val matchingRows:Int,val matchingVolume:Double,val matchesRequestedVolume:Boolean)
    private val row=Regex("""^([A-Za-z]{5,10}[a-zA-Z0-9]{0,3})\s*,\s*(BUY|SELL)\s+(\d{1,2}[.,]\d{1,3})\s*$""",RegexOption.IGNORE_CASE)
    fun position(raw:String):Position? {
        val m=row.matchEntire(raw.trim())?:return null
        val base=VisionGuard.exactBase(m.groupValues[1])?:return null
        val lot=m.groupValues[3].replace(',','.').toDoubleOrNull()?:return null
        if(lot<=0||lot>99) return null
        return Position(base,m.groupValues[2].uppercase(java.util.Locale.US),lot)
    }
    // Exposure observations are not broker acknowledgements or ownership evidence.
    fun observe(request:Request,rows:List<Position>):Observation {
        val matches=rows.filter { it.symbol==request.symbol && it.side==request.side }
        val vol=matches.sumOf { it.lot }
        return Observation(matches.size,vol,request.requested>0 && abs(vol-request.lot*request.requested)<0.0001)
    }
}
object LearningEngine {
    data class Sample(val key:String,val symbol:String,val pnl:Double)
    data class Stats(val samples:Int,val wins:Int,val net:Double,val smoothedWinRate:Double)
    fun sample(symbol:String,side:String,lot:Double,timestamp:String,entryExit:String,pnl:Double):Sample? {
        val base=VisionGuard.exactBase(symbol)?:return null
        if(side !in listOf("BUY","SELL") || !lot.isFinite() || lot<=0 || !pnl.isFinite()) return null
        if(!Regex("""\d{4}\.\d{2}\.\d{2} \d{2}:\d{2}:\d{2}""").matches(timestamp)) return null
        if(!Regex("""[\d., ]+\s*→\s*[\d., ]+""").matches(entryExit)) return null
        val key=listOf(symbol.uppercase(java.util.Locale.US),side,lot.toString(),timestamp,entryExit.replace(" ",""),pnl.toString()).joinToString("|")
        return Sample(key,base,pnl)
    }
    fun stats(samples:List<Sample>):Stats {
        val unique=samples.distinctBy { it.key }; val wins=unique.count { it.pnl>0 }
        return Stats(unique.size,wins,unique.sumOf { it.pnl },(wins+1.0)/(unique.size+2.0))
    }
}

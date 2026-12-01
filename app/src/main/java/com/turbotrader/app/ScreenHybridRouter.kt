package com.turbotrader.app

/** Internet nominates a symbol, the live MT5 frame must independently agree.
 * Sticky target prevents oscillating menus on small ranking changes. */
class ScreenHybridRouter {
    data class Candidate(val base:String,val side:String,val score:Int)
    private var selected:Candidate?=null
    private var selectedAt=0L
    private val rejectedUntil=mutableMapOf<String,Long>()
    fun clear(){selected=null;selectedAt=0;rejectedUntil.clear()}
    fun choose(now:Long,current:String,candidates:List<Candidate>,localSide:String):Candidate?{
        rejectedUntil.entries.removeIf{it.value<=now}
        val valid=candidates.filter{it.side in listOf("BUY","SELL") && it.score>=74}
        val previous=selected
        val still=valid.firstOrNull{it.base==previous?.base && it.side==previous?.side}
        if(still!=null){
            if(current==still.base && localSide==still.side)return still
            if(now-selectedAt in 0L..18_000L)return still
            rejectedUntil[still.base]=now+20_000L
        }
        selected=valid.filter{it.base !in rejectedUntil}.sortedWith(compareByDescending<Candidate>{it.score}.thenBy{it.base}).firstOrNull()
        selectedAt=now
        return selected
    }
}

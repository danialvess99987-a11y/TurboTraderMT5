package com.turbotrader.app

/** Sequential chart observations, never an external quote or fabricated simultaneous feed. */
class ScreenAssetRadar(private val assets:List<String> = listOf("BTCUSD","ETHBTC","XAUUSD","USOIL","XAGUSD","EURUSD","USDJPY","GBPUSD")){
    data class Observation(val at:Long,val action:String,val score:Int,val cost:Double)
    data class Choice(val target:String?,val allowCurrent:Boolean,val status:String)
    private val samples=linkedMapOf<String,Observation>()
    fun clear(){samples.clear()}
    fun record(base:String,at:Long,action:String,score:Int,cost:Double){
        if(base in assets)samples[base]=Observation(at,action,score,cost)
    }
    fun choose(current:String,now:Long,excluded:Set<String>):Choice{
        val available=assets.filter{it !in excluded}
        val fresh=samples.filterValues{now-it.at in 0L..120_000L}
        val remaining=available.filter{it !in fresh}
        val progress=available.count{it in fresh}
        if(remaining.isNotEmpty()){
            val next=remaining.firstOrNull{it!=current}
            return Choice(next,false,"RADAR: $progress/${available.size} | "+(next?:"grafik kutilmoqda"))
        }
        val best=available.mapNotNull{base->fresh[base]?.let{base to it}}
            .filter{it.second.action in listOf("BUY","SELL") && it.second.cost.isFinite()}
            .maxWithOrNull(compareBy<Pair<String,Observation>>{it.second.score-it.second.cost*25}.thenBy{it.second.at})
        if(best!=null)return Choice(best.first,best.first==current,"RADAR: ${best.first} ${best.second.action} ${best.second.score}/100")
        val next=available.filter{it!=current}.minByOrNull{fresh[it]?.at?:0L}
        return Choice(next,false,"RADAR: $progress/${available.size} | mos signal yo‘q")
    }
}

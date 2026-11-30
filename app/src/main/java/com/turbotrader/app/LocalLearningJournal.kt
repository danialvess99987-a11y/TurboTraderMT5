package com.turbotrader.app
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Local bounded diagnostic history; not account- or strategy-attributed. */
object LocalLearningJournal {
    private val samples=linkedMapOf<String,LearningEngine.Sample>()
    private var prefs:android.content.SharedPreferences?=null
    @Synchronized fun bind(context:Context) {
        if(prefs!=null) return
        prefs=context.applicationContext.getSharedPreferences("quant_observed_history_v1",Context.MODE_PRIVATE)
        try {
            val a=JSONArray(prefs?.getString("rows","[]")?:"[]")
            for(i in 0 until a.length()){
                val x=a.getJSONObject(i)
                val key=x.getString("key"); val symbol=x.getString("symbol"); val pnl=x.getDouble("pnl")
                if(pnl.isFinite()) samples[key]=LearningEngine.Sample(key,symbol,pnl)
            }
        } catch(_:Exception){}
    }
    @Synchronized fun add(rows:List<LearningEngine.Sample>) {
        var changed=false
        for(r in rows) if(!samples.containsKey(r.key)){samples[r.key]=r;changed=true}
        while(samples.size>1000){samples.remove(samples.keys.first());changed=true}
        if(changed){
            val a=JSONArray()
            samples.values.forEach { a.put(JSONObject().put("key",it.key).put("symbol",it.symbol).put("pnl",it.pnl)) }
            prefs?.edit()?.putString("rows",a.toString())?.apply()
        }
    }
    @Synchronized fun summary():String {
        val s=LearningEngine.stats(samples.values.toList())
        return if(s.samples==0) "Tarix kuzatuvi: tasdiqlangan qator yo‘q" else "Tarix kuzatuvi: "+s.samples+" noyob qator | "+s.wins+" yutuq | ko‘ringan P/L "+java.lang.String.format(java.util.Locale.US,"%+.2f",s.net)+" (hisob/valyuta/strategiya tasdiqlanmagan)"
    }
}

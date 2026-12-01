package com.turbotrader.app

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Private rolling sampled history. Never merge sampled and imported native candles. */
object LiveMt5History {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val reducer=LiveBarAccumulator()
    private val history=ConcurrentHashMap<String,List<LiveBarAccumulator.Completed>>()
    private val queue=Channel<LiveBarAccumulator.Completed>(64)
    @Volatile private var ctx:Context?=null
    @Volatile var enabled=false
        private set
    @Volatile private var ready=false
    @Volatile private var lastSymbol=""
    @Volatile private var lastAt=0L
    @Volatile private var dropped=0
    private fun folder(c:Context)=File(c.noBackupFilesDir,"mt5_live_sampled").apply{mkdirs()}
    @Synchronized fun bind(context:Context){
        if(ctx!=null)return
        val c=context.applicationContext;ctx=c
        enabled=c.getSharedPreferences("mt5_live_history",0).getBoolean("enabled",true)
        scope.launch {
            folder(c).listFiles()?.filter{it.name.endsWith(".csv")}?.forEach{file->
                try{
                    val key=BrokerHistoryFormat.exactSymbol(file.name.removeSuffix(".csv"))?:return@forEach
                    if(file.length()>512*1024L)return@forEach
                    val rows=file.readLines().mapNotNull{line->
                        val p=line.split(',')
                        if(p.size!=7)return@mapNotNull null
                        val ts=p[0].toLongOrNull()?:return@mapNotNull null
                        val prices=p.subList(1,5).map{it.toDoubleOrNull()?:return@mapNotNull null}
                        val count=p[5].toIntOrNull()?:return@mapNotNull null
                        val spread=p[6].toDoubleOrNull()?:return@mapNotNull null
                        val bar=AdaptiveResearch.Bar(ts,prices[0],prices[1],prices[2],prices[3])
                        if(ts%300000L!=0L||ts>System.currentTimeMillis()-300000L||!AdaptiveResearch.valid(listOf(bar))||
                            count<LiveBarAccumulator.MIN_SAMPLES||!spread.isFinite()||spread<=0||spread>300)return@mapNotNull null
                        LiveBarAccumulator.Completed(key,bar,count,spread)
                    }.distinctBy{it.bar.timeMs}.sortedBy{it.bar.timeMs}.takeLast(1500)
                    history[key]=rows
                }catch(_:Exception){}
            }
            ready=true
            for(row in queue){
                try{
                    val rows=(history[row.symbol].orEmpty()+row).distinctBy{it.bar.timeMs}.sortedBy{it.bar.timeMs}.takeLast(1500)
                    val file=AtomicFile(File(folder(c),row.symbol+".csv"))
                    val stream=file.startWrite()
                    try{
                        val writer=stream.bufferedWriter(Charsets.UTF_8)
                        for(x in rows){
                            val b=x.bar
                            writer.appendLine(listOf(b.timeMs,b.open,b.high,b.low,b.close,x.samples,x.maxSpreadBps).joinToString(","))
                        }
                        writer.flush();file.finishWrite(stream)
                    }catch(e:Exception){file.failWrite(stream);throw e}
                    history[row.symbol]=rows
                    MarketIntelEngine.forceRefreshNow()
                }catch(_:Exception){dropped++}
            }
        }
    }
    @Synchronized fun setEnabled(value:Boolean){
        enabled=value;reducer.reset();lastAt=0L
        ctx?.getSharedPreferences("mt5_live_history",0)?.edit()?.putBoolean("enabled",value)?.apply()
    }
    @Synchronized fun interrupt(){reducer.reset();lastAt=0L}
    @Synchronized fun offer(symbol:String,tf:String,at:Long,bid:Double,ask:Double){
        if(!enabled||!ready||tf!="M5"){interrupt();return}
        val key=BrokerHistoryFormat.exactSymbol(symbol)?:run{interrupt();return}
        lastSymbol=key;lastAt=at
        val row=reducer.offer(key,at,bid,ask)?:return
        if(!queue.trySend(row).isSuccess)dropped++
    }
    fun symbols():List<String> = history.keys.toList()
    fun snapshot(symbol:String?):List<LiveBarAccumulator.Completed>{
        val key=BrokerHistoryFormat.exactSymbol(symbol.orEmpty())?:return emptyList()
        return history[key].orEmpty()
    }
    @Synchronized fun summary(symbol:String?):String{
        val key=BrokerHistoryFormat.exactSymbol(symbol.orEmpty())?:lastSymbol
        val rows=snapshot(key)
        val state=if(!enabled)"OFF" else if(System.currentTimeMillis()-lastAt in 0L..12000L)"YIG‘ILMOQDA" else "GRAFIK KUTILMOQDA"
        return "MT5 EKRAN | "+ScreenChartResearch.summary(key)+"\nOCR "+state+" | "+key+" "+rows.size+"/750 | "+reducer.progress()+if(dropped>0)" | xato "+dropped else ""
    }
}

package com.turbotrader.app

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import android.os.SystemClock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object BrokerHistoryStore {
    data class Snapshot(val symbol:String,val count:Int,val bars:List<AdaptiveResearch.Bar>)
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    @Volatile private var ctx:Context?=null
    private val syncRequests=Channel<String>(Channel.CONFLATED)
    private val syncState=ConcurrentHashMap<String,String>()
    private val attempts=HashMap<String,Long>()
    private val native=ConcurrentHashMap<String,Snapshot>()
    @Volatile var collecting=false
        private set
    @Volatile private var screenCount=0
    private var previous:BrokerHistoryFormat.ScreenBar?=null
    private var lastFrame=0L
    private val screenKeys=HashSet<String>()
    private fun folder(c:Context)=File(c.noBackupFilesDir,"mt5_history").apply{mkdirs()}
    @Synchronized fun bind(context:Context){
        if(ctx!=null)return
        val c=context.applicationContext;ctx=c
        scope.launch {
            val dir=folder(c)
            dir.listFiles()?.filter{it.name.endsWith(".native.csv")}?.forEach{f->
                try{
                    if(f.length()<=BrokerHistoryFormat.MAX_BYTES){
                        val data=BrokerHistoryFormat.parse(f.readText(),System.currentTimeMillis())
                        if(f.name==data.symbol+".native.csv")publish(data)
                    }
                }catch(_:Exception){}
            }
            val f=File(dir,"screen_observations.csv")
            if(f.exists()&&f.length()<16*1024*1024L)synchronized(screenKeys){
                f.useLines{seq->seq.drop(1).forEach{line->
                    val p=line.split(',')
                    if(p.size==7)screenKeys.add(p[0]+","+p[1])
                }}
                screenCount=screenKeys.size
            }
            MarketIntelEngine.forceRefreshNow()
            // One background transfer at a time; frame producer never waits for network.
            for(symbol in syncRequests){
                val now=SystemClock.elapsedRealtime()
                val last=attempts[symbol]
                if(last!=null && now-last<30_000L)continue
                attempts[symbol]=now
                try{sync(symbol)}catch(_:Exception){syncState[symbol]="SYNC xato"}
            }
        }
    }
    fun requestSync(symbol:String){
        val key=BrokerHistoryFormat.exactSymbol(symbol)?:return
        if(ctx!=null)syncRequests.trySend(key)
    }
    fun liveSummary(symbol:String?):String{
        val key=BrokerHistoryFormat.exactSymbol(symbol.orEmpty())?:return "MT5 native: grafik kutilmoqda"
        val s=snapshot(key)
        val age=s?.bars?.lastOrNull()?.let{System.currentTimeMillis()-it.timeMs}
        val fresh=age!=null && age in 300000L..600000L
        return "MT5 native: "+(s?.count?:0)+"/750 | "+(if(fresh)"YANGI" else syncState[key]?:"SYNC kutilmoqda")
    }
    private fun publish(data:BrokerHistoryFormat.History){
        native[data.symbol]=Snapshot(data.symbol,data.bars.size,data.bars.takeLast(1500))
    }
    fun symbols():List<String> = native.keys.toList()
    fun snapshot(symbol:String?):Snapshot?{
        val key=BrokerHistoryFormat.exactSymbol(symbol.orEmpty())?:return null
        return native[key]
    }
    fun sync(symbol:String):Snapshot?{
        val c=ctx?:return snapshot(symbol)
        val key=BrokerHistoryFormat.exactSymbol(symbol)?:return null
        val cfg=GptGatewayStore.load(c)?:run{syncState[key]="Gateway sozlanmagan";return snapshot(key)}
        val cached=snapshot(key)
        val now=System.currentTimeMillis()
        // Avoid repeated downloads during the same completed-bar interval.
        if(cached!=null && cached.bars.size>=750 && cached.bars.lastOrNull()?.timeMs==now/300000L*300000L-300000L){syncState[key]="YANGI";return cached}
        syncState[key]="SYNC"
        val fresh=BrokerHistoryClient.pull(cfg,key)?:run{syncState[key]="Manba javobi yo‘q/eskirgan";return snapshot(key)}
        synchronized(this){
            val current=snapshot(key)
            val oldTail=current?.bars?.lastOrNull()?.timeMs?:0L
            val newTail=fresh.bars.last().timeMs
            if(newTail>oldTail || (newTail==oldTail && fresh.bars.size>(current?.bars?.size?:0))){
                persist(c,fresh)
                publish(fresh)
                MarketIntelEngine.forceRefreshNow()
            }
        }
        syncState[key]="SYNC OK"
        return snapshot(key)
    }
    @Synchronized fun setCollecting(value:Boolean):Boolean{
        if(value&&Mt5AccessibilityService.isTurboRunning)return false
        collecting=value;previous=null;lastFrame=0L
        return true
    }
    @Synchronized fun observe(symbol:String,tf:String,blocks:List<String>,frame:Long){
        if(!collecting||Mt5AccessibilityService.isTurboRunning||frame<=lastFrame)return
        val oldFrame=lastFrame
        lastFrame=frame
        val candidate=blocks.mapNotNull{BrokerHistoryFormat.screenBar(symbol,tf,it)}.distinct().singleOrNull()
        val old=previous
        previous=candidate
        if(candidate==null||old!=candidate||frame-oldFrame !in 100L..6000L)return
        val c=ctx?:return
        scope.launch{
            synchronized(screenKeys){
                val k=candidate.symbol+","+candidate.brokerClock
                if(k in screenKeys || screenKeys.size>=100000)return@synchronized
                val f=File(folder(c),"screen_observations.csv")
                try{
                    if(f.length()>=16*1024*1024L)return@synchronized
                    if(!f.exists())f.writeText("symbol,broker_clock,open,high,low,close,source\n")
                    f.appendText(listOf(candidate.symbol,candidate.brokerClock,candidate.open,candidate.high,
                        candidate.low,candidate.close,"MT5_SCREEN_OCR_UNVERIFIED").joinToString(",")+"\n")
                    screenKeys.add(k);screenCount=screenKeys.size
                }catch(_:Exception){}
            }
        }
    }
    fun summary(symbol:String?):String{
        val s=snapshot(symbol)
        val total=native.values.sumOf{it.count}
        val current=if(s==null)"joriy aktivda native tarix yo‘q" else
            s.symbol+" "+s.count+" sham"
        return "MT5 tarix: "+total+" MT5 sham | "+current+" | OCR: "+screenCount+" (tasdiqlanmagan)"
    }
    private fun persist(context:Context,data:BrokerHistoryFormat.History){
        val f=AtomicFile(File(folder(context),data.symbol+".native.csv"))
        val stream=f.startWrite()
        try{
            val writer=stream.bufferedWriter(Charsets.UTF_8)
            writer.appendLine(BrokerHistoryFormat.HEADER)
            for(b in data.bars)writer.appendLine(listOf(data.symbol,b.timeMs,b.open,b.high,b.low,b.close).joinToString(","))
            writer.flush();f.finishWrite(stream)
        }catch(e:Exception){f.failWrite(stream);throw e}
    }
    fun importNative(context:Context,uri:Uri):String{
        if(Mt5AccessibilityService.isTurboRunning)return "Avval robotni STOP qiling"
        return try{
            val data=context.contentResolver.openInputStream(uri)?.use{input->
                val out=java.io.ByteArrayOutputStream()
                val buf=ByteArray(8192)
                while(true){
                    val n=input.read(buf);if(n<0)break
                    require(out.size()+n<=BrokerHistoryFormat.MAX_BYTES)
                    out.write(buf,0,n)
                }
                BrokerHistoryFormat.parse(out.toString("UTF-8"),System.currentTimeMillis())
            }?:return "MT5 fayli ochilmadi"
            if(Mt5AccessibilityService.isTurboRunning)return "Robot faol — import bekor"
            synchronized(this){
                persist(context,data)
                publish(data)
            }
            MarketIntelEngine.forceRefreshNow()
            data.symbol+": "+data.bars.size+" M5 sham import qilindi (fayl manbasi operatorga bog‘liq)"
        }catch(_:Exception){"MT5 CSV rad etildi: format, vaqt, narx yoki hajmni tekshiring"}
    }
}

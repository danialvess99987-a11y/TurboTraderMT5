package com.turbotrader.app

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.time.Instant
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** Opt-in local OCR observations, not a broker tick feed or broker fill record.
 * No account ID, balance, credentials, network upload, or screenshots.
 */
object BrokerObservationLog {
    private const val HEADER="time,symbol,bid,ask,mode,action,regime,score,setup,source\n"
    private const val MAX_BYTES=8_000_000L
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val queue=Channel<String>(256)
    private val mutex=Any()
    private val written=AtomicLong()
    private val dropped=AtomicLong()
    @Volatile private var ctx:Context?=null
    @Volatile var enabled=false
        private set
    private var worker:Job?=null
    @Synchronized fun bind(context:Context){
        if(ctx!=null)return
        ctx=context.applicationContext
        enabled=context.getSharedPreferences("broker_obs_settings",Context.MODE_PRIVATE).getBoolean("enabled",false)
        worker=scope.launch{
            for(row in queue){
                if(!enabled)continue
                try{
                    synchronized(mutex){
                        val c=ctx?:return@synchronized
                        val file=File(c.filesDir,"broker_observations.csv")
                        if(file.length()>=MAX_BYTES){
                            val old=File(c.filesDir,"broker_observations.previous.csv")
                            if(old.exists()&&!old.delete())throw java.io.IOException("rotation")
                            if(!file.renameTo(old))throw java.io.IOException("rotation")
                        }
                        if(!file.exists())file.writeText(HEADER)
                        file.appendText(row)
                        written.incrementAndGet()
                    }
                }catch(_:Exception){dropped.incrementAndGet()}
            }
        }
    }
    @Synchronized fun setEnabled(value:Boolean){
        enabled=value
        ctx?.getSharedPreferences("broker_obs_settings",Context.MODE_PRIVATE)?.edit()?.putBoolean("enabled",value)?.apply()
    }
    private fun field(s:String)=s.replace(Regex("[^A-Za-z0-9_.-]"),"_").take(40)
    fun offer(symbol:String,tf:String,bid:Double,ask:Double,sig:ExnessSignal,mode:BrainMode){
        if(!enabled||tf!="M5"||bid<=0||ask<bid||!bid.isFinite()||!ask.isFinite())return
        if(!MarketIntelEngine.isAllowedAsset(symbol))return
        val side=if(sig.action in listOf("BUY","SELL"))sig.action else "WAIT"
        val setup=MarketIntelEngine.getPickFor(symbol)?.scalpEvidence?.setup?.name?:"NONE"
        val row=listOf(Instant.now().toString(),field(symbol),bid.toString(),ask.toString(),
            mode.name,side,sig.regime.name,sig.confidence.toString(),setup,"MT5_UI_OCR").joinToString(",")+"\n"
        if(!queue.trySend(row).isSuccess)dropped.incrementAndGet()
    }
    fun summary()="Broker yozuvi: "+(if(enabled)"YOQILGAN" else "O‘CHIRILGAN")+
        " | sessiyada ${written.get()} yozuv | ${dropped.get()} o‘tkazilgan (OCR)"
    fun export(context:Context,uri:Uri):Boolean { return try{
        synchronized(mutex){
            val file=File(context.filesDir,"broker_observations.csv")
            val old=File(context.filesDir,"broker_observations.previous.csv")
            if(!file.exists()&&!old.exists())return false
            val stream=context.contentResolver.openOutputStream(uri,"w")?:return false
            stream.use{out->
                out.write(HEADER.toByteArray(Charsets.UTF_8))
                for(f in listOf(old,file))if(f.exists())f.bufferedReader().use{reader->
                    reader.readLine()
                    while(true){val line=reader.readLine()?:break
                        out.write((line+"\n").toByteArray(Charsets.UTF_8))}
                }
            }
        };true
    }catch(_:Exception){false} }
}

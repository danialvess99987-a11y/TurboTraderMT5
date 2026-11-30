package com.turbotrader.app

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt
import kotlin.math.max

/** Causal feature schema shared with research/research_lab.py. No trading side effects. */
object ModelFeatures {
    val names=listOf("r1","r3","r12","ema_gap","vol12","range","position")
    fun latest(input:List<AdaptiveResearch.Bar>,observed:Long):FloatArray? {
        if(input.isEmpty()||observed<=0||input.zipWithNext().any{(a,b)->a.timeMs>=b.timeMs})return null
        val all=input.filter{it.timeMs+300_000L<=observed}
        if(all.size<61||observed-all.last().timeMs>600_000L)return null
        var start=all.lastIndex
        while(start>0 && all[start].timeMs-all[start-1].timeMs==300_000L)start--
        val b=all.subList(start,all.size)
        if(b.size<61||!AdaptiveResearch.valid(b))return null
        val c=b.map{it.close}
        val i=c.lastIndex
        fun pct(k:Int)=(c[i]/c[i-k]-1)*1e4
        fun ema(span:Int):Double {
            val a=2.0/(span+1);var v=c.first()
            for(j in 1..i)v=a*c[j]+(1-a)*v
            return v
        }
        val rets=(i-11..i).map{(c[it]/c[it-1]-1)*1e4}
        val mean=rets.average()
        val vol=sqrt(rets.sumOf{(it-mean)*(it-mean)}/11)
        val last=b.last();val range=last.high-last.low
        if(range<=0)return null
        val vals=doubleArrayOf(pct(1),pct(3),pct(12),(ema(9)-ema(26))/c[i]*1e4,vol,range/c[i]*1e4,(c[i]-last.low)/range)
        if(vals.any{!it.isFinite()})return null
        return vals.map{it.toFloat()}.toFloatArray().takeIf{a->a.all{it.isFinite()}}
    }
}

/**
 * Bundled, explicitly approved model assets only. APK signature provides package integrity;
 * manifest digest additionally checks model bytes. No remote model download or promotion.
 * Output is shadow diagnostics, never an order signal. Missing model is a normal state.
 */
object OnDeviceModel {
    @Volatile private var context:Context?=null
    private sealed class Loaded {
        data class Ready(val session:OrtSession,val lock:Any=Any()):Loaded()
        data class Absent(val reason:String):Loaded()
    }
    private val loaded=ConcurrentHashMap<String,Loaded>()
    fun bind(c:Context){context=c.applicationContext}
    private fun read(input:InputStream,maxSize:Int):ByteArray=input.use{
        val out=ByteArrayOutputStream();val buf=ByteArray(8192)
        while(true){val n=it.read(buf);if(n<0)break
            if(out.size()+n>maxSize)throw IllegalArgumentException("asset too large")
            out.write(buf,0,n)}
        out.toByteArray()
    }
    private fun load(c:Context,base:String):Loaded {
        return try {
            val manifest=JSONObject(read(c.assets.open("models/$base.json"),16384).toString(Charsets.UTF_8))
            if(manifest.optString("asset")!=base || manifest.optString("schema")!="m5-nextbar-v1" ||
                !manifest.optBoolean("approved",false) || manifest.optBoolean("synthetic",true))
                return Loaded.Absent("ONNX: model tasdiqlanmagan")
            val arr=manifest.optJSONArray("features")?:return Loaded.Absent("ONNX: schema yo‘q")
            if((0 until arr.length()).map{arr.getString(it)}!=ModelFeatures.names)
                return Loaded.Absent("ONNX: schema mos emas")
            val data=read(c.assets.open("models/$base.onnx"),8_000_000)
            val hash=MessageDigest.getInstance("SHA-256").digest(data).joinToString(""){String.format(Locale.US,"%02x",it.toInt() and 255)}
            if(hash!=manifest.optString("sha256"))return Loaded.Absent("ONNX: hash mos emas")
            val env=OrtEnvironment.getEnvironment()
            val session=OrtSession.SessionOptions().use{opt->
                opt.setIntraOpNumThreads(1);opt.setInterOpNumThreads(1)
                env.createSession(data,opt)
            }
            if(session.inputNames!=setOf("input")){session.close();return Loaded.Absent("ONNX: input mos emas")}
            Loaded.Ready(session)
        }catch(_:java.io.FileNotFoundException){Loaded.Absent("ONNX: tasdiqlangan model yo‘q")}
        catch(e:Exception){Loaded.Absent("ONNX: ${e.javaClass.simpleName}")}
        catch(_:LinkageError){Loaded.Absent("ONNX: runtime mos emas")}
    }
    fun report(base:String,bars:List<AdaptiveResearch.Bar>,observed:Long):String {
        val c=context?:return "ONNX: kontekst yo‘q"
        if(base !in MarketIntelEngine.ALLOWED_BASES)return "ONNX: aktiv mos emas"
        val model=loaded.getOrPut(base){load(c,base)}
        if(model is Loaded.Absent)return model.reason
        if(model !is Loaded.Ready)return "ONNX: model yo‘q"
        val feat=ModelFeatures.latest(bars,observed)?:return "ONNX: to‘liq tarix yo‘q"
        return try{
            synchronized(model.lock){
                OnnxTensor.createTensor(OrtEnvironment.getEnvironment(),arrayOf(feat)).use{tensor->
                    model.session.run(mapOf("input" to tensor)).use{res->
                        val raw=res.get(0).value
                        val pred=when(raw){
                            is FloatArray->raw.singleOrNull()
                            is Array<*>->(raw.singleOrNull() as? FloatArray)?.singleOrNull()
                            else->null
                        }
                        if(pred==null||!pred.isFinite())"ONNX: natija mos emas"
                        else String.format(Locale.US,"ONNX shadow M5: %+.2fbp (savdo signali emas)",pred)
                    }
                }
            }
        }catch(e:Exception){"ONNX: ${e.javaClass.simpleName}"}
        catch(_:LinkageError){"ONNX: runtime mos emas"}
    }
}

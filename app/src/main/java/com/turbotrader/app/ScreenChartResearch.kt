package com.turbotrader.app

import android.graphics.Bitmap
import android.os.SystemClock
import com.google.mlkit.vision.text.Text
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicBoolean

/** One bounded visual pass per 15 seconds, independent of trade/exit logic. */
object ScreenChartResearch {
    private data class Snapshot(val key:String,val at:Long,val bars:List<ChartPixelHistory.Candle>,val axisLabels:Int,val axisOk:Boolean,val advisory:GptResearchSnapshot?)
    @Volatile private var latest:Snapshot?=null
    @Volatile private var lastAttempt= -15_000L
    private val busy=AtomicBoolean(false)
    private val price=Regex("""\d{1,7}[.,]\d{1,8}""")
    fun offer(scope:CoroutineScope,symbol:String,frame:Bitmap,ocr:Text,at:Long){
        val key=BrokerHistoryFormat.exactSymbol(symbol)?:return
        val now=SystemClock.elapsedRealtime()
        if(now-lastAttempt<15_000L||!busy.compareAndSet(false,true))return
        lastAttempt=now
        val w=frame.width;val h=frame.height
        // POCO C65 portrait MT5 layout: chart between header and bottom time axis.
        val right=(w*.80).toInt();val top=(h*.19).toInt();val bottom=(h*.81).toInt()
        if(right !in 100..2000||bottom-top !in 100..2400){busy.set(false);return}
        val lines=ocr.textBlocks.flatMap{it.lines}
        val tokens=lines.flatMap{line-> listOf(line.text to line.boundingBox)+line.elements.map{it.text to it.boundingBox}}
        val labels=tokens.mapNotNull{(text,box)->
            val rect=box?:return@mapNotNull null
            if(rect.left<w*.78||rect.centerY() !in top..bottom)return@mapNotNull null
            val raw=text.trim()
            if(!price.matches(raw))return@mapNotNull null
            val v=raw.replace(',','.').toDoubleOrNull()?:return@mapNotNull null
            ChartPixelHistory.Axis((rect.centerY()-top).toDouble(),v)
        }.distinctBy{it.y.toInt()}
        val pixels=try{IntArray(right*(bottom-top)).also{frame.getPixels(it,0,right,0,top,right,bottom-top)}}
        catch(_:Exception){busy.set(false);return}
        val job=scope.launch(Dispatchers.Default){
            try{
                val bars=ChartPixelHistory.read(pixels,right,bottom-top,labels)
                val advisor=MarketIntelEngine.visualAdvisory(key,bars,at)
                latest=Snapshot(key,at,bars,labels.size,ChartPixelHistory.axisValid(labels),advisor)
            }finally{busy.set(false)}
        }
        job.invokeOnCompletion{busy.set(false)}
    }
    fun advisory(symbol:String?):GptResearchSnapshot?{
        val key=BrokerHistoryFormat.exactSymbol(symbol.orEmpty())?:return null
        val s=latest?:return null
        return s.advisory?.takeIf{s.key==key && System.currentTimeMillis()-s.at in 0L..45_000L && it.valid(System.currentTimeMillis())}
    }
    fun summary(symbol:String):String{
        val s=latest
        if(s==null||s.key!=symbol||System.currentTimeMillis()-s.at !in 0L..45_000L)return "grafik tahlili kutilmoqda"
        return when{!s.axisOk->"narx shkalasi: ${s.axisLabels} OCR, mos kelmadi";s.bars.isEmpty()->"shkala OK, sham shakli aniqlanmadi";else->"ko‘rinadigan ${s.bars.size} sham (taxmin)"}
    }
}

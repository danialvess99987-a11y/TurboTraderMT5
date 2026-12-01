package com.turbotrader.app

import android.graphics.Bitmap
import com.google.mlkit.vision.text.Text
import kotlin.math.*

/** Current clean MT5 frame only. No synthetic timestamps, API or external quotes. */
object ScreenChartResearch {
    private data class Snapshot(val key:String,val at:Long,val bars:List<ChartPixelHistory.Candle>,val axis:Boolean,val width:Int,val reason:String)
    @Volatile private var latest:Snapshot?=null
    private val price=Regex("""\d{1,7}[.,]\d{1,8}""")
    fun clear(){latest=null}
    fun capture(symbol:String,frame:Bitmap,ocr:Text,at:Long){
        val key=BrokerHistoryFormat.exactSymbol(symbol)?:return
        val w=frame.width;val h=frame.height
        // Recorded MT5 canvas starts below the one-click bar at 16.3%, not 19.5%.
        // The price-axis boundary varies with the number of digits in the symbol.
        val top=(h*.164).toInt();val bottom=(h*.808).toInt()
        if(bottom-top !in 100..2400)return
        val lines=ocr.textBlocks.flatMap{it.lines}
        val tokens=lines.flatMap{line->listOf(line.text to line.boundingBox)+line.elements.map{it.text to it.boundingBox}}
        val axisBoxes=tokens.mapNotNull{(text,box)->
            val r=box?:return@mapNotNull null
            if(r.left<w*.76||r.centerY() !in top..bottom||!price.matches(text.trim()))null else r.left
        }.sorted()
        val right=if(axisBoxes.size>=3)(axisBoxes[axisBoxes.size/2]-w*.007).toInt().coerceIn((w*.76).toInt(),(w*.86).toInt()) else (w*.80).toInt()
        if(right !in 100..2000)return
        val labels=tokens.mapNotNull{(text,box)->
            val r=box?:return@mapNotNull null
            if(r.left<right||r.centerY() !in top..bottom)return@mapNotNull null
            val raw=text.trim()
            if(!price.matches(raw))return@mapNotNull null
            val v=raw.replace(',','.').toDoubleOrNull()?:return@mapNotNull null
            ChartPixelHistory.Axis((r.centerY()-top).toDouble(),v)
        }.distinctBy{it.price}.distinctBy{(it.y/4).roundToInt()}
        val pixels=IntArray(right*(bottom-top))
        frame.getPixels(pixels,0,right,0,top,right,bottom-top)
        val bars=ChartPixelHistory.read(pixels,right,bottom-top,labels)
        val axis=ChartPixelHistory.axisValid(labels)
        val reason=when{!axis->"Narx shkalasi tasdiqlanmadi";bars.isEmpty()->"Shamlar aniqlanmadi";else->"${bars.size} ko‘rinadigan yopilgan sham (piksel taxmini)"}
        latest=Snapshot(key,at,bars,axis,right,reason)
    }
    fun result(symbol:String,tf:String,bid:Double,ask:Double,now:Long):ScreenMathStrategy.Result{
        val s=latest
        if(tf!="M5"||s==null||s.key!=BrokerHistoryFormat.exactSymbol(symbol)||!VisionGuard.frameFresh(s.at,now))
            return ScreenMathStrategy.Result(reason="Yangi tasdiqlangan M5 kadr kerak")
        if(s.bars.isEmpty())return ScreenMathStrategy.Result(reason=s.reason)
        val contiguous=ChartViewportQuality.recentRun(s.bars)
        return ScreenMathStrategy.evaluate(if(contiguous.size>=ScreenMathStrategy.MIN_BARS)contiguous else s.bars,bid,ask)
    }
    fun quality(symbol:String,tf:String,bid:Double,ask:Double,now:Long):ChartViewportQuality.Sample {
        val s=latest
        if(tf!="M5"||s==null||s.key!=BrokerHistoryFormat.exactSymbol(symbol)||!VisionGuard.frameFresh(s.at,now))return ChartViewportQuality.Sample(ChartViewportQuality.Issue.BAD_FRAME)
        return ChartViewportQuality.inspect(s.axis,s.bars,s.width,result(symbol,tf,bid,ask,now))
    }
    fun summary(symbol:String):String {
        val s=latest?:return "SCREEN QUANT: grafik kutilmoqda"
        if(s.key!=BrokerHistoryFormat.exactSymbol(symbol)||!VisionGuard.frameFresh(s.at,System.currentTimeMillis()))return "SCREEN QUANT: yangi kadr kutilmoqda"
        return "SCREEN QUANT: "+s.reason
    }
}

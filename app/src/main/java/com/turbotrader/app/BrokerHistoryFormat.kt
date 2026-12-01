package com.turbotrader.app

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.util.Locale

object BrokerHistoryFormat {
    const val HEADER="symbol,time_utc_ms,open,high,low,close"
    const val MAX_BARS=100000
    const val MAX_BYTES=16*1024*1024
    data class History(val symbol:String,val bars:List<AdaptiveResearch.Bar>)
    fun exactSymbol(raw:String):String?{
        val s=raw.uppercase(Locale.US)
        return s.takeIf{raw==raw.trim() && Regex("[A-Za-z]{5,6}[mM]?").matches(raw) &&
            VisionGuard.exactBase(s)!=null}
    }
    fun parse(text:String,now:Long):History{
        require(text.length<=MAX_BYTES && now>300000L)
        val lines=text.lineSequence().iterator()
        require(lines.hasNext()&&lines.next().removePrefix("\uFEFF").trimEnd('\r')==HEADER)
        var symbol=""
        val bars=ArrayList<AdaptiveResearch.Bar>()
        var last=0L
        while(lines.hasNext()){
            val line=lines.next().trimEnd('\r')
            if(line.isEmpty())continue
            require(line.length<=256&&bars.size<MAX_BARS)
            val p=line.split(',')
            require(p.size==6)
            val s=exactSymbol(p[0])?:throw IllegalArgumentException("symbol")
            if(symbol.isEmpty())symbol=s
            require(s==symbol)
            val ts=p[1].toLongOrNull()?:throw IllegalArgumentException("time")
            require(ts>last&&ts%300000L==0L&&ts<=now-300000L)
            val v=p.drop(2).map{it.toDoubleOrNull()?:throw IllegalArgumentException("price")}
            val b=AdaptiveResearch.Bar(ts,v[0],v[1],v[2],v[3])
            require(AdaptiveResearch.valid(listOf(b)))
            bars.add(b);last=ts
        }
        require(bars.isNotEmpty())
        return History(symbol,bars)
    }
    data class ScreenBar(val symbol:String,val brokerClock:String,val open:Double,val high:Double,val low:Double,val close:Double)
    private val date=DateTimeFormatter.ofPattern("uuuu.MM.dd HH:mm",Locale.US).withResolverStyle(ResolverStyle.STRICT)
    fun screenBar(symbol:String,tf:String,block:String):ScreenBar?{
        val s=exactSymbol(symbol)?:return null
        if(tf!="M5"||block.length>4000)return null
        val time=Regex("(?<!\\d)(\\d{4}\\.\\d{2}\\.\\d{2} \\d{2}:\\d{2})(?!\\d)").findAll(block)
            .map{it.groupValues[1]}.distinct().toList().singleOrNull()?:return null
        val dt=try{LocalDateTime.parse(time,date)}catch(_:Exception){return null}
        if(dt.minute%5!=0)return null
        fun value(label:String):Double? {
            val pattern=Regex("(?im)^\\s*(?:"+label+")\\s*[:=]?\\s*([0-9]+[.,][0-9]+|[0-9]+)\\s*$")
            val values=pattern.findAll(block).mapNotNull{it.groupValues[1].replace(',','.').toDoubleOrNull()}.toList()
            return values.singleOrNull()?.takeIf{it.isFinite()&&it>0}
        }
        val o=value("Open|Открытие")?:return null
        val h=value("High|Максимум")?:return null
        val l=value("Low|Минимум")?:return null
        val c=value("Close|Закрытие")?:return null
        if(h<maxOf(o,c)||l>minOf(o,c)||l>h)return null
        return ScreenBar(s,time,o,h,l,c)
    }
}

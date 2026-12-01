package com.turbotrader.app

import kotlin.math.abs
import kotlin.math.roundToInt

/** Visual estimates only. No time or source provenance is invented. */
object ChartPixelHistory {
    data class Axis(val y:Double,val price:Double)
    data class Candle(val x:Int,val open:Double,val high:Double,val low:Double,val close:Double)
    private data class Scale(val slope:Double,val intercept:Double) {
        fun at(y:Int)=intercept+slope*y
    }
    private fun scale(labels:List<Axis>):Scale? {
        val a=labels.filter{it.y.isFinite()&&it.price.isFinite()&&it.price>0}
            .distinctBy{it.y.roundToInt()}.sortedBy{it.y}
        if(a.size<3||a.last().y-a.first().y<60)return null
        val slopes=a.zipWithNext().mapNotNull{(u,v)->
            ((v.price-u.price)/(v.y-u.y)).takeIf{it.isFinite()&&it<0}
        }.sorted()
        if(slopes.size!=a.size-1)return null
        val s=slopes[slopes.size/2]
        val intercepts=a.map{it.price-s*it.y}.sorted()
        val z=intercepts[intercepts.size/2]
        if(a.any{abs((z+s*it.y-it.price)/s)>2.5})return null
        return Scale(s,z)
    }
    private fun color(p:Int):Int {
        val r=p ushr 16 and 255;val g=p ushr 8 and 255;val b=p and 255
        return when {
            r>=100&&r-g>=35&&r-b>=25->-1
            g>=65&&g-r>=30&&g>=b-20->1
            else->0
        }
    }
    /** Input is a chart-only crop, with axis y coordinates relative to that crop. */
    fun read(pixels:IntArray,w:Int,h:Int,labels:List<Axis>):List<Candle>{
        if(w !in 100..2000||h !in 100..2400||pixels.size!=w*h)return emptyList()
        val sc=scale(labels)?:return emptyList()
        val mask=ByteArray(pixels.size)
        val columns=IntArray(w)
        for(y in 0 until h){
            val off=y*w
            var n=0
            for(x in 0 until w){
                val v=color(pixels[off+x]);mask[off+x]=v.toByte()
                if(v!=0)n++
            }
            // Quote / SL / TP / grid overlays spanning the chart are not candles.
            if(n>w/4)mask.fill(0,off,off+w)
            else for(x in 0 until w)if(mask[off+x].toInt()!=0)columns[x]++
        }
        val out=ArrayList<Candle>()
        var x=1
        while(x<w-1){
            if(columns[x]<2){x++;continue}
            val l=x
            while(x<w-1&&columns[x]>=2)x++
            val r=x-1
            val width=r-l+1
            // Skip edge fragments, zoomed-out single-pixel bars and merged shapes.
            if(l<=1||r>=w-2||width !in 2..30)continue
            var pos=0;var neg=0
            for(y in 0 until h)for(j in l..r){
                val v=mask[y*w+j].toInt()
                if(v==1)pos++ else if(v== -1)neg++
            }
            val direction=if(pos>neg)1 else -1
            if(minOf(pos,neg)>maxOf(pos,neg)/10)continue
            var top=h;var bottom= -1;var bodyTop=h;var bodyBottom= -1
            for(y in 0 until h){
                var n=0
                for(j in l..r)if(mask[y*w+j].toInt()==direction)n++
                if(n>0){top=minOf(top,y);bottom=maxOf(bottom,y)}
                if(n>=maxOf(2,(width+1)/2)){bodyTop=minOf(bodyTop,y);bodyBottom=maxOf(bodyBottom,y)}
            }
            if(bodyBottom<bodyTop||bottom<=top||top==0||bottom==h-1)continue
            val o=sc.at(if(direction==1)bodyBottom else bodyTop)
            val close=sc.at(if(direction==1)bodyTop else bodyBottom)
            val high=sc.at(top);val low=sc.at(bottom)
            if(low>0&&high>=maxOf(o,close)&&low<=minOf(o,close))
                out.add(Candle((l+r)/2,o,high,low,close))
        }
        // Rightmost candidate may still be forming. Never present it as closed.
        return if(out.size>=4)out.dropLast(1) else emptyList()
    }
}

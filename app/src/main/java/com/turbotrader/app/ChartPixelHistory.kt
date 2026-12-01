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
    // Colored Bid/Ask tags and occasional OCR errors must not invalidate an otherwise
    // consistent price axis. Require a strict majority and at least three labels.
    private fun scale(labels:List<Axis>):Scale? {
        val a=labels.filter{it.y.isFinite()&&it.price.isFinite()&&it.price>0}
            .distinctBy{it.y.roundToInt()}.sortedBy{it.y}.take(64)
        if(a.size<3||a.last().y-a.first().y<60)return null
        var best:List<Axis> = emptyList()
        var bestError=Double.POSITIVE_INFINITY
        for(i in 0 until a.lastIndex)for(j in i+1 until a.size){
            val u=a[i];val v=a[j]
            if(v.y-u.y<60)continue
            val s=(v.price-u.price)/(v.y-u.y)
            if(!s.isFinite()||s>=0)continue
            val z=u.price-s*u.y
            val inliers=a.filter{abs((z+s*it.y-it.price)/s)<=3.5}
            if(inliers.size<3)continue
            val error=inliers.sumOf{abs((z+s*it.y-it.price)/s)}
            if(inliers.size>best.size||(inliers.size==best.size&&error<bestError)){
                best=inliers;bestError=error
            }
        }
        if(best.size<maxOf(3,(a.size*3+4)/5)||best.last().y-best.first().y<60)return null
        val my=best.map{it.y}.average();val mp=best.map{it.price}.average()
        val variance=best.sumOf{(it.y-my)*(it.y-my)}
        val s=best.sumOf{(it.y-my)*(it.price-mp)}/variance
        val z=mp-s*my
        if(!s.isFinite()||s>=0||best.any{abs((z+s*it.y-it.price)/s)>3.5})return null
        return Scale(s,z)
    }
    fun axisValid(labels:List<Axis>)=scale(labels)!=null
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
            for(x in 0 until w)mask[off+x]=color(pixels[off+x]).toByte()
            // Remove continuous horizontal colored lines, not rows containing
            // many separate candle bodies at similar prices.
            var j=0
            while(j<w){
                val v=mask[off+j]
                if(v.toInt()==0){j++;continue}
                val start=j
                while(j<w&&mask[off+j]==v)j++
                if(j-start>=maxOf(32,w/4))mask.fill(0,off+start,off+j)
            }
            for(x in 0 until w)if(mask[off+x].toInt()!=0)columns[x]++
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
        // MT5 uses a neutral white cross for an unchanged open/close (doji).
        // Recover only a visibly measured cross in a single missing candle slot.
        // No interpolated candles, and no white-background / grid inference.
        val gaps=out.zipWithNext{a,b->b.x-a.x}.sorted()
        val pitch=gaps.getOrNull(gaps.size/2)?:0
        if(pitch>=6 && out.size>=10){
            val recovered=mutableListOf<Candle>()
            for((a,b) in out.zipWithNext()){
                if(b.x-a.x !in (pitch*1.8).toInt()..(pitch*2.2).toInt())continue
                val cx=(a.x+b.x)/2
                val half=(pitch*.43).toInt().coerceAtLeast(2)
                fun white(x:Int,y:Int):Boolean{
                    val p=pixels[y*w+x];val r=p ushr 16 and 255;val g=p ushr 8 and 255;val bl=p and 255
                    return minOf(r,g,bl)>=170&&maxOf(r,g,bl)-minOf(r,g,bl)<=28
                }
                if(cx-half<2||cx+half>=w-2)continue
                val runs=mutableListOf<IntRange>()
                var y=(h*.09).toInt()
                while(y<h-2){
                    if(!(white(cx,y)||white(cx-1,y)||white(cx+1,y))){y++;continue}
                    val start=y
                    while(y<h-2&&(white(cx,y)||white(cx-1,y)||white(cx+1,y)))y++
                    if(y-start>=8)runs.add(start until y)
                }
                if(runs.size!=1)continue
                val run=runs.single()
                if(run.last-run.first>h*.45||run.first<=(h*.09).toInt()||run.last>=h-3)continue
                val bodies=run.filter{yy->
                    val count=(cx-half..cx+half).count{xx->white(xx,yy)}
                    count>=maxOf(3,(pitch*.45).toInt()) && !white(cx-half-1,yy)&&!white(cx+half+1,yy)
                }
                if(bodies.isEmpty()||bodies.size>4||bodies.last()-bodies.first()+1!=bodies.size)continue
                if(run.first>=bodies.first()||run.last<=bodies.last())continue
                // A colored body would conflict with this neutral observation.
                if((run.first..run.last).any{yy->(cx-half..cx+half).any{xx->mask[yy*w+xx].toInt()!=0}})continue
                val p=sc.at((bodies.first()+bodies.last())/2)
                val high=sc.at(run.first);val low=sc.at(run.last)
                if(low>0&&high>=p&&p>=low)recovered.add(Candle(cx,p,high,low,p))
            }
            out.addAll(recovered);out.sortBy{it.x}
        }
        // Rightmost candidate may still be forming. Never present it as closed.
        return if(out.size>=4)out.dropLast(1) else emptyList()
    }
}

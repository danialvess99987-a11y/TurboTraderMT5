package com.turbotrader.app

/** Diagnostic colored-component candidates. The extent is in the sampled
 * grid, not a verified plot, wick, candle count or a gesture target. */
internal data class FusionCandlePixelReport(val width: Int,val height: Int,
    val count: Int,val extent: FusionScreenRect,
    val components: List<FusionScreenRect> = emptyList(),
    val geometry: FusionChartGeometryCandidate? = null)

internal object FusionCandlePixelProbe {
    const val MAX_PIXELS=240_000

    private fun color(p: Int): Byte {
        val r=p ushr 16 and 255
        val g=p ushr 8 and 255
        val b=p and 255
        if (p ushr 24 < 200) return 0
        return when {
            g-r>=40 && g-b>=12 && g>=80 -> 1
            r-g>=40 && r-b>=25 && r>=90 -> 2
            else -> 0
        }
    }

    fun read(width: Int,height: Int,pixels: IntArray,
             excluded: List<FusionScreenRect>): FusionCandlePixelReport? {
        if (width < 40 || height < 40 || width.toLong()*height > MAX_PIXELS ||
            pixels.size != width*height || excluded.size > 200) return null
        if (excluded.any { !it.valid || it.left < 0 || it.top < 0 ||
                it.right > width || it.bottom > height }) return null
        val mask=ByteArray(pixels.size) { color(pixels[it]) }
        for (r in excluded) for (y in r.top until r.bottom)
            mask.fill(0,y*width+r.left,y*width+r.right)
        val queue=IntArray(mask.size)
        var count=0
        val components=ArrayList<FusionScreenRect>()
        var minX=width; var maxX=-1; var minY=height; var maxY=-1
        for (i in mask.indices) {
            val target=mask[i]
            if (target.toInt()==0) continue
            var head=0; var tail=1
            queue[0]=i; mask[i]=0
            var l=width; var r=-1; var t=height; var b=-1
            fun add(index: Int) {
                if (mask[index]==target) { mask[index]=0; queue[tail++]=index }
            }
            while (head<tail) {
                val k=queue[head++]
                val x=k%width; val y=k/width
                l=minOf(l,x); r=maxOf(r,x); t=minOf(t,y); b=maxOf(b,y)
                if (x>0) add(k-1)
                if (x+1<width) add(k+1)
                if (y>0) add(k-width)
                if (y+1<height) add(k+width)
            }
            val cw=r-l+1; val ch=b-t+1
            if (cw in 2..maxOf(2,width/20) && ch in 3..height/3 &&
                ch*2>=cw && tail>=6 && tail*4>=cw*ch) {
                count++
                if (components.size < 512) components.add(FusionScreenRect(l,t,r+1,b+1))
                minX=minOf(minX,l); maxX=maxOf(maxX,r)
                minY=minOf(minY,t); maxY=maxOf(maxY,b)
            }
        }
        if (count<3) return null
        return FusionCandlePixelReport(width,height,count,
            FusionScreenRect(minX,minY,maxX+1,maxY+1),
            if (components.size==count) components.toList() else emptyList())
    }
}

package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class ChartPixelHistoryTest {
    private val w=120
    private val h=150
    private val green=0xff229988.toInt()
    private val red=0xffdd4433.toInt()
    private val axis=listOf(ChartPixelHistory.Axis(20.0,1.20),ChartPixelHistory.Axis(70.0,1.15),ChartPixelHistory.Axis(120.0,1.10))
    private fun sample():IntArray{
        val p=IntArray(w*h){-1}
        for(i in 0..5){
            val x=10+i*15;val color=if(i%2==0)green else red
            for(y in 35..95)p[y*w+x]=color
            for(y in 48..82)for(j in x-2..x+2)p[y*w+j]=color
        }
        return p
    }
    @Test fun detectsBodiesAndWicksWithoutLastCandidate(){
        val bars=ChartPixelHistory.read(sample(),w,h,axis)
        assertEquals(5,bars.size)
        assertTrue(bars[0].open<bars[0].close)
        assertTrue(bars[1].open>bars[1].close)
        assertEquals(1.185,bars[0].high,1e-9)
        assertEquals(1.125,bars[0].low,1e-9)
    }
    @Test fun toleratesOneColoredQuoteOrOcrOutlier(){
        val labels=axis+ChartPixelHistory.Axis(100.0,1.178)
        assertTrue(ChartPixelHistory.axisValid(labels))
        assertEquals(5,ChartPixelHistory.read(sample(),w,h,labels).size)
    }
    @Test fun rejectsInconsistentScale(){
        assertTrue(ChartPixelHistory.read(sample(),w,h,axis.dropLast(1)).isEmpty())
        assertTrue(ChartPixelHistory.read(sample(),w,h,axis.dropLast(1)+ChartPixelHistory.Axis(120.0,1.08)).isEmpty())
    }
    @Test fun readsMeasuredNeutralDojiButNotAnEmptySlot(){
        val width=240;val height=200
        val p=IntArray(width*height){0xff000000.toInt()}
        for(i in 0..16){
            val x=12+i*12
            if(i==10)continue
            val color=if(i%2==0)green else red
            for(y in 60..125)p[y*width+x]=color
            for(y in 80..105)for(j in x-3..x+3)p[y*width+j]=color
        }
        val a=listOf(ChartPixelHistory.Axis(20.0,1.20),ChartPixelHistory.Axis(90.0,1.13),ChartPixelHistory.Axis(160.0,1.06))
        val blank=ChartPixelHistory.read(p,width,height,a)
        assertFalse(blank.any{it.x==132})
        for(y in 60..125)p[y*width+132]=-1
        for(x in 129..135)p[95*width+x]=-1
        val bars=ChartPixelHistory.read(p,width,height,a)
        val doji=bars.single{it.x==132}
        assertEquals(doji.open,doji.close,0.0)
        assertEquals(1.125,doji.close,1e-9)
        assertEquals(16,bars.size)
    }
}

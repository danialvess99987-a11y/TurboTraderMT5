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
}

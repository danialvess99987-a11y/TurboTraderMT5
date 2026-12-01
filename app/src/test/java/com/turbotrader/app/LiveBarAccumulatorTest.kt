package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class LiveBarAccumulatorTest {
    private val start=3000000L
    @Test fun completeObservedBucket(){
        val a=LiveBarAccumulator()
        for(i in 0..59)assertNull(a.offer("XAUUSDm",start+i*5000,100.0+(i%5)*.01,100.05+(i%5)*.01))
        val b=a.offer("XAUUSDm",start+300000,100.0,100.05)
        assertNotNull(b);assertEquals(60,b!!.samples)
        assertEquals(100.04,b.bar.high,1e-8)
        assertEquals(100.0,b.bar.low,1e-8)
        assertEquals(start,b.bar.timeMs)
    }
    @Test fun noGapOrPartialOrFlatCandles(){
        for(kind in 0..2){
            val a=LiveBarAccumulator()
            for(i in 0..59){
                if(kind==0&&i in 20..25 || kind==1&&i<5)continue
                val bid=if(kind==2)100.0 else 100.0+(i%5)*.01
                a.offer("XAUUSDm",start+i*5000,bid,bid+.05)
            }
            assertNull(a.offer("XAUUSDm",start+300000,100.0,100.05))
        }
    }
    @Test fun diagnosticShowsIncompleteBucket(){
        val a=LiveBarAccumulator()
        a.offer("ETHBTCm",start+25000,0.028,0.02801)
        assertTrue(a.progress().contains("namuna 1"))
        a.offer("ETHBTCm",start+300000,0.028,0.02801)
        assertTrue(a.progress().contains("oralig‘i"))
        a.reset()
        assertTrue(a.progress().contains("uzildi"))
    }
    @Test fun assetChangeNeverCompletesPriorAsset(){
        val a=LiveBarAccumulator()
        for(i in 0..59)a.offer("XAUUSDm",start+i*5000,100.0+(i%5)*.01,100.1)
        assertNull(a.offer("BTCUSDm",start+300000,100.0,100.1))
    }
}

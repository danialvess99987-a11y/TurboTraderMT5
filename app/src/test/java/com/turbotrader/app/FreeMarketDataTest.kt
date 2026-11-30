package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class FreeMarketDataTest {
    @Test fun depthRejectsCrossedAndNonFinite(){
        fun l(p:Double,q:Double=1.0)=FreeMarketData.Level(p,q)
        assertNull(FreeMarketData.depth(listOf(l(101.0)),listOf(l(100.0))))
        assertNull(FreeMarketData.depth(listOf(l(99.0,Double.NaN)),listOf(l(101.0))))
        val d=FreeMarketData.depth(listOf(l(99.0,2.0),l(98.0)),listOf(l(101.0),l(102.0)))!!
        assertEquals(200.0,d.spreadBps,1e-9);assertTrue(d.imbalance>0)
    }
    @Test fun rejectsStaleAndFutureSnapshots(){
        assertTrue(FreeMarketData.fresh(100L,150L,60L))
        assertFalse(FreeMarketData.fresh(100L,161L,60L))
        assertFalse(FreeMarketData.fresh(200L,150L,60L))
    }
    @Test fun readsFedFixtureWithoutUnsafeXml(){
        val b="<rss><channel><item><title>Policy release</title><pubDate>Mon, 30 Nov 2026 15:00:00 GMT</pubDate></item></channel></rss>"
        val x=FreeMarketData.parseFed(b.toByteArray())
        assertEquals(1,x.size);assertEquals("Policy release",x.first().title)
        assertTrue(FreeMarketData.parseFed("<!DOCTYPE rss><rss/>".toByteArray()).isEmpty())
    }
}

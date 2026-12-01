package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class DigitalQuantTest {
    private val now=1_800_000_000_000L
    private fun feed(p:Long,n:Int):DigitalQuant.Feed {
        val end=now/p*p
        return DigitalQuant.Feed(List(n){j->
            val t=end-(n-j-1)*p
            val x=100+j*.03+if(j%2==0) .04 else -.04
            DigitalQuant.Bar(t,x,x+.16,x-.16,x+.01)
        },p,now)
    }
    @Test fun excludesOpenCandleAndBrokenHistory(){
        val f=feed(DigitalQuant.M5,100)
        val b=DigitalQuant.contiguous(f,now)
        assertEquals(99,b.size);assertTrue(b.last().at+DigitalQuant.M5<=now)
        val gap=f.copy(bars=f.bars.filterIndexed{j,_->j!=80})
        assertEquals(18,DigitalQuant.contiguous(gap,now).size)
    }
    @Test fun aggregatesOnlyCompleteRealBars(){
        val f=DigitalQuant.contiguous(feed(DigitalQuant.M5,100),now)
        val b=DigitalQuant.aggregate15(f)
        assertEquals(33,b.size)
        assertEquals(f.first().open,b.first().open,0.0)
        assertEquals(f[2].close,b.first().close,0.0)
        assertEquals(32,DigitalQuant.aggregate15(f.filterIndexed{j,_->j!=1}).size)
    }
    @Test fun numericIndicatorsDoNotNeedScreenshot(){
        val a=feed(DigitalQuant.M1,121);val b=feed(DigitalQuant.M5,301)
        val r=DigitalQuant.analyze("BINANCE",a,b,now)
        assertNotNull(r.indicators);assertTrue(r.indicators!!.atr>0);assertEquals(120,r.m1);assertEquals(300,r.m5);assertEquals(80,r.m15)
        assertTrue(DigitalQuant.fresh(r,now))
        assertEquals("WAIT",DigitalQuant.analyze("BINANCE",a.copy(fetchedAt=now-60_000L),b,now).side)
    }
    @Test fun brokerValidationSeparatesPriceAndSpreadFromSignal(){
        val i=DigitalQuant.Indicators(100.0,99.9,99.8,55.0,.5,.1,25.0,.7,99.0,101.0,1)
        val r=DigitalQuant.Report("BINANCE",100.0,now,now,"BUY",90,"test",90,100,30,i)
        assertEquals("BUY",DigitalQuant.brokerCheck(r,99.99,100.01,now,80).side)
        assertEquals("WAIT",DigitalQuant.brokerCheck(r,101.0,101.01,now,80).side)
        assertEquals("WAIT",DigitalQuant.brokerCheck(r,99.8,100.2,now,80).side)
        assertEquals("WAIT",DigitalQuant.brokerCheck(r,99.99,100.01,now+60_000L,80).side)
        assertEquals("WAIT",DigitalQuant.brokerCheck(r.copy(side="WAIT"),99.99,100.01,now,80).side)
    }
}

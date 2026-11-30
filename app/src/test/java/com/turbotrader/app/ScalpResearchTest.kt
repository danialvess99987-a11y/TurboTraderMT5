package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class ScalpResearchTest {
    private fun bars(n:Int)=(1..n).map{i->
        val p=100.0+i*.02;AdaptiveResearch.Bar(i*300_000L,p,p+.2,p-.2,p+.02)
    }
    @Test fun rejectsCostAndSmallSamples(){
        assertFalse(ScalpResearch.passes(ScalpResearch.stats(List(30){9.0})!!))
        assertFalse(ScalpResearch.passes(ScalpResearch.stats(List(10){30.0})!!))
        assertTrue(ScalpResearch.passes(ScalpResearch.stats(List(30){30.0})!!))
    }
    @Test fun signalsCannotReadFuture(){
        val b=bars(100);val i=80
        val changed=b.mapIndexed{j,x->if(j>i)x.copy(close=9999.0,high=10000.0)else x}
        assertEquals(ScalpResearch.signals(b,i),ScalpResearch.signals(changed,i))
    }
    @Test fun rejectsBrokenHistoryAndInsufficientSample(){
        val b=bars(100)
        assertNull(ScalpResearch.evaluate(b,b.last().timeMs+300000))
        val gap=b.toMutableList();gap[80]=gap[80].copy(timeMs=gap[80].timeMs+1)
        assertTrue(ScalpResearch.signals(gap,90).isEmpty())
    }
    @Test fun liveEvidenceMustBeFreshAndCheap(){
        val s=ScalpResearch.stats(List(30){30.0})!!
        val at=1000000L
        val e=ScalpResearch.Evidence(ScalpResearch.Setup.BREAKOUT,1,s,s,s,at)
        assertTrue(ScalpResearch.agrees(e,1,2.0,at+1000))
        assertFalse(ScalpResearch.agrees(e,-1,2.0,at+1000))
        assertFalse(ScalpResearch.agrees(e,1,6.0,at+1000))
        assertFalse(ScalpResearch.agrees(e,1,2.0,at+300001))
        assertFalse(ScalpResearch.agrees(e,1,0.0,at+1000))
    }
}

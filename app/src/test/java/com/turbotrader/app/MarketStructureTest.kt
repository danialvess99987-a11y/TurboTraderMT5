package com.turbotrader.app

import org.junit.Test
import org.junit.Assert.*

class MarketStructureTest {
    private fun bars(n:Int)=(1..n).map{i->
        val p=100.0+i*.1
        AdaptiveResearch.Bar(i*300_000L,p,p+.2,p-.2,p+.05)
    }
    @Test fun causalShape(){
        val b=bars(100);val i=80
        val modified=b.mapIndexed{j,x->if(j>i)x.copy(close=9999.0,high=10000.0)else x}
        assertNotNull(MarketStructure.shape(b,i))
        assertEquals(MarketStructure.shape(b,i),MarketStructure.shape(modified,i))
    }
    @Test fun rejectsGapsAndIncompleteData(){
        val b=bars(120).toMutableList()
        b[110]=b[110].copy(timeMs=b[110].timeMs+1)
        assertNull(MarketStructure.shape(b,119))
        assertNull(MarketStructure.analyze(b,b.last().timeMs))
        assertNull(MarketStructure.analyze(b,b.last().timeMs+300000))
    }
    @Test fun rejectsContradictionAndStaleEvidence(){
        val at=1_000_000L
        val shape=MarketStructure.Shape(MarketStructure.Pattern.BREAK_UP,1,25.0,30.0,0.0)
        val range=MarketStructure.Range(30,25.0,5.0,12.0,3.0)
        val report=MarketStructure.Report(shape,range,range,at)
        assertTrue(MarketStructure.supports(report,1,2.0,at))
        assertFalse(MarketStructure.supports(report,-1,2.0,at))
        assertFalse(MarketStructure.supports(report,1,6.0,at))
        assertFalse(MarketStructure.supports(report,1,2.0,at+300001))
        assertFalse(MarketStructure.supports(report.copy(buy=null),1,2.0,at))
        assertFalse(MarketStructure.supports(report.copy(buy=range.copy(groupedLower=-1.0)),1,2.0,at))
    }
}

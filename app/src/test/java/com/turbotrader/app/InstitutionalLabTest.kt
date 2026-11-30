package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class InstitutionalLabTest {
    private fun series(n:Int):List<AdaptiveResearch.Bar>{
        var price=100.0
        return (1..n).map{i->val o=price;price=o*1.003
            AdaptiveResearch.Bar(i*300_000L,o,maxOf(o,price)*1.0001,minOf(o,price)*0.9999,price)}
    }
    @Test fun actualLibrariesProduceFiniteFeatures(){
        val s=InstitutionalLab.samples(series(500))
        assertTrue(s.size>400)
        assertTrue(s.all{it.feature.rsi in 0.0..100.0 && it.feature.atrBps>0})
    }
    @Test fun futureBarCannotAlterPriorFeatures(){
        val b=series(200)
        val a=InstitutionalLab.samples(b.take(150))
        val c=InstitutionalLab.samples(b)
        assertEquals(a,c.take(a.size))
    }
    @Test fun noReturnAcrossGap(){
        val b=series(200).mapIndexed{i,v->if(i>=100)v.copy(timeMs=v.timeMs+300_000L)else v}
        assertFalse(InstitutionalLab.samples(b).any{it.index==99})
    }
    @Test fun separateResearchBlocksAndSyntheticProfit(){
        val r=InstitutionalLab.evaluate(series(700))
        assertNotNull(r)
        assertEquals(16,r!!.candidates)
        assertTrue(r.stress.mean>0)
        assertTrue(r.test.count>=30)
    }
    @Test fun rejectsInsufficientOrUnordered(){
        assertNull(InstitutionalLab.evaluate(series(100)))
        assertNull(InstitutionalLab.evaluate(series(500).reversed()))
    }
}

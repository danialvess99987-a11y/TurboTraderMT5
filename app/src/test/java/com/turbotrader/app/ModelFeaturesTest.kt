package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class ModelFeaturesTest {
    private fun bars(n:Int)=(1..n).map{i->
        val o=100.0+i;AdaptiveResearch.Bar(i*300_000L,o,o+2,o-1,o+1)
    }
    @Test fun finiteAndCorrectOrder(){
        val b=bars(100)
        val a=ModelFeatures.latest(b,b.last().timeMs+300_000L)!!
        assertEquals(7,a.size)
        assertEquals(((201.0/200.0-1)*1e4).toFloat(),a[0],.001f)
        assertEquals((2.0/3).toFloat(),a[6],.00001f)
        assertTrue(a.all{it.isFinite()})
    }
    @Test fun excludesIncompleteAndFuture(){
        val b=bars(100);val now=b[98].timeMs+300_000L
        assertArrayEquals(ModelFeatures.latest(b.take(99),now)!!,ModelFeatures.latest(b,now)!!,0f)
    }
    @Test fun rejectsGapAndStale(){
        val b=bars(100)
        assertNull(ModelFeatures.latest(b,b.last().timeMs+900_000L))
        val g=b.toMutableList();g[99]=g[99].copy(timeMs=g[99].timeMs+300_000L)
        assertNull(ModelFeatures.latest(g,g.last().timeMs+300_000L))
    }
}

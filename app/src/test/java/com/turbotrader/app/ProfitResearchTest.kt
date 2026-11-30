package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class ProfitResearchTest {
    private fun bars(n:Int, step:Double=0.003):List<AdaptiveResearch.Bar> {
        var p=100.0
        return (0 until n).map { i ->
            val o=p; p=o*(1+step)
            AdaptiveResearch.Bar(300_000L*(i+1),o,maxOf(o,p)*1.0001,minOf(o,p)*0.9999,p)
        }
    }
    @Test fun insufficientHistoryRejected() { val b=bars(100);assertNull(ProfitResearch.evaluate(b,b.last().timeMs+300_000L)) }
    @Test fun completedHistoryOnly() { val b=bars(500);assertNull(ProfitResearch.evaluate(b,b.last().timeMs)) }
    @Test fun validatesSyntheticTrendNotRealProfit() {
        val b=bars(500); val e=ProfitResearch.evaluate(b,b.last().timeMs+300_000L)
        assertNotNull(e);assertTrue(e!!.stress.mean>0);assertTrue(e.holdout.count>=30)
        assertTrue(ProfitResearch.agrees(e,"BUY",2.0))
        assertFalse(ProfitResearch.agrees(e,"SELL",2.0))
        assertFalse(ProfitResearch.agrees(e,"BUY",11.0))
    }
    @Test fun costDestroysSmallEdge() { val b=bars(500,0.0002);assertNull(ProfitResearch.evaluate(b,b.last().timeMs+300_000L)) }
    @Test fun rejectsUnorderedAndStaleHistory() {
        val b=bars(500)
        assertNull(ProfitResearch.evaluate(b.reversed(),b.last().timeMs+300_000L))
        assertNull(ProfitResearch.evaluate(b,b.last().timeMs+900_000L))
    }
    @Test fun stressAndDrawdownCalculatedAfterCosts() {
        val s=ProfitResearch.stats(listOf(20.0,-10.0,15.0),5.0)!!
        assertEquals(10.0/3,s.mean,1e-9);assertEquals(15.0,s.drawdown,1e-9)
        assertEquals(25.0/15,s.factor!!,1e-9)
        assertNull(ProfitResearch.stats(listOf(Double.NaN),5.0))
    }
    @Test fun latestGapRejectsSignal() {
        val b=bars(500).toMutableList()
        b[b.lastIndex]=b.last().copy(timeMs=b.last().timeMs+300_000L)
        assertNull(ProfitResearch.evaluate(b,b.last().timeMs+300_000L))
    }
}

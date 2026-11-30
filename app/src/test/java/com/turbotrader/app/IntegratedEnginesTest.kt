package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class IntegratedEnginesTest {
    @Test fun forecastUsesEarlierCompletedSamples() {
        val bars=(0..49).map { i -> val p=100.0+i; AdaptiveResearch.Bar((i+1)*300000L,p,p+1.1,p-0.1,p+1) }
        val f=PredictiveEngine.estimate(bars,5.0)!!
        assertEquals(1,f.side)
        assertTrue(f.samples<=bars.size-21)
        assertTrue(f.lower95 in 0.0..1.0)
        assertTrue(f.posterior<1)
        assertNull(PredictiveEngine.estimate(bars.take(21),5.0))
    }
    @Test fun riskPreservesConfiguredLimits() {
        val b=RiskEngine.basket(1.5,6.0,50.0)!!
        assertEquals(0.8,b.breakEven,0.00001)
        assertEquals(12.0,b.lossPct!!,0.00001)
        assertEquals("SL",RiskEngine.exitReason(-26.41,1.5,6.0))
        assertTrue(RiskEngine.withinLot(0.01,3,0.05))
        assertFalse(RiskEngine.withinLot(0.16,3,0.05))
    }
    @Test fun executionSeparatesRequestsAndObservedExposure() {
        val req=ExecutionEngine.Request("USDJPY","BUY",0.01,3,123)
        val row=ExecutionEngine.position("USDJPYm, buy 0.03")!!
        assertTrue(ExecutionEngine.observe(req,listOf(row)).matchesRequestedVolume)
        assertFalse(ExecutionEngine.observe(req,listOf(row.copy(side="SELL"))).matchesRequestedVolume)
        assertFalse(ExecutionEngine.observe(req,emptyList()).matchesRequestedVolume)
        assertNull(ExecutionEngine.position("USDJPYm buy"))
    }
    @Test fun journalDeduplicatesAndDoesNotUseFloatingPnl() {
        val s=LearningEngine.sample("USDJPYm","BUY",0.01,"2026.11.30 12:00:00","159.555 → 159.560",1.0)!!
        assertEquals(1,LearningEngine.stats(listOf(s,s)).samples)
        assertNull(LearningEngine.sample("USDJPYm","BUY",0.01,"","159.555 → 159.560",1.0))
    }
}

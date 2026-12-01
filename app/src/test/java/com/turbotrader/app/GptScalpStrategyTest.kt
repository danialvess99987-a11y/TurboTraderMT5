package com.turbotrader.app
import org.junit.Test
import org.junit.Assert.*
class GptScalpStrategyTest {
    @Test fun rejectsMissingAndInvalidHistory(){
        assertNull(GptScalpStrategy.signal(emptyList(),0))
        assertNull(GptScalpStrategy.evaluate(emptyList(),1000000L))
        assertFalse(GptScalpStrategy.allows(null,1,1.0,1000000L))
    }
    @Test fun checksCostSideAndFreshness(){
        val stats=ScalpResearch.Stats(20,5.0,1.0,2.0,10.0)
        val e=GptScalpStrategy.Evidence(GptScalpStrategy.Setup(1,30.0,.5,"PULLBACK"),stats,stats,stats,1000000L)
        assertTrue(GptScalpStrategy.allows(e,1,3.0,1000001L))
        assertFalse(GptScalpStrategy.allows(e,-1,3.0,1000001L))
        assertFalse(GptScalpStrategy.allows(e,1,6.0,1000001L))
        assertFalse(GptScalpStrategy.allows(e,1,3.0,1300001L))
        assertFalse(GptScalpStrategy.allows(e,1,Double.NaN,1000001L))
    }
    @Test fun refusesGapsAndFutureBars(){
        val b=(0..800).map{AdaptiveResearch.Bar(300000L*(it+1),100.0,100.1,99.9,100.0)}
        assertNull(GptScalpStrategy.signal(b,179))
        assertNull(GptScalpStrategy.signal(b.filterIndexed{i,_->i!=700},799))
        assertNull(GptScalpStrategy.evaluate(b,300000L*100))
    }
}
class OrderBatchPolicyTest {
    @Test fun countsAndLotCaps(){
        assertEquals(listOf(1,3,5),OrderBatchPolicy.choices)
        for(n in listOf(1,3,5)){
            assertTrue(OrderBatchPolicy.allows(.01,n,.05))
            assertEquals(.5*n,OrderBatchPolicy.target(.5,n),1e-9)
            assertEquals(2.0*n,OrderBatchPolicy.target(2.0,n),1e-9)
        }
        assertFalse(OrderBatchPolicy.allows(.02,5,.05))
        assertFalse(OrderBatchPolicy.allows(.01,2,.05))
        assertFalse(OrderBatchPolicy.allows(Double.NaN,3,.05))
    }
}

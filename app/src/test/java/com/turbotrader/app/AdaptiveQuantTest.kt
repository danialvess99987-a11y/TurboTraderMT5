package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class AdaptiveQuantTest {
    @Test fun radarCannotFallThroughToWrongAsset() {
        val c=QuantCoordinator.Candidate("GBPUSD","SELL ▼",93)
        assertEquals(QuantCoordinator.Route.SWITCH_ASSET,QuantCoordinator.route(true,"XAUUSD",c,"BUY",false,true))
        assertEquals(QuantCoordinator.Route.WAIT_DIRECTION,QuantCoordinator.route(true,"GBPUSD",c,"BUY",false,true))
        assertEquals(QuantCoordinator.Route.LOCAL,QuantCoordinator.route(true,"GBPUSD",c,"SELL",false,true))
        assertEquals(QuantCoordinator.Route.MANAGE_POSITIONS,QuantCoordinator.route(true,"XAUUSD",c,"BUY",true,true))
        assertEquals(QuantCoordinator.Route.LOCAL,QuantCoordinator.route(false,"XAUUSD",c,"BUY",false,true))
        assertEquals(QuantCoordinator.Route.WAIT_SIGNAL,QuantCoordinator.route(true,"XAUUSD",null,"BUY",false,true))
    }
    private fun bars()=(0..39).map { i ->
        val open=100.0+i
        AdaptiveResearch.Bar((i+1)*300_000L,open,open+1.1,open-0.1,open+1)
    }
    @Test fun noFutureLeakAndCosts() {
        val b=bars()
        assertTrue(AdaptiveResearch.valid(b))
        assertEquals(AdaptiveResearch.votes(b.take(22),21),AdaptiveResearch.votes(b,21))
        val free=AdaptiveResearch.backtest(b,AdaptiveResearch.Strategy.TREND,0.0)!!
        val cost=AdaptiveResearch.backtest(b,AdaptiveResearch.Strategy.TREND,5.0)!!
        assertTrue(free.trades>0)
        assertEquals(free.netBps-free.trades*5.0,cost.netBps,0.000001)
        assertNull(AdaptiveResearch.backtest(b.filterIndexed { i,_ -> i!=10 },AdaptiveResearch.Strategy.TREND,5.0))
        assertNull(AdaptiveResearch.backtest(b,AdaptiveResearch.Strategy.TREND,-1.0))
    }
}

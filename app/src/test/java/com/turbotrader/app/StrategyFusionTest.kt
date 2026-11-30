package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test
class StrategyFusionTest {
    private fun bars(n:Int)=(1..n).map{i->
        val p=100.0+i*.1;AdaptiveResearch.Bar(i*300_000L,p,p+.3,p-.2,p+.12)
    }
    @Test fun causalAndNoGaps(){
        val b=bars(220);val i=180
        assertNotNull(StrategyFusion.features(b,i))
        assertEquals(StrategyFusion.features(b,i),StrategyFusion.features(b.mapIndexed{j,x->if(j>i)x.copy(close=9999.0,high=10000.0)else x},i))
        val gap=b.toMutableList();gap[170]=gap[170].copy(timeMs=gap[170].timeMs+1)
        assertNull(StrategyFusion.features(gap,i))
    }
    @Test fun distinctRegimesAndNoForcedSignals(){
        val f=StrategyFusion.Features(20.0,1.2,.7,1,60.0,1,1,1,1,1,0)
        val a=StrategyFusion.candidates(f)
        assertEquals(1,a[ScalpResearch.Setup.STRICT_BREAKOUT])
        assertEquals(1,a[ScalpResearch.Setup.EFFICIENT_TREND])
        assertEquals(0,a[ScalpResearch.Setup.VOLATILITY_BREAKOUT])
        assertEquals(1,StrategyFusion.candidates(f.copy(volRatio=2.0))[ScalpResearch.Setup.VOLATILITY_BREAKOUT])
        assertEquals(0,StrategyFusion.candidates(f.copy(h1Trend=-1))[ScalpResearch.Setup.STRICT_BREAKOUT])
        assertTrue(StrategyFusion.candidates(f.copy(atrBps=1.0)).isEmpty())
        assertTrue(StrategyFusion.candidates(f.copy(volRatio=.2)).isEmpty())
    }
}

package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class ScreenMathStrategyTest {
    private fun bars(n:Int)=List(n){i->val p=100.0+i*.10;ChartPixelHistory.Candle(5+i*8,p,p+.4,p-.4,p+.10)}
    @Test fun insufficientHistoryWaits(){assertEquals("WAIT",ScreenMathStrategy.evaluate(bars(29),102.9,103.0).action)}
    @Test fun invalidQuoteWaits(){assertEquals("WAIT",ScreenMathStrategy.evaluate(bars(32),104.0,103.0).action)}
    @Test fun gapWaits(){val b=bars(32).toMutableList();b[20]=b[20].copy(x=b[20].x+30);assertTrue(ScreenMathStrategy.evaluate(b,103.2,103.21).reason.contains("oralig‘i"))}
    @Test fun wideSpreadWaits(){assertTrue(ScreenMathStrategy.evaluate(bars(32),103.2,104.0).reason.contains("Spread"))}
    @Test fun priceMismatchWaits(){assertTrue(ScreenMathStrategy.evaluate(bars(32),120.0,120.01).reason.contains("uzoq"))}
    @Test fun indicatorsAreFiniteAndDeterministic(){val b=bars(32);val x=ScreenMathStrategy.evaluate(b,103.2,103.21);assertEquals(x,ScreenMathStrategy.evaluate(b,103.2,103.21));assertTrue(x.atr>0);assertTrue(x.ema9>x.ema21);assertTrue(x.rsi in 0.0..100.0);assertTrue(x.adx in 0.0..100.000001)}
}

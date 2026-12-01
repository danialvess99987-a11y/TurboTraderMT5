package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class ChartAutoFitTest {
    private fun sample(issue:ChartViewportQuality.Issue,n:Int=15,g:Double=20.0)=ChartViewportQuality.Sample(issue,n,g)
    @Test fun choosesZoomAndNeverUsesSameFrameTwice(){
        val f=ChartAutoFit()
        val s=sample(ChartViewportQuality.Issue.TOO_FEW)
        assertEquals(ChartAutoFit.Move.ZOOM_OUT,f.decide("X",100,1000,s).move)
        assertEquals(ChartAutoFit.State.WAIT,f.decide("X",100,2000,s).state)
        assertEquals(ChartAutoFit.Move.ZOOM_IN,f.decide("Y",200,2000,sample(ChartViewportQuality.Issue.TOO_DENSE)).move)
    }
    @Test fun capsAttemptsAndRecovers(){
        val f=ChartAutoFit()
        val s=sample(ChartViewportQuality.Issue.NO_CANDLES)
        repeat(5){assertEquals(ChartAutoFit.State.MOVE,f.decide("X",it.toLong(),1000L+it*1000L,s).state)}
        assertEquals(ChartAutoFit.State.EXHAUSTED,f.decide("X",6,7000,s).state)
        assertEquals(ChartAutoFit.State.EXHAUSTED,f.decide("X",7,8000,s).state)
        assertEquals(ChartAutoFit.State.READY,f.decide("X",8,9000,sample(ChartViewportQuality.Issue.READY)).state)
        assertEquals(ChartAutoFit.State.MOVE,f.decide("X",9,10000,s).state)
    }
    @Test fun badFrameDoesNotGesture(){
        assertEquals(ChartAutoFit.State.WAIT,ChartAutoFit().decide("X",1,1000,sample(ChartViewportQuality.Issue.BAD_FRAME)).state)
    }
    @Test fun latestContiguousRunRequiresThirtyRealCandles(){
        val b=List(45){i->ChartPixelHistory.Candle(i*8+(if(i>=5)8 else 0),100.0,101.0,99.0,100.5)}
        assertEquals(40,ChartViewportQuality.recentRun(b).size)
        val r=ScreenMathStrategy.Result(atr=.5,reason="Spread ATR ning 35% dan katta")
        assertEquals(ChartViewportQuality.Issue.READY,ChartViewportQuality.inspect(true,b,500,r).issue)
        assertEquals(ChartViewportQuality.Issue.AXIS,ChartViewportQuality.inspect(false,b,500,r).issue)
    }
    @Test fun offsetScrollsTowardLatest(){
        val f=ChartAutoFit()
        assertEquals(ChartAutoFit.Move.PAN_NEWEST,f.decide("X",1,1000,sample(ChartViewportQuality.Issue.PRICE_OFFSET)).move)
    }
}

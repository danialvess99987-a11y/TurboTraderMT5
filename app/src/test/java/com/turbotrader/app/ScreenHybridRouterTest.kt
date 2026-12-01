package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class ScreenHybridRouterTest {
    private val a=ScreenHybridRouter.Candidate("XAUUSD","BUY",82)
    private val b=ScreenHybridRouter.Candidate("BTCUSD","SELL",90)
    @Test fun keepsTargetInsteadOfRepeatedSwitches(){
        val r=ScreenHybridRouter()
        assertEquals(a,r.choose(1000,"EURUSD",listOf(a),"WAIT"))
        assertEquals(a,r.choose(2000,"XAUUSD",listOf(a,b),"WAIT"))
        assertEquals(a,r.choose(3000,"XAUUSD",listOf(a,b),"BUY"))
        assertEquals(b,r.choose(20000,"XAUUSD",listOf(a,b),"WAIT"))
    }
    @Test fun noInternetCandidateMeansNoTarget(){
        val r=ScreenHybridRouter()
        assertNull(r.choose(1,"XAUUSD",emptyList(),"BUY"))
        assertNull(r.choose(2,"XAUUSD",listOf(a.copy(score=50)),"BUY"))
    }
    @Test fun invalidatedDirectionCannotStayLatched(){
        val r=ScreenHybridRouter()
        assertEquals(a,r.choose(1,"XAUUSD",listOf(a),"BUY"))
        assertEquals(b,r.choose(2,"XAUUSD",listOf(b),"BUY"))
    }
}

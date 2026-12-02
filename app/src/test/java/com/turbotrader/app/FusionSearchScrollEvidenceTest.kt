package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionSearchScrollEvidenceTest {
    @Test fun sameResultsCannotAuthorizeAnotherScroll() {
        val e = FusionSearchScrollEvidence()
        val first = listOf("ICE@1","XAUUSD@2")
        assertTrue(e.mayDispatch(7,"XAUUSD",first))
        e.dispatched(7,"XAUUSD",first)
        assertFalse(e.mayDispatch(7,"XAUUSD",first.reversed()))
        assertFalse(e.mayDispatch(7,"XAUUSD",first + first))
        assertTrue(e.mayDispatch(7,"XAUUSD",listOf("OANDA@1")))
    }
    @Test fun changedWindowOrQueryCannotReusePriorEvidence() {
        val e = FusionSearchScrollEvidence()
        e.dispatched(7,"XAUUSD",listOf("ICE@1"))
        assertFalse(e.mayDispatch(8,"XAUUSD",listOf("ICE@2")))
        assertFalse(e.mayDispatch(7,"EURUSD",listOf("ICE@2")))
        e.reset()
        assertTrue(e.mayDispatch(8,"EURUSD",listOf("ICE@2")))
    }
    @Test fun emptyEvidenceNeverAuthorizesScroll() {
        val e = FusionSearchScrollEvidence()
        assertFalse(e.mayDispatch(7,"XAUUSD",emptyList()))
        assertFalse(e.mayDispatch(-1,"XAUUSD",listOf("ICE@1")))
        assertFalse(e.mayDispatch(7,"",listOf("ICE@1")))
    }
}

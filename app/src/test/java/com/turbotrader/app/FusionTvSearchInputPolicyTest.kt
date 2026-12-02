package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionTvSearchInputPolicyTest {
    private fun match(vararg labels: String) =
        FusionTvSearchInputPolicy.matches(labels.toList(),true,false,true,true)
    @Test fun explicitSearchLabelsAccepted() {
        assertTrue(match("Search symbol"))
        assertTrue(match("Поиск символа"))
    }
    @Test fun conflictingOrUnlabeledFieldsRejected() {
        assertFalse(match("Search symbol","Email"))
        assertFalse(match("Search"))
        assertFalse(match())
    }
    @Test fun passwordHiddenDisabledAndNonEditableFieldsRejected() {
        val labels=listOf("Search symbol")
        assertFalse(FusionTvSearchInputPolicy.matches(labels,true,true,true,true))
        assertFalse(FusionTvSearchInputPolicy.matches(labels,true,false,false,true))
        assertFalse(FusionTvSearchInputPolicy.matches(labels,true,false,true,false))
        assertFalse(FusionTvSearchInputPolicy.matches(labels,false,false,true,true))
    }
    @Test fun inputAcceptsOnlyTickerSyntax() {
        assertTrue(FusionTvSearchInputPolicy.validTicker("XAUUSD"))
        assertTrue(FusionTvSearchInputPolicy.validTicker("WTICOUSD"))
        assertFalse(FusionTvSearchInputPolicy.validTicker("OANDA:XAUUSD"))
        assertFalse(FusionTvSearchInputPolicy.validTicker("XAUUSD EURUSD"))
        assertFalse(FusionTvSearchInputPolicy.validTicker(""))
    }
    @Test fun exactQueryNeverAcceptsAnotherTickerOrProvider() {
        assertTrue(FusionTvSearchInputPolicy.exactQuery("XAUUSD"," xauusd "))
        assertFalse(FusionTvSearchInputPolicy.exactQuery("XAUUSD","EURUSD"))
        assertFalse(FusionTvSearchInputPolicy.exactQuery("XAUUSD","OANDA:XAUUSD"))
        assertFalse(FusionTvSearchInputPolicy.exactQuery("XAUUSD",null))
        assertFalse(FusionTvSearchInputPolicy.exactQuery("",""))
    }
}

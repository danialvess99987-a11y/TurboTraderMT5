package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionRefreshedOandaRowTest {
    private fun matches(vararg labels: String) =
        FusionTvOandaPolicy.refreshedRowMatches("XAUUSD",labels.toList(),
            setOf("ICE","FOREXCOM","VANTAGE"))

    @Test fun explicitProviderAndTickerAccepted() {
        assertTrue(matches("XAUUSD","OANDA"))
        assertTrue(matches("OANDA:XAUUSD"))
    }
    @Test fun changedProviderRejected() {
        assertFalse(matches("XAUUSD","ICE"))
        assertFalse(matches("XAUUSD","OANDA","VANTAGE"))
    }
    @Test fun changedTickerRejected() {
        assertFalse(matches("EURUSD","OANDA"))
        assertFalse(matches("XAUUSDm","OANDA"))
    }
    @Test fun duplicateTargetRejected() {
        assertFalse(matches("XAUUSD","XAUUSD","OANDA"))
    }
    @Test fun explicitUnknownCompetingProviderRejected() {
        assertFalse(matches("OANDA:XAUUSD","OTHER:XAUUSD"))
    }
}

package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionChartHeaderParserTest {
    private fun parse(vararg rows: String) =
        FusionChartHeaderParser.parse(rows.toList(),"XAUUSD")

    @Test fun exactTickerAndTimeframe() {
        assertEquals("M5",parse("OANDA:XAUUSD","5m")?.timeframe)
        assertEquals("M15",parse("OANDA:XAUUSD · 15m")?.timeframe)
        assertEquals("M1",parse("OANDA:XAUUSD","M1")?.timeframe)
    }
    @Test fun wrongProviderOrMissingProvider() {
        assertNull(parse("FOREXCOM:XAUUSD","5m"))
        assertNull(parse("XAUUSD","5m"))
    }
    @Test fun wrongOrConflictingSymbol() {
        assertNull(parse("OANDA:XAUUSDM","5m"))
        assertNull(parse("OANDA:XAUUSD","OANDA:EURUSD","5m"))
    }
    @Test fun noInferredTimeframe() {
        assertNull(parse("OANDA:XAUUSD"))
        assertNull(parse("OANDA:XAUUSD","1m","5m"))
    }
    @Test fun monthlyAndUnsupportedTimeframesAreNotMinutes() {
        assertNull(parse("OANDA:XAUUSD","1M"))
        assertNull(parse("OANDA:XAUUSD · 1M","1m"))
        assertNull(parse("OANDA:XAUUSD","H1","5m"))
    }
}

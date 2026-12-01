package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class GptResearchPolicyTest {
    private val now=1_800_000_000_000L
    private val valid=GptResearchSnapshot("XAUUSD",now-1000,80,.3,51.0,24.0,1)
    @Test fun acceptsFreshReference(){assertTrue(valid.valid(now))}
    @Test fun rejectsOldOrFuture(){
        assertFalse(valid.copy(observedAtMs=now-360001).valid(now))
        assertFalse(valid.copy(observedAtMs=now+1).valid(now))
    }
    @Test fun rejectsInvalidIndicators(){
        assertFalse(valid.copy(rsi=Double.NaN).valid(now))
        assertFalse(valid.copy(adx=101.0).valid(now))
        assertFalse(valid.copy(symbol="UNKNOWN").valid(now))
    }
    @Test fun rejectsUnsafeEndpoints(){
        for(s in listOf("http://example.com/v1/analysis","https://u:p@example.com/v1/analysis","https://example.com/v1/analysis?a=1","https://example.com:8443/v1/analysis","https://example.com/other"))
            assertNull(GptResearchPolicy.gatewayUrl(s))
        assertNotNull(GptResearchPolicy.gatewayUrl("https://example.com/v1/analysis"))
    }
}

package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class PublicSourceRegistryTest {
    @Test fun distinctVenueAndPairIdentities(){
        val b=PublicSourceRegistry.books.filter{it.asset=="BTCUSD"}
        assertEquals(3,b.map{it.source}.distinct().size)
        assertTrue(b.any{it.pair=="BTCUSDT"})
        assertTrue(b.any{it.pair=="XBTUSD"})
        assertEquals(4,PublicSourceRegistry.feeds.size)
    }
    @Test fun staleSourcesDoNotBecomeCurrent(){
        assertTrue(PublicSourceRegistry.usable(1000L,2000L))
        assertFalse(PublicSourceRegistry.usable(1000L,100000L))
        assertFalse(PublicSourceRegistry.usable(2000L,1000L))
    }
}

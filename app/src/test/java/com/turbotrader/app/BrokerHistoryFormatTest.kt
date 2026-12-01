package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class BrokerHistoryFormatTest {
    private val h=BrokerHistoryFormat.HEADER+"\n"
    @Test fun importsExactSymbolAndGapsWithoutInventing(){
        val x=BrokerHistoryFormat.parse(h+"XAUUSDm,300000,10,12,9,11\nXAUUSDm,900000,11,13,10,12\n",1500000L)
        assertEquals("XAUUSDM",x.symbol)
        assertEquals(2,x.bars.size)
        assertEquals(600000L,x.bars[1].timeMs-x.bars[0].timeMs)
    }
    @Test fun rejectsWrongBarsAndMixedSymbols(){
        for(raw in listOf("XAUUSDm,300000,10,8,9,11","XAUUSDm,300001,10,12,9,11","XAUUSDm,1500000,10,12,9,11",
            "XAUUSDm,300000,10,12,9,11\nXAUUSD,600000,10,12,9,11","XAUUSDm,300000,10,12,9,11\nXAUUSDm,300000,10,12,9,11")){
            try{BrokerHistoryFormat.parse(h+raw,1500000L);fail("invalid data accepted")}catch(_:IllegalArgumentException){}
        }
    }
    @Test fun screenDataRequiresAllLabeledFields(){
        val sample="2026.12.01 10:05\nOpen: 100.1\nHigh: 101.0\nLow: 99.9\nClose: 100.5"
        val x=BrokerHistoryFormat.screenBar("XAUUSDm","M5",sample)
        assertNotNull(x);assertEquals("2026.12.01 10:05",x!!.brokerClock)
        assertNull(BrokerHistoryFormat.screenBar("XAUUSDm","M15",sample))
        assertNull(BrokerHistoryFormat.screenBar("XAUUSDm","M5",sample.replace("Open:","")))
        assertNull(BrokerHistoryFormat.screenBar("XAUUSDm","M5",sample.replace("10:05","10:06")))
    }
}

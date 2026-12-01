package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class ScreenAssetRadarTest{
    @Test fun scansThenRanks(){
        val r=ScreenAssetRadar(listOf("A","B","C"))
        r.record("A",1000,"BUY",85,.1)
        assertEquals("B",r.choose("A",1000,emptySet()).target)
        r.record("B",2000,"SELL",90,.2)
        r.record("C",3000,"WAIT",99,.01)
        assertEquals("B",r.choose("C",3000,emptySet()).target)
        assertTrue(r.choose("B",3000,emptySet()).allowCurrent)
    }
    @Test fun expiredAndExcludedNotSelected(){
        val r=ScreenAssetRadar(listOf("A","B"))
        r.record("A",1,"BUY",100,.01)
        r.record("B",130000,"WAIT",80,.1)
        assertEquals("A",r.choose("B",130000,emptySet()).target)
        assertFalse(r.choose("B",130000,setOf("A")).allowCurrent)
    }
    @Test fun boundedScanDoesNotWaitForEveryAsset(){
        val r=ScreenAssetRadar(listOf("A","B","C","D","E","F","G","H"))
        r.record("A",1000,"BUY",90,.1)
        r.record("B",2000,"WAIT",0,.1)
        r.record("C",3000,"WAIT",0,.1)
        assertEquals("A",r.choose("C",3000,emptySet()).target)
        r.invalidate("A")
        assertFalse(r.choose("C",3000,emptySet()).allowCurrent)
    }
}

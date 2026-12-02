package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionWindowFrameRegistryTest {
    private val at=100_000L
    private fun frame(
        id: Long = 42L,
        pkg: String = "com.tradingview.tradingviewapp",
        win: Int = 8
    ) = FusionCapturedFrame(id,pkg,win,at)

    private fun source(id:Long=42L,win:Int=8,ts:Long=at) =
        FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA","XAUUSD",id,win,ts,true
        )!!

    private fun ui(
        id:Long=42L,
        ts:Long=at
    ) = FusionState(
        FusionReading(FusionApp.TRADING_VIEW,FusionScreen.CHART,
            92,"screen-verified","XAUUSD"),
        confirmed=true,observedAtMs=ts,consecutiveMatches=2,frameId=id
    )

    private fun indicator(id:Long=42L,ts:Long=at) =
        FusionIndicatorSnapshot("M5",ts,104.0,100.0,62.0,32.0,2.1,frameId=id)

    @Test fun realRegisteredFrameCanCorrelateSourceAndIndicator() {
        val registry=FusionWindowFrameRegistry()
        assertTrue(registry.register(frame()))
        assertTrue(registry.checkTvScan("XAUUSD",source(),ui(),indicator(),at+100))
    }

    @Test fun forgedOrUnregisteredFrameIdCannotBeUsed() {
        val registry=FusionWindowFrameRegistry()
        assertFalse(registry.checkTvScan("XAUUSD",source(),ui(),indicator(),at+100))
        registry.register(frame())
        assertFalse(registry.checkTvScan("XAUUSD",source(id=43L),ui(),indicator(),at+100))
        assertFalse(registry.checkTvScan("XAUUSD",source(),ui(id=43L),indicator(),at+100))
        assertFalse(registry.checkTvScan("XAUUSD",source(),ui(),indicator(id=43L),at+100))
    }

    @Test fun wrongWindowOrAppCannotPassOandaProof() {
        val registry=FusionWindowFrameRegistry()
        registry.register(frame())
        assertFalse(registry.checkTvScan("XAUUSD",source(win=9),ui(),indicator(),at+100))
        val mt5=FusionWindowFrameRegistry()
        mt5.register(frame(pkg="net.metaquotes.metatrader5"))
        assertFalse(mt5.checkTvScan("XAUUSD",source(),ui(),indicator(),at+100))
    }

    @Test fun staleOrRelabeledTimestampsAreRejected() {
        val registry=FusionWindowFrameRegistry()
        registry.register(frame())
        assertFalse(registry.checkTvScan("XAUUSD",source(ts=at-5),ui(),indicator(),at+100))
        assertFalse(registry.checkTvScan("XAUUSD",source(),ui(ts=at+5),indicator(),at+100))
        assertFalse(registry.checkTvScan("XAUUSD",source(),ui(),indicator(ts=at-5),at+100))
        assertFalse(registry.checkTvScan("XAUUSD",source(),ui(),indicator(),at+2100))
    }

    @Test fun unknownOrUnconfirmedScreenNeverAuthorizesScan() {
        val registry=FusionWindowFrameRegistry()
        registry.register(frame())
        val unconfirmed=ui().copy(confirmed=false)
        assertFalse(registry.checkTvScan("XAUUSD",source(),unconfirmed,indicator(),at+100))
        val wrong=ui().copy(reading=ui().reading.copy(screen=FusionScreen.WATCHLIST))
        assertFalse(registry.checkTvScan("XAUUSD",source(),wrong,indicator(),at+100))
    }

    @Test fun frameRegistryIsBoundedAndInvalidationRemovesOldProof() {
        val registry=FusionWindowFrameRegistry(maxFrames=2)
        assertTrue(registry.register(frame(id=1L)))
        assertTrue(registry.register(frame(id=2L)))
        assertTrue(registry.register(frame(id=3L)))
        assertFalse(registry.checkTvScan("XAUUSD",source(id=1L),ui(id=1L),
            indicator(id=1L),at+100))
        registry.invalidateAll()
        assertFalse(registry.checkTvScan("XAUUSD",source(id=3L),ui(id=3L),
            indicator(id=3L),at+100))
    }

    @Test fun rejectsDuplicateFrameIdentifiersAndUnknownApps() {
        val registry=FusionWindowFrameRegistry()
        assertTrue(registry.register(frame()))
        assertFalse(registry.register(frame()))
        assertFalse(registry.register(frame(id=0L)))
        assertFalse(registry.register(frame(id=77L,pkg="com.example.bank")))
    }

    @Test fun existingTrackerCanCarryRealWindowCaptureFrameId() {
        val tracker=FusionUiTracker(knownSymbols=setOf("XAUUSD"))
        val evidence=FusionEvidence("com.tradingview.tradingviewapp",
            listOf("XAUUSD","M5","Chart"))
        tracker.observe(evidence,1000L,frameId=41L)
        val second=tracker.observe(evidence,1400L,frameId=42L)
        assertTrue(second.confirmed)
        assertEquals(42L,second.frameId)
    }
}

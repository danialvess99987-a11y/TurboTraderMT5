package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionVerifiedScanPipelineTest {
    private val now = 100_000L
    private val registry = FusionWindowFrameRegistry()
    private val pipeline = FusionVerifiedScanPipeline(listOf("XAUUSD","EURUSD"),
        registry, mapOf("XAUUSD" to "XAUUSDm","EURUSD" to "EURUSDm"))

    private fun submit(id: Long, register: Boolean = true,
                       pkg: String = "com.tradingview.tradingviewapp",
                       proofWindow: Int = 7, at: Long = now): Boolean {
        val target = pipeline.current()!!
        if (register) assertTrue(registry.register(FusionCapturedFrame(id,pkg,7,at)))
        val proof = FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA",target.baseSymbol,id,proofWindow,at,true)
        val ui = FusionState(FusionReading(FusionApp.TRADING_VIEW,FusionScreen.CHART,
            92,"fixture",target.baseSymbol),true,at,2,frameId=id)
        val frame = FusionIndicatorSnapshot(target.timeframe,at,104.0,100.0,
            60.0,30.0,2.5,frameId=id)
        return pipeline.accept(target,frame,ui,target.timeframe,proof,now)
    }

    private fun quote() = FusionVerifiedMt5Quote("XAUUSDm",100.0,100.2,
        now,0.05,0.01,"MT5 UI fixture")
    private fun assess(at: Long = now) = pipeline.assess(listOf(quote()),
        setOf("XAUUSDm","EURUSDm"),at).associateBy { it.baseSymbol }

    @Test fun unregisteredCaptureCannotAdvanceSession() {
        assertFalse(submit(1,register=false))
        assertEquals(0,pipeline.progress().collected)
    }

    @Test fun wrongAppOrWindowOrExpiredCaptureCannotAdvance() {
        assertFalse(submit(1,pkg="net.metaquotes.metatrader5"))
        assertFalse(submit(2,proofWindow=8))
        assertFalse(submit(3,at=now-3000L))
        assertEquals(0,pipeline.progress().collected)
    }

    @Test fun registeredFramesFlowThroughAssemblerAndRanking() {
        repeat(3) { assertTrue(submit(1L+it)) }
        val result = assess()
        assertEquals(FusionDataStatus.READY,result["XAUUSD"]!!.status)
        assertEquals(FusionDataStatus.NO_MARKET_READING,result["EURUSD"]!!.status)
        assertFalse(pipeline.progress().complete)
    }

    @Test fun expiredQuoteAndFramesAreNotReused() {
        repeat(3) { assertTrue(submit(1L+it)) }
        assertEquals(FusionDataStatus.READY,assess()["XAUUSD"]!!.status)
        assertEquals(FusionDataStatus.NO_MARKET_READING,
            assess(now+30_000L)["XAUUSD"]!!.status)
    }

    @Test fun entryRequiresFreshMatchingLeader() {
        assertFalse(pipeline.matchesLeader("XAUUSDm","BUY",now))
        repeat(3) { assertTrue(submit(1L+it)) }
        val side = assess()["XAUUSD"]!!.side.name
        assertEquals(side != "NONE",pipeline.matchesLeader("XAUUSDm",side,now))
        assertFalse(pipeline.matchesLeader("EURUSDm",side,now))
        assertFalse(pipeline.matchesLeader("XAUUSDm","NONE",now))
        assertFalse(pipeline.matchesLeader("XAUUSDm",side,now+30_000L))
        pipeline.pause()
        assertFalse(pipeline.matchesLeader("XAUUSDm",side,now))
    }

    @Test fun pauseAndUnavailableAreExplicit() {
        pipeline.pause()
        assertNull(pipeline.current())
        pipeline.resume()
        assertTrue(pipeline.unavailable(pipeline.current()!!,"chart not visible"))
        assertEquals(1,pipeline.progress().unavailable)
        assertEquals(FusionDataStatus.NO_MARKET_READING,assess()["XAUUSD"]!!.status)
    }
}

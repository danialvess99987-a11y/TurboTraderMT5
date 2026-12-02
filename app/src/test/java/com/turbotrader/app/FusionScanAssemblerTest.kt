package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionScanAssemblerTest {
    private val now = 100_000L
    private fun proof(symbol: String, id: Long) =
        FusionTvChartSourceProof.fromObservedChartLabels(
            "OANDA", symbol, id, 7, now, true
        )!!
    private fun fullSession(symbol: String = "XAUUSD"): FusionScanSession {
        val s = FusionScanSession(listOf(symbol))
        while (s.current() != null) {
            val target = s.current()!!
            val id = 41L + s.progress().collected
            val frame = FusionIndicatorSnapshot(
                target.timeframe, now, 104.0, 100.0, 60.0, 30.0, 2.5,
                frameId=id
            )
            val state = FusionState(FusionReading(FusionApp.TRADING_VIEW,
                FusionScreen.CHART, 92, "verified", symbol), true, now, 2,
                frameId=id)
            assertTrue(s.record(target, frame, state, target.timeframe, now, "TradingView", proof(symbol,id)))
        }
        return s
    }
    private fun quote(sym: String = "XAUUSDm") = FusionVerifiedMt5Quote(
        sym, 100.0, 100.2, now, 0.05, 0.01, "MT5 UI"
    )

    @Test fun completeThreeTimeframeScanCombinesWithExactBrokerQuote() {
        val combined = FusionScanAssembler.combine(
            fullSession(), listOf(quote()), mapOf("XAUUSD" to "XAUUSDm"), now
        )
        assertEquals(1, combined.size)
        assertEquals("XAUUSDm", combined.single().mt5Symbol)
        assertEquals(setOf("M1","M5","M15"),
            combined.single().frames.map { it.timeframe }.toSet())
    }

    @Test fun noBrokerQuoteMeansNoInventedMarketPrice() {
        assertTrue(FusionScanAssembler.combine(
            fullSession(), emptyList(), mapOf("XAUUSD" to "XAUUSDm"), now
        ).isEmpty())
    }

    @Test fun duplicateConflictingQuoteRecordsAreNotSilentlyMerged() {
        assertTrue(FusionScanAssembler.combine(
            fullSession(), listOf(quote(), quote().copy(ask=100.4)),
            mapOf("XAUUSD" to "XAUUSDm"), now
        ).isEmpty())
    }

    @Test fun noFinishedM5ChartMeansNoMarketReading() {
        val session = FusionScanSession(listOf("XAUUSD"))
        val first = session.current()!!
        session.markUnavailable(first, "indicator not present")
        assertTrue(FusionScanAssembler.combine(
            session, listOf(quote()), mapOf("XAUUSD" to "XAUUSDm"), now
        ).isEmpty())
    }

    @Test fun wrongBrokerSuffixIsNotAccepted() {
        assertTrue(FusionScanAssembler.combine(
            fullSession(), listOf(quote("GOLD")),
            mapOf("XAUUSD" to "XAUUSDm"), now
        ).isEmpty())
    }

    @Test fun staleMt5QuoteIsNotUsedAsCurrentPrice() {
        val stale=quote().copy(asOfMs=now-60_000L)
        assertTrue(FusionScanAssembler.combine(
            fullSession(),listOf(stale),mapOf("XAUUSD" to "XAUUSDm"),now
        ).isEmpty())
    }

    @Test fun invalidBrokerQuotePricesAndCostsAreDiscarded() {
        val broken=listOf(
            quote().copy(bid=Double.NaN),
            quote().copy(ask=99.0),
            quote().copy(bid=0.0),
            quote().copy(commissionPriceEquivalent=-1.0),
            quote().copy(slippagePriceEstimate=Double.POSITIVE_INFINITY)
        )
        for(q in broken){
            assertTrue(FusionScanAssembler.combine(
                fullSession(),listOf(q),mapOf("XAUUSD" to "XAUUSDm"),now
            ).isEmpty())
        }
    }

    @Test fun zeroSpreadIsNotAnArtificialBrokerAccountGate() {
        val ok = quote().copy(ask=100.0,bid=100.0)
        assertEquals(1,FusionScanAssembler.combine(
            fullSession(),listOf(ok),mapOf("XAUUSD" to "XAUUSDm"),now
        ).size)
    }

    @Test fun oldTvIndicatorFramesCannotBeReusedAfterTimePasses() {
        val result=FusionScanAssembler.combine(
            fullSession(),listOf(quote()),mapOf("XAUUSD" to "XAUUSDm"),
            now+30_000L,maxQuoteAgeMs=60_000L,maxFrameAgeMs=20_000L
        )
        assertTrue(result.isEmpty())
    }

    @Test fun duplicateUserMappingsToSameMt5SymbolAreRejected() {
        assertTrue(FusionScanAssembler.combine(
            fullSession(),listOf(quote()),
            mapOf("XAUUSD" to "XAUUSDm", "EURUSD" to "XAUUSDm"),now
        ).isEmpty())
    }

    @Test fun caseVariantMappingCannotSilentlyOverrideOwnerChoice() {
        val mappings = mapOf("XAUUSD" to "GOLD", "xauusd" to "XAUUSDm")
        for (m in listOf(mappings, mappings.entries.reversed().associate { it.toPair() })) {
            assertTrue(FusionScanAssembler.combine(fullSession(), listOf(quote()),
                m, now).isEmpty())
        }
    }
}

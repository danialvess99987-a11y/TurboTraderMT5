package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionCloseEvidenceTest {
    @Test fun screenshotBadgeAndReportedLossAreReadExactly() {
        assertEquals(-7.17,FusionCloseEvidence.signedBadge("-7.17")!!,0.0)
        assertEquals(-5.82,FusionCloseEvidence.signedBadge("−5.82")!!,0.0)
        assertEquals(-40.0,FusionCloseEvidence.signedBadge("-40.00")!!,0.0)
        assertNull(FusionCloseEvidence.signedBadge("Trade"))
        assertNull(FusionCloseEvidence.signedBadge("3633.351"))
        assertNull(FusionCloseEvidence.signedBadge("BUY -7.17"))
    }
    @Test fun onlyExactUsdTotalAndExplicitSignOverrideColor() {
        assertEquals(-40.0,FusionCloseEvidence.usdTotal("-40.00 USD","BLUE")!!,0.0)
        assertNull(FusionCloseEvidence.usdTotal("XAUUSD 3633.45","RED"))
        assertNull(FusionCloseEvidence.usdTotal("Balance 40.00 USD","RED"))
        assertNull(FusionCloseEvidence.usdTotal("40.00 USD","GRAY"))
    }
    @Test fun configuredBatchCeilingAndExactAction() {
        assertTrue(FusionCloseEvidence.exactCloseAll("Закрыть все позиции"))
        assertFalse(FusionCloseEvidence.exactCloseAll("Close all profitable positions"))
    }
    @Test fun rejectExpiredOrImpossibleCaptureTime() {
        assertTrue(FusionCloseEvidence.freshFrame(100,2100))
        assertFalse(FusionCloseEvidence.freshFrame(100,2101))
        assertFalse(FusionCloseEvidence.freshFrame(100,99))
        assertFalse(FusionCloseEvidence.freshFrame(-1,0))
    }
    @Test fun riskSnapshotSurvivesRepeatedStartAndCloseInvalidation() {
        val epoch=FusionActionEpoch()
        epoch.setRunning(true,1)
        epoch.invalidate()
        epoch.setRunning(true,5)
        assertEquals(1,epoch.batch(5))
        assertEquals(1.0,FusionCloseEvidence.lossTarget(epoch.batch(3)),0.0)
        epoch.setRunning(false)
        epoch.setRunning(true,5)
        assertEquals(5,epoch.batch(1))
        assertEquals(5.0,FusionCloseEvidence.lossTarget(epoch.batch(3)),0.0)
    }
    @Test fun conflictsAndInvalidBatchesAreRejected() {
        for (n in 0..8) assertEquals(n in listOf(1,3,5),FusionCloseEvidence.batchSize(n)==n)
        assertNull(FusionCloseEvidence.consistentTotal(listOf(-6.0,6.0)))
        assertEquals(-6.0,FusionCloseEvidence.consistentTotal(listOf(-6.0,-6.0))!!,0.0)
        assertTrue(FusionCloseEvidence.nonzeroUsd("−6.00 USD"))
        assertFalse(FusionCloseEvidence.nonzeroUsd("0.00 USD"))
    }
    @Test fun groupTargetsUseSelectedBatchExactlyAtTheCentBoundary() {
        for ((batch, expected) in listOf(1 to 0.10, 3 to 0.30, 5 to 0.50)) {
            assertEquals(expected, FusionCloseEvidence.profitTarget(batch), 0.0)
            assertEquals(batch.toDouble(), FusionCloseEvidence.lossTarget(batch), 0.0)
        }
    }
    @Test fun thresholdsTriggerAtEqualityAndIgnoreInvalidTotals() {
        for (n in listOf(1,3,5)) {
            val tp=FusionCloseEvidence.profitTarget(n)
            val sl=FusionCloseEvidence.lossTarget(n)
            assertNull(FusionCloseEvidence.closeReason(tp-0.01,n))
            assertNull(FusionCloseEvidence.closeReason(-sl+0.01,n))
            assertEquals("TP",FusionCloseEvidence.closeReason(tp,n))
            assertEquals("SL",FusionCloseEvidence.closeReason(-sl,n))
            assertEquals("SL",FusionCloseEvidence.closeReason(-sl-0.01,n))
            assertNull(FusionCloseEvidence.closeReason(null,n))
            assertNull(FusionCloseEvidence.closeReason(Double.NaN,n))
        }
    }
    @Test fun pnlUsesExplicitSignOrColorFromTheSameFrame() {
        assertEquals(0.35,FusionCloseEvidence.rowPnl("0.35","BLUE")!!,0.0)
        assertEquals(-0.35,FusionCloseEvidence.rowPnl("0.35","RED")!!,0.0)
        assertEquals(-0.35,FusionCloseEvidence.rowPnl("−0.35","BLUE")!!,0.0)
        assertEquals(0.0,FusionCloseEvidence.rowPnl("0.00","GRAY")!!,0.0)
        assertNull(FusionCloseEvidence.rowPnl("0.35","GRAY"))
        assertNull(FusionCloseEvidence.rowPnl("0.035","BLUE"))
    }

    @Test fun partialBatchUsesObservedPositionsForBothTargets() {
        val count = FusionCloseEvidence.positionCount(-3.0,listOf(-1.2,-1.0,-0.8),true)!!
        assertEquals(3,count)
        assertEquals("SL",FusionCloseEvidence.closeReason(-3.0,count))
        assertEquals("TP",FusionCloseEvidence.closeReason(0.30,count))
        assertEquals("SL",FusionCloseEvidence.closeReason(-2.0,2))
        assertEquals(-4.0,-FusionCloseEvidence.lossTarget(4),0.0)
        assertNull(FusionCloseEvidence.closeReason(-2.99,count))
        assertNull(FusionCloseEvidence.positionCount(-3.0,listOf(-1.0,-1.0),true))
        assertNull(FusionCloseEvidence.positionCount(-3.0,listOf(-1.0,-2.0),false))
        for (n in 1..5) {
            val confirmed = FusionCloseEvidence.positionCount(0.0,List(n) { 0.0 },true)!!
            assertEquals(n * 0.10, FusionCloseEvidence.profitTarget(confirmed),1e-12)
            assertEquals(n.toDouble(), FusionCloseEvidence.lossTarget(confirmed),0.0)
        }
        assertNull(FusionCloseEvidence.closeReason(-5.0,0))
    }
    @Test fun closeNavigationRequiresAnExactLabel() {
        assertTrue(FusionCloseEvidence.isBottomTab(" Trade ",true))
        assertTrue(FusionCloseEvidence.isBottomTab("Чарты",false))
        assertFalse(FusionCloseEvidence.isBottomTab("Trade History",true))
        assertTrue(FusionCloseEvidence.isPositionsMenu("More options"))
        assertFalse(FusionCloseEvidence.isPositionsMenu("Sort"))
        assertFalse(FusionCloseEvidence.isPositionsMenu("Close losing positions"))
    }

    @Test fun pendingOrdersAndVerificationDeadline() {
        assertTrue(FusionCloseEvidence.isPendingOrder("EURUSDm, buy limit"))
        assertTrue(FusionCloseEvidence.isPendingOrder("EURUSDm, SELL STOP LIMIT"))
        assertFalse(FusionCloseEvidence.isPendingOrder("EURUSDm, SELL 0.01"))
        assertFalse(FusionCloseEvidence.verificationTimedOut(50L,10_049L))
        assertTrue(FusionCloseEvidence.verificationTimedOut(50L,10_050L))
        assertFalse(FusionCloseEvidence.verificationTimedOut(50L,49L))
    }

    @Test fun missingOrContradictoryEvidenceCannotReleaseVerification() {
        for (trade in listOf(false,true)) for (empty in listOf(false,true))
            for (rows in listOf(false,true)) for (total in listOf(null,0.0,-6.0,1.0))
                assertEquals(trade && empty && !rows && (total==null || total==0.0),
                    FusionCloseEvidence.confirmedFlat(trade,empty,rows,total))
    }
}

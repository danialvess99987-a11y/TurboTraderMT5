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
        assertEquals(6.0,FusionCloseEvidence.lossLimit(2.0,20,3),0.0)
        assertEquals(6.0,FusionCloseEvidence.lossLimit(2.0,3,3),0.0)
        assertEquals(6.0,FusionCloseEvidence.lossLimit(2.0,1,3),0.0)
        assertEquals(6.0,FusionCloseEvidence.lossLimit(2.0,0,3),0.0)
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
        epoch.setRunning(true,1,2.0)
        epoch.invalidate()
        epoch.setRunning(true,5,6.0)
        assertEquals(1,epoch.batch(5))
        assertEquals(2.0,epoch.loss(6.0),0.0)
        epoch.setRunning(false)
        epoch.setRunning(true,5,6.0)
        assertEquals(5,epoch.batch(1))
        assertEquals(6.0,epoch.loss(2.0),0.0)
    }
    @Test fun conflictsAndInvalidBatchesAreRejected() {
        for (n in 0..8) assertEquals(n in listOf(1,3,5),FusionCloseEvidence.batchSize(n)==n)
        assertNull(FusionCloseEvidence.consistentTotal(listOf(-6.0,6.0)))
        assertEquals(-6.0,FusionCloseEvidence.consistentTotal(listOf(-6.0,-6.0))!!,0.0)
        assertTrue(FusionCloseEvidence.nonzeroUsd("−6.00 USD"))
        assertFalse(FusionCloseEvidence.nonzeroUsd("0.00 USD"))
    }
    @Test fun accountCeilingNeverWidensTighterSettings() {
        for (batch in listOf(1,3,5)) for (rows in 0..20) {
            for (sl in listOf(1.0,2.0,3.0,5.0,10.0)) {
                val limit=FusionCloseEvidence.lossLimit(sl,rows,batch)
                assertEquals(minOf(6.0,sl*batch),limit,0.0)
                assertTrue(-6.0 <= -limit)
            }
        }
        assertEquals(6.0,FusionCloseEvidence.lossLimit(Double.NaN,1,5),0.0)
    }
    @Test fun missingOrContradictoryEvidenceCannotReleaseVerification() {
        for (trade in listOf(false,true)) for (empty in listOf(false,true))
            for (rows in listOf(false,true)) for (total in listOf(null,0.0,-6.0,1.0))
                assertEquals(trade && empty && !rows && (total==null || total==0.0),
                    FusionCloseEvidence.confirmedFlat(trade,empty,rows,total))
    }
}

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
}

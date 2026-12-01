package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class GptFastTimingTest {
    @Test fun schedulerTargets(){
        assertEquals(1500L,GptFastTiming.LOOP_MS)
        assertEquals(30000L,GptFastTiming.AUTO_MS)
        assertEquals(6000L,GptFastTiming.REQUEST_MS)
        assertEquals(6000L,GptFastTiming.STATUS_MS)
    }
    @Test fun visualReviewCannotApproveOrder(){
        val now=1800000000000L
        val s=GptResearchSnapshot("XAUUSD",now-1000,80,.3,55.0,25.0,1,"mt5_screen_visual")
        assertTrue(s.valid(now))
        assertFalse(GptDecisionPolicy.allows(s,GptReview(s,GptAssessment.REVIEW,now),now))
    }
}

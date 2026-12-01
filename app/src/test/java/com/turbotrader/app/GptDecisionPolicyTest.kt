package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class GptDecisionPolicyTest {
    private val now=1000000L
    private val s=GptResearchSnapshot("XAUUSD",now-1000,85,0.3,55.0,25.0,1)
    @Test fun onlyMatchingFreshReviewLiftsHold(){
        assertTrue(GptDecisionPolicy.allows(s,GptReview(s,GptAssessment.REVIEW,now-100),now))
        for(a in listOf(GptAssessment.CAUTION,GptAssessment.INSUFFICIENT))
            assertFalse(GptDecisionPolicy.allows(s,GptReview(s,a,now),now))
        assertFalse(GptDecisionPolicy.allows(s,null,now))
        assertFalse(GptDecisionPolicy.allows(null,null,now))
        assertFalse(GptDecisionPolicy.allows(s.copy(symbol="BTCUSD"),GptReview(s,GptAssessment.REVIEW,now),now))
        assertFalse(GptDecisionPolicy.allows(s.copy(score=90),GptReview(s,GptAssessment.REVIEW,now),now))
        assertFalse(GptDecisionPolicy.allows(s,GptReview(s,GptAssessment.REVIEW,now-120001),now))
        assertFalse(GptDecisionPolicy.allows(s,GptReview(s,GptAssessment.REVIEW,now+1),now))
        val old=s.copy(observedAtMs=now-360001)
        assertFalse(GptDecisionPolicy.allows(old,GptReview(old,GptAssessment.REVIEW,now),now))
    }
}

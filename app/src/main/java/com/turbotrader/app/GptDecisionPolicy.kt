package com.turbotrader.app

enum class GptAssessment { INSUFFICIENT, CAUTION, REVIEW }
data class GptReview(val snapshot:GptResearchSnapshot,val assessment:GptAssessment,val receivedAtMs:Long)
object GptDecisionPolicy {
    /** REVIEW is not a trading signal. It only lifts the additional uncertainty hold.
     * Original local signal, risk and execution checks remain mandatory. */
    fun allows(snapshot:GptResearchSnapshot?,review:GptReview?,now:Long):Boolean =
        snapshot!=null && review!=null && snapshot.source!="mt5_screen_visual" && snapshot.valid(now) &&
        review.snapshot==snapshot && review.assessment==GptAssessment.REVIEW &&
        now-review.receivedAtMs in 0L..120000L
}

package com.turbotrader.app

data class GptUsage(val dailyCalls:Int,val dailyLimit:Int,val inputTokens:Long,val outputTokens:Long) {
    fun valid()=dailyLimit>0 && dailyCalls in 0..dailyLimit && inputTokens>=0 && outputTokens>=0
}
data class GptLink(val usage:GptUsage?,val checkedAt:Long)
data class GptPanelAnalysis(val symbol:String,val assessment:GptAssessment,val reason:String,val at:Long,val source:String="public_reference_not_broker")
data class GptPanelText(val line:String,val detail:String,val online:Boolean)
object GptPanelPolicy {
    fun render(configured:Boolean, link:GptLink?, nowElapsed:Long, gate:Boolean, allowed:Boolean,
               analysis:GptPanelAnalysis?, currentSymbol:String):GptPanelText {
        val online=configured && link?.usage?.valid()==true && nowElapsed-link.checkedAt in 0L..120000L
        val conn=when {
            !configured -> "SOZLANMAGAN"
            online -> "ONLINE"
            link!=null && link.usage==null && nowElapsed-link.checkedAt in 0L..120000L -> "OFFLINE"
            else -> "TEKSHIRILMOQDA"
        }
        val decision=if(!gate) "FILTR OFF" else if(allowed) "REVIEW" else "WAIT"
        val usage=if(online) link?.usage?.let{" | "+it.dailyCalls+"/"+it.dailyLimit+" API"}?:"" else ""
        val detail=when{
            analysis==null -> "GPT: tahlil hali yo‘q"
            else -> {
                val age=nowElapsed-analysis.at
                val tag=if(age !in 0L..120000L || analysis.symbol!=currentSymbol) " (oldingi)" else ""
                analysis.symbol+" "+analysis.assessment.name+tag+(if(analysis.source=="mt5_screen_visual")" [EKRAN TAXMINI]" else "")+": "+analysis.reason
                    .replace(Regex("[\\p{Cc}\\p{Cf}]")," ").replace(Regex("\\s+")," ").trim().take(180)
            }
        }
        return GptPanelText("GPT: "+conn+" | "+decision+usage,detail,online)
    }
}

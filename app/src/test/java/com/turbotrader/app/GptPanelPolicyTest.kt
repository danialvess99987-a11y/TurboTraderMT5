package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test
class GptPanelPolicyTest {
    private val usage=GptUsage(3,20,500,150)
    @Test fun distinguishesGatewayFromDecision(){
        val p=GptPanelPolicy.render(true,GptLink(usage,100),200,true,false,null,"XAUUSD")
        assertTrue(p.online)
        assertEquals("GPT: ONLINE | WAIT | 3/20 API",p.line)
        assertTrue(GptPanelPolicy.render(true,GptLink(usage,100),200,false,false,null,"").line.contains("FILTR OFF"))
        assertTrue(GptPanelPolicy.render(true,GptLink(usage,100),200,true,true,null,"").line.contains("REVIEW"))
    }
    @Test fun staleOrFailedLinkNeverShowsOnline(){
        assertFalse(GptPanelPolicy.render(true,GptLink(usage,100),120101,true,false,null,"").online)
        assertTrue(GptPanelPolicy.render(true,GptLink(null,100),200,true,false,null,"").line.contains("OFFLINE"))
        assertTrue(GptPanelPolicy.render(false,null,200,false,false,null,"").line.contains("SOZLANMAGAN"))
    }
    @Test fun oldAnalysisLabelAndBoundedText(){
        val a=GptPanelAnalysis("XAUUSD",GptAssessment.REVIEW,"x".repeat(600),100)
        val p=GptPanelPolicy.render(true,null,200,true,false,a,"BTCUSD")
        assertTrue(p.detail.contains("oldingi"))
        assertTrue(p.detail.length<220)
        assertTrue(p.line.contains("WAIT"))
    }
}

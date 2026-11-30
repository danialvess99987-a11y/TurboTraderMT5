package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class WebResearchRulesTest {
    @Test fun allAssetsHaveRotatingQueries(){
        assertEquals(8,WebResearchRules.topics.size)
        WebResearchRules.topics.keys.forEach{
            assertNotEquals(WebResearchRules.searchTerm(it,0),WebResearchRules.searchTerm(it,1))
            assertEquals(WebResearchRules.searchTerm(it,0),WebResearchRules.searchTerm(it,3))
        }
    }
    @Test fun newPublishersAllowedWithoutFollowingUrls(){
        assertEquals("example.org",WebResearchRules.publisher("https://www.example.org/news"))
        assertEquals("new-source.example",WebResearchRules.publisher("https://new-source.example/story"))
        assertNull(WebResearchRules.publisher("file:///etc/passwd"))
        assertNull(WebResearchRules.publisher("https://user:password@example.org/story"))
        assertNull(WebResearchRules.publisher("http://127.0.0.1/"))
    }
    @Test fun freshnessAndRetryAfter(){
        val time=WebResearchRules.seen("20261130T180000Z")!!
        assertNull(WebResearchRules.seen("20260230T180000Z"))
        assertTrue(WebResearchRules.recent(time,time+1000))
        assertFalse(WebResearchRules.recent(time,time-1))
        assertFalse(WebResearchRules.recent(time,time+86_400_001))
        assertEquals(300_000L,WebResearchRules.retryDelay(429,"300",0,time))
    }
}

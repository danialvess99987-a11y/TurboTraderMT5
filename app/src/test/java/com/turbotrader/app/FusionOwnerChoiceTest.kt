package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionOwnerChoiceTest {
    @Test fun currentValueIsNeverReplacedByDefault() {
        val choices=FusionOwnerChoice(listOf("1","2","3"),listOf(1.0,2.0,3.0))
        assertEquals(2,choices.selectedIndex(3.0))
        assertEquals("3",choices.display(3.0))
        assertEquals(-1,choices.selectedIndex(4.0))
        assertEquals("Joriy qiymat: 4.0",choices.display(4.0))
    }
    @Test fun invalidChoiceCannotProduceAValue() {
        val choices=FusionOwnerChoice(listOf("a","b"),listOf(5000L,15000L))
        assertNull(choices.explicitValue(-1))
        assertNull(choices.explicitValue(2))
        assertEquals(15000L,choices.explicitValue(1))
    }
    @Test fun copiesInputsAndRejectsAmbiguousChoices() {
        val vals=mutableListOf(1,2)
        val choices=FusionOwnerChoice(listOf("a","b"),vals)
        vals[0]=7
        assertEquals(1,choices.explicitValue(0))
        try {
            FusionOwnerChoice(listOf("a","b"),listOf(1,1))
            fail("duplicate values accepted")
        } catch (_: IllegalArgumentException) {}
    }
}

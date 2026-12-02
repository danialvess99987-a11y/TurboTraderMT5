package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionExactMt5SwitchTest {
    private fun known(s: String) = listOf("XAUUSD","EURUSD","BTCUSD")
        .any { s.startsWith(it, ignoreCase = true) }

    @Test fun uniqueExactRowOnly() {
        assertEquals("XAUUSDm", FusionExactMt5Switch.uniqueRow("XAUUSDm",
            listOf("XAUUSD", "XAUUSDM", "XAUUSDm", "EURUSDm")) { it })
    }

    @Test fun missingTargetNeverFallsBack() {
        assertNull(FusionExactMt5Switch.uniqueRow("XAUUSDm",
            listOf("EURUSDm","XAUUSD","XAUUSDM")) { it })
    }

    @Test fun duplicateExactRowsAreAmbiguous() {
        assertNull(FusionExactMt5Switch.uniqueRow("XAUUSDm",
            listOf("XAUUSDm","XAUUSDm")) { it })
    }

    @Test fun exactHeaderAndRepeatedEvidenceConfirm() {
        assertTrue(FusionExactMt5Switch.confirmed("XAUUSDm",
            listOf("XAUUSDm", "XAUUSDm, M5", "Gold"), ::known))
    }

    @Test fun wrongHeaderOrDescriptionIsNotSuccess() {
        for (labels in listOf(listOf("EURUSDm"), listOf("Gold"),
            listOf("XAUUSD"), listOf("XAUUSDM"), listOf("XAUUSDm", "EURUSDm"))) {
            assertFalse(FusionExactMt5Switch.confirmed("XAUUSDm", labels, ::known))
        }
    }
}

package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionOandaSourceAuditTest {
    @Test fun recordsOnlyCurrentAssetAndSeparatesUnverifiedFromFound() {
        val a=FusionOandaSourceAudit(listOf("XAUUSD","USOIL","ETHBTC"))
        assertFalse(a.record("USOIL",FusionOandaSourceAudit.Result.ROW_FOUND))
        assertTrue(a.record("XAUUSD",FusionOandaSourceAudit.Result.ROW_FOUND))
        assertFalse(a.record("XAUUSD",FusionOandaSourceAudit.Result.ROW_FOUND))
        assertTrue(a.record("USOIL",FusionOandaSourceAudit.Result.UNVERIFIED))
        assertTrue(a.summary().contains("USOIL: tasdiqlanmadi"))
        assertTrue(a.record("ETHBTC",FusionOandaSourceAudit.Result.AMBIGUOUS))
        assertTrue(a.complete)
        assertTrue(a.summary().contains("3/3; qator bor: 1"))
    }
    @Test fun preservesConfiguredExactSymbolsAndNormalizesDuplicates() {
        val a=FusionOandaSourceAudit(listOf(" usoil ","USOIL","ETHBTC"))
        assertEquals("USOIL",a.current)
        assertFalse(a.record("WTICOUSD",FusionOandaSourceAudit.Result.ROW_FOUND))
        assertTrue(a.record("USOIL",FusionOandaSourceAudit.Result.UNVERIFIED))
        assertEquals("ETHBTC",a.current)
    }
}

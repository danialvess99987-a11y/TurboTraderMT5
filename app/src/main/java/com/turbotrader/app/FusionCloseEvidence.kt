package com.turbotrader.app

import java.util.Locale

/** Pure PnL evidence and exact bulk-close action labels. */
internal object FusionCloseEvidence {
    private val signed=Regex("""^[+-]\d{1,8}[.,]\d{2}$""")
    private val usd=Regex("""^([+-]?\d{1,8}[.,]\d{2})\s+USD$""")
    private fun normalize(s: String)=s.trim().replace('−','-').replace('–','-')
        .replace('—','-').replace(Regex("""^([+-])\s+"""),"$1")
    fun signedBadge(text: String): Double? {
        val s=normalize(text)
        if (!signed.matches(s)) return null
        return s.replace(',','.').toDoubleOrNull()?.takeIf { it.isFinite() }
    }
    fun usdTotal(text: String,color: String): Double? {
        val v=usd.matchEntire(normalize(text).uppercase(Locale.US))?.groupValues?.get(1)
            ?: return null
        val number=v.replace(',','.').toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        if (v.startsWith("-") || v.startsWith("+")) return number
        return when(color) { "RED" -> -number; "BLUE" -> number; else -> null }
    }
    /** Preserve configured batch loss ceiling even if OCR overcounts positions. */
    fun lossLimit(perPosition: Double,observedCount: Int,configuredCount: Int): Double =
        perPosition * observedCount.coerceIn(1,configuredCount.coerceAtLeast(1))
    fun exactCloseAll(text: String): Boolean =
        text.trim().lowercase(Locale.ROOT).replace(Regex("""\s+""")," ") in
            setOf("close all positions","закрыть все позиции")
}

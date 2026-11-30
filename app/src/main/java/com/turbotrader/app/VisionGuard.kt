package com.turbotrader.app

import java.util.Locale
import kotlin.math.abs

/** Strict frame validation. Missing or conflicting observations never authorize an action. */
object VisionGuard {
    const val AUTOMATED_EXECUTION = false // Read-only qualification build.
    const val FRAME_MAX_AGE_MS = 2500L
    private val symbols = setOf("BTCUSD", "ETHBTC", "XAUUSD", "USOIL", "XAGUSD", "EURUSD", "USDJPY", "GBPUSD")
    private val token = Regex("""(?<![A-Z0-9])([A-Z]{5,6}M?)(?![A-Z0-9])""")
    private val tf = Regex("""(?<![A-Z0-9])(M1|M5|M15|M30|H1|H4|D1)(?![A-Z0-9])""")
    data class Header(val symbol: String, val timeframe: String)
    data class Quote(val bid: Double, val ask: Double, val lot: Double)
    fun isMt5Package(value: String) = value == "net.metaquotes.metatrader5"
    fun header(text: List<String>, toolbar: List<String>): Header? {
        val upper = text.map { it.uppercase(Locale.US) }
        val found = upper.flatMap { line ->
            token.findAll(line).map { it.groupValues[1] }.filter { it.removeSuffix("M") in symbols }.toList()
        }.distinct()
        val frames = (upper + toolbar.map { it.uppercase(Locale.US) }).flatMap { line ->
            tf.findAll(line).map { it.value }.toList()
        }.distinct()
        if (found.size != 1 || frames.size != 1) return null
        val s = found.single()
        return Header(if (s.endsWith("M")) s.dropLast(1) + "m" else s, frames.single())
    }
    fun price(raw: String): Double? {
        val normalized = raw.trim().uppercase(Locale.US).replace("SELL", "").replace("BUY", "")
            .replace(Regex("""\s+"""), "").replace(',', '.')
        if (!Regex("""\d{1,7}\.\d{1,8}""").matches(normalized)) return null
        return normalized.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0.0 }
    }
    fun quote(bid: Double, ask: Double, lot: Double): Quote? {
        if (!bid.isFinite() || !ask.isFinite() || !lot.isFinite()) return null
        if (bid <= 0.0 || ask <= bid || lot !in 0.01..99.0 || (ask - bid) / bid > 0.03) return null
        return Quote(bid, ask, lot)
    }
    fun frameFresh(captured: Long, now: Long): Boolean = now >= captured && now - captured <= FRAME_MAX_AGE_MS
    fun sameInstrument(a: Header, b: Header) = a == b
}

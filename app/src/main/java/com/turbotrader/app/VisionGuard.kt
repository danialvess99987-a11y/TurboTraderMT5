package com.turbotrader.app

import java.util.Locale
import kotlin.math.abs

/** Strict frame validation. Missing or conflicting observations never authorize an action. */
object VisionGuard {
    const val AUTOMATED_EXECUTION = true // User controls START/STOP and the configured trading settings.
    const val FRAME_MAX_AGE_MS = 2500L
    private val symbols = setOf("BTCUSD", "ETHBTC", "XAUUSD", "USOIL", "XAGUSD", "EURUSD", "USDJPY", "GBPUSD")
    private val token = Regex("""(?<![A-Z0-9])([A-Z]{5,6}M?)(?![A-Z0-9])""")
    private val tf = Regex("""(?<![A-Z0-9])(M1|M5|M15|M30|H1|H4|D1)(?![A-Z0-9])""")
    data class Header(val symbol: String, val timeframe: String)
    data class Quote(val bid: Double, val ask: Double, val lot: Double)
    data class Region(val left: Double, val top: Double, val right: Double, val bottom: Double)
    // Normalized portrait regions measured from POCO C65 MT5 QA screenshots.
    val chartRegions = listOf(
        Region(0.0, 0.111, 0.285, 0.164),
        Region(0.285, 0.111, 0.715, 0.164),
        Region(0.715, 0.111, 1.0, 0.164),
        Region(0.0, 0.169, 0.35, 0.194),
        Region(0.57, 0.058, 0.72, 0.094),
        Region(0.40, 0.885, 0.60, 0.925)
    )
    fun sidePrice(raw: String, side: String): Double? {
        val upper = raw.uppercase(Locale.US)
        if (!upper.contains(side) || upper.contains(if (side == "SELL") "BUY" else "SELL")) return null
        return price(upper)
    }
    fun lot(raw: String): Double? {
        val matches = Regex("""(?<![\d.,])\d{1,2}[.,]\d{1,2}(?![\d.,])""").findAll(raw).map { it.value }.toList()
        if (matches.size != 1) return null
        return matches.single().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.01..99.0 }
    }
    fun isMt5Package(value: String) = value == "net.metaquotes.metatrader5"
    fun exactBase(raw: String): String? {
        val s = raw.trim().uppercase(Locale.US).removeSuffix("M")
        return s.takeIf { it in symbols }
    }
    fun header(text: List<String>, toolbar: List<String>): Header? {
        val upper = text.map { line ->
            line.uppercase(Locale.US).replace(Regex("""(BTCUSD|ETHBTC|XAUUSD|USOIL|XAGUSD|EURUSD|USDJPY|GBPUSD)(M?)(M1|M5|M15|M30|H1|H4|D1)\b"""), "$1$2 $3")
        }
        val found = upper.flatMap { line ->
            token.findAll(line).map { it.groupValues[1] }.filter { it.removeSuffix("M") in symbols }.toList()
        }.distinct()
        val frames = (upper + toolbar.map { it.uppercase(Locale.US) }).flatMap { line ->
            tf.findAll(line).map { it.value }.toList()
        }.distinct()
        // OCR may omit the small broker suffix while Accessibility reads it.
        // Deduplicate by base, not spelling. A different base remains a conflict.
        val bases = found.map { it.removeSuffix("M") }.distinct()
        if (bases.size != 1 || frames.size != 1) return null
        val base = bases.single()
        val symbol = if (found.contains(base + "M")) base + "m" else base
        return Header(symbol, frames.single())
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
    fun sameInstrument(a: Header, b: Header) =
        a.symbol.uppercase(Locale.US).removeSuffix("M") == b.symbol.uppercase(Locale.US).removeSuffix("M") &&
            a.timeframe == b.timeframe
    fun basketLimit(perOrder: Double, configuredBatch: Int): Double = perOrder * configuredBatch.coerceAtLeast(1)

    fun threshold(pnl: Double, tp: Double, sl: Double): String? = when {
        !pnl.isFinite() || !tp.isFinite() || !sl.isFinite() || tp <= 0 || sl <= 0 -> null
        pnl <= -sl -> "SL"
        pnl >= tp -> "TP"
        else -> null
    }

    fun explicitPage(header: String, text: String): String? {
        val h = header.uppercase(Locale.US)
        val t = text.uppercase(Locale.US)
        return when {
            h.contains("ИСТОРИЯ") || h.contains("HISTORY") -> "HISTORY"
            h.contains("MQID") || h.contains("СООБЩЕНИЯ") || h.contains("MESSAGES") -> "MESSAGES"
            h.contains("КОТИРОВКИ") || h.contains("QUOTES") -> "QUOTES"
            h.contains("ТОРГОВЛЯ") || h.contains("TRADE") -> "TRADE"
            (t.contains("MQID") && (t.contains("MQL5") || t.contains("ALGO TRADING"))) -> "MESSAGES"
            else -> null
        }
    }

    fun accountPnl(lines: List<String>): Double? {
        val rx = Regex("""^\s*([+\-−–]?\s*\d{1,3}(?:[ \u00a0\u202f]\d{3})*|[+\-−–]?\s*\d{1,9})[.,](\d{2})\s*USD\s*$""", RegexOption.IGNORE_CASE)
        val values = lines.mapNotNull { line ->
            val m = rx.matchEntire(line.trim()) ?: return@mapNotNull null
            val integer = m.groupValues[1].replace('−', '-').replace('–', '-').filterNot { it.isWhitespace() || it == '\u00a0' || it == '\u202f' }
            (integer + "." + m.groupValues[2]).toDoubleOrNull()?.takeIf { it.isFinite() }
        }.distinct()
        return values.singleOrNull()
    }

    fun isCloseAllLabel(raw: String): Boolean {
        val s = raw.trim().uppercase(Locale.US).replace(Regex("""\s+"""), " ")
        return s == "ЗАКРЫТЬ ВСЕ ПОЗИЦИИ" || s == "CLOSE ALL POSITIONS"
    }
    fun strictMoney(raw: String): Double? {
        val clean = raw.trim().replace('−', '-').replace('–', '-').replace(',', '.')
            .replace(Regex("""[ \u00a0\u202f]+"""), "")
        if (!Regex("""[+-]?\d{1,9}\.\d{2}""").matches(clean)) return null
        return clean.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    fun floatingPill(value: Double, raw: String, color: String): Double? {
        if (!value.isFinite()) return null
        val normalized = raw.trim().replace('−', '-').replace('–', '-')
        return when {
            normalized.startsWith("-") && color != "BLUE" -> -kotlin.math.abs(value)
            normalized.startsWith("+") && color != "RED" -> kotlin.math.abs(value)
            color == "RED" && !normalized.startsWith("+") -> -kotlin.math.abs(value)
            color == "BLUE" && !normalized.startsWith("-") -> kotlin.math.abs(value)
            else -> null
        }
    }
}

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
    private const val PROFIT_CENTS = 10L
    const val PROFIT_PER_ORDER_USD = PROFIT_CENTS / 100.0
    const val LOSS_PER_ORDER_USD = 1.00
    fun profitTarget(batch: Int): Double = (PROFIT_CENTS * batch.also { require(it > 0) }) / 100.0
    fun lossTarget(batch: Int): Double = LOSS_PER_ORDER_USD * batch.also { require(it > 0) }

    fun closeReason(totalUsd: Double?, batch: Int): String? {
        if (batch <= 0 || totalUsd == null || !totalUsd.isFinite()) return null
        return when {
            totalUsd <= -lossTarget(batch) -> "SL"
            totalUsd >= profitTarget(batch) -> "TP"
            else -> null
        }
    }

    // A row count is usable only for the same account total and a fully visible list.
    private val pendingOrder = Regex(
        """\b(?:BUY|SELL)\s+(?:LIMIT|STOP)(?:\s+LIMIT)?\b""",
        RegexOption.IGNORE_CASE
    )

    fun isPendingOrder(text: String) = pendingOrder.containsMatchIn(text)

    fun verificationTimedOut(startedAtMs: Long, nowMs: Long) =
        startedAtMs >= 0 && nowMs >= startedAtMs && nowMs - startedAtMs >= 10_000L

    fun rowPnl(text: String, color: String): Double? {
        val normalized = normalize(text)
        if (normalized == "0.00" || normalized == "0,00") return 0.0
        return usdTotal("$normalized USD",color)
    }

    fun positionCount(total: Double?, rowPnls: List<Double>, complete: Boolean): Int? {
        if (!complete || total == null || !total.isFinite() || rowPnls.isEmpty() ||
            rowPnls.any { !it.isFinite() }) return null
        val sum = rowPnls.sum()
        return rowPnls.size.takeIf { kotlin.math.abs(sum - total) < 0.005 }
    }

    fun freshFrame(start: Long, now: Long) =
        start >= 0L && now >= start && now - start <= 2000L

    fun batchSize(count: Int) = count.takeIf { it == 1 || it == 3 || it == 5 }
    fun consistentTotal(values: List<Double>) = values.distinct().singleOrNull()
    fun nonzeroUsd(text: String) = usdTotal(text,"BLUE")?.let { it != 0.0 } == true

    fun confirmedFlat(trade: Boolean, explicitEmpty: Boolean, rows: Boolean, total: Double?) =
        trade && explicitEmpty && !rows && (total == null || total == 0.0)
    private fun label(s: String)=s.trim().lowercase(Locale.ROOT).replace(Regex("""\s+""")," ")
    fun isTradeTitle(s: String)=label(s) in setOf("trade","торговля")
    fun isBottomTab(text: String,trade: Boolean): Boolean =
        if (trade) isTradeTitle(text) else label(text) in setOf("charts","чарты","графики")

    fun isPositionsMenu(text: String): Boolean =
        label(text) in setOf("⋮","…","more options","bulk operations","другие параметры","групповые операции")

    fun isPositionsTitle(s: String)=label(s) in setOf("positions","позиции")
    fun isBulkTitle(s: String)=label(s) in setOf("bulk operations","групповые операции")
    fun isLossOnly(s: String)=label(s) in setOf("close losing positions","закрыть убыточные позиции")

    /** Screenshot-derived text/geometry fixtures: no fixed device coordinates.
     * Requires exact title, unique full-close row below it and no overlap with
     * a distinct losing-only row. This returns evidence, not a gesture. */
    fun closeAllBounds(lines: List<FusionLocatedText>,width: Int,height: Int): FusionScreenRect? {
        if (width<=0 || height<=0 || lines.size>200) return null
        fun valid(b: FusionScreenRect?)=b!=null && b.valid &&
            b.left>=0 && b.top>=0 && b.right<=width && b.bottom<=height
        val title=lines.filter { isBulkTitle(it.text) }.singleOrNull()?.bounds ?: return null
        val button=lines.filter { exactCloseAll(it.text) }.singleOrNull()?.bounds ?: return null
        if (!valid(title) || !valid(button) || title.top<height*0.55 ||
            button.top<title.bottom || button.bottom>height*0.96) return null
        val losses=lines.filter { isLossOnly(it.text) }
        if (losses.size>1) return null
        if (losses.isNotEmpty()) {
            val loss=losses.single().bounds ?: return null
            if (!valid(loss) || loss.top<button.bottom) return null
        }
        return button
    }
    fun exactCloseAll(text: String): Boolean =
        text.trim().lowercase(Locale.ROOT).replace(Regex("""\s+""")," ") in
            setOf("close all positions","закрыть все позиции")
}

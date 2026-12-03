package com.turbotrader.app

/** Diagnostic coverage, not indicator values or a tradable signal. A failed
 * timeframe stays explicit; no previously read frame is silently reused. */
internal class FusionTimeframeAudit(symbols: List<String>) {
    private val assets=symbols.map(FusionTvOandaPolicy::normalizedBase)
        .filter { it.isNotBlank() }.distinct()
    private val intervals=listOf("M15","M5","M1")
    private val records=linkedMapOf<FusionScanTarget,Pair<Boolean,String>>()
    private val observations=linkedMapOf<FusionScanTarget,FusionAuditChartObservation>()
    private val ages=linkedMapOf<FusionScanTarget,Long>()
    fun recordObservation(target: FusionScanTarget, observation: FusionAuditChartObservation,
                          now: Long): Boolean {
        if (observation.target != target || observation.frameId <= 0 ||
            observation.capturedAtMs < 0 || now < observation.capturedAtMs ||
            now-observation.capturedAtMs > 1500L ||
            observations.values.any { it.frameId == observation.frameId }) return false
        if (!record(target,true,"OCR mos")) return false
        observations[target]=observation.copy(indicators=observation.indicators.toList(),
            layout=observation.layout?.let { it.copy(rows=it.rows.toList()) },
            pixels=observation.pixels?.let { it.copy(components=it.components.toList()) })
        ages[target]=now-observation.capturedAtMs
        return true
    }
    fun observations(): List<FusionAuditChartObservation> = observations.values.toList()

    fun next(symbol: String): FusionScanTarget? =
        if (symbol !in assets) null else intervals.map { FusionScanTarget(symbol,it) }
            .firstOrNull { it !in records }
    fun record(target: FusionScanTarget, ok: Boolean, reason: String): Boolean {
        if (next(target.baseSymbol) != target || reason.isBlank()) return false
        records[target]=ok to reason
        return true
    }
    fun markRemaining(symbol: String, reason: String) {
        while (true) {
            val target=next(symbol) ?: return
            if (!record(target,false,reason)) return
        }
    }
    fun allMatched(symbol: String): Boolean = symbol in assets &&
        intervals.all { records[FusionScanTarget(symbol,it)]?.first == true }
    /** Structured diagnostic report, no raw OCR text, screenshot, or account data.
     * Capture-to-accept age is not total scan time or trading latency. */
    fun detailedReport(): String = buildString {
        appendLine("MTF targets: ${records.size}/${assets.size*intervals.size}")
        for (symbol in assets) for (tf in intervals) {
            val target=FusionScanTarget(symbol,tf)
            val record=records[target]
            val obs=observations[target]
            append("$symbol $tf | ")
            append(when {
                record==null -> "NOT_TESTED"
                record.first -> "TEXT_MATCH"
                else -> "UNVERIFIED"
            })
            if (record!=null) append(" | "+record.second)
            if (obs!=null) {
                append(" | frame="+obs.frameId+" | capture_to_accept_ms="+ages[target])
                    if (obs.autoScaleVerified) append(" | auto_scale=CONFIRMED")
                append(" | indicator_candidates="+obs.indicators.size)
                if (obs.indicators.isNotEmpty())
                    append(" ["+obs.indicators.take(20).joinToString(",") {
                        "${it.name}(${it.period})=${it.value}"
                    }+"]")
                val layout=obs.layout
                if (layout!=null) {
                    append(" | window="+layout.width+"x"+layout.height+
                        " header_anchor="+layout.header.coords())
                    append(" | located_rows="+layout.rows.size)
                } else append(" | header_anchor=UNVERIFIED")
                val pixels=obs.pixels
                if (pixels!=null) {
                    append(" | color_components="+pixels.count)
                    append(" | grid="+pixels.width+"x"+pixels.height)
                    val g=pixels.geometry
                    if (g!=null) append(" | geometry_candidate="+g.componentExtent.coords()+
                        " | spacing_px="+g.spacingPx+" | axis_candidates="+g.axisCount)
                    else append(" | geometry_candidate=UNVERIFIED")
                } else append(" | pixels=UNVERIFIED")
            }
            appendLine()
        }
        append("Diagnostic candidates only; no calibrated plot, verified candles or trade authorization.")
    }

    fun summary(): String {
        val total=assets.size*intervals.size
        val matched=records.values.count { it.first }
        val indicatorFrames=observations.values.count { it.indicators.isNotEmpty() }
        val locatedFrames=observations.values.count { it.layout != null }
        val pixelFrames=observations.values.count { it.pixels != null }
        val pixelDetail=observations.values.lastOrNull { it.pixels != null }?.let {
            val v=it.pixels ?: return@let ""
            "\nPiksel nomzodlari (sham tasdiqlanmagan): "+it.target.baseSymbol+" "+
                it.target.timeframe+" soni="+v.count+"; "+v.extent.coords()+
                " grid="+v.width+"x"+v.height +
                (v.geometry?.let { g -> "\nGeometriya nomzodi (kalibrlanmagan): "+
                    "oraliq="+g.spacingPx+"px; obyekt hududi="+g.componentExtent.coords()+
                    "; shkala yozuvlari="+g.axisCount } ?: "")
        }.orEmpty()
        val lastLayout=observations.values.lastOrNull { it.layout != null }
        val layoutDetail=lastLayout?.let { observation ->
            val l=observation.layout ?: return@let ""
            "\nOCR joylashuvi (piksel, ROI emas): "+observation.target.baseSymbol+" "+
                observation.target.timeframe+" "+l.width+"x"+l.height+
                " sarlavha="+l.header.coords()+"; "+
                l.rows.take(5).joinToString(" ") { "${it.row.name}(${it.row.period})@${it.bounds.coords()}" }
        }.orEmpty()
        val latest=observations.values.lastOrNull { it.indicators.isNotEmpty() }
        val detail=latest?.let { value ->
            "\nMatn (tasdiqlanmagan ROI): "+value.target.baseSymbol+" "+value.target.timeframe+" "+
                value.indicators.take(8).joinToString(" ") { "${it.name}(${it.period})=${it.value}" }
        }.orEmpty()
        return "MTF ${records.size}/$total; OCR mos: $matched; indikator matni: $indicatorFrames; joylashuv: $locatedFrames; piksel: $pixelFrames\n"+
            assets.joinToString(" | ") { symbol ->
                symbol+": "+intervals.joinToString("/") { tf ->
                    val r=records[FusionScanTarget(symbol,tf)]
                    tf+when(r?.first) { true -> ":+"
                        false -> ":?" ; null -> ":-" } +
                        (observations[FusionScanTarget(symbol,tf)]?.let { "(${it.indicators.size})" } ?: "")
                }
            } + detail + layoutDetail + pixelDetail
    }
}

package com.turbotrader.app

/** Actual full-window OCR text anchors, not calibrated plot/indicator regions,
 * gesture coordinates or independent proof of displayed values. */
internal data class FusionLocatedText(val text: String,val bounds: FusionScreenRect?)
internal data class FusionLocatedIndicator(val row: FusionIndicatorAuditRow,val bounds: FusionScreenRect)
internal data class FusionAuditLayout(val width: Int,val height: Int,
    val header: FusionScreenRect,val rows: List<FusionLocatedIndicator>)

internal fun FusionScreenRect.coords() = "$left,$top,$right,$bottom"

internal object FusionAuditSpatialEvidence {
    fun measure(target: FusionScanTarget,width: Int,height: Int,
                lines: List<FusionLocatedText>): FusionAuditLayout? {
        if (width <= 0 || height <= 0 || lines.size > 200 ||
            lines.any { it.text.length > 512 }) return null
        fun inside(b: FusionScreenRect?) = b != null && b.left >= 0 && b.top >= 0 &&
            b.right > b.left && b.bottom > b.top && b.right <= width && b.bottom <= height
        fun overlaps(a: FusionScreenRect,b: FusionScreenRect) =
            a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

        // Separate interval controls may pass the text-only audit but
        // cannot fabricate a combined spatial header anchor.
        val all=FusionChartHeaderParser.parse(lines.map { it.text },target.baseSymbol) ?: return null
        if (all.timeframe != target.timeframe) return null
        val headerLine=lines.filter {
            FusionChartHeaderParser.parse(listOf(it.text),target.baseSymbol)?.timeframe == target.timeframe
        }.singleOrNull() ?: return null
        val header=headerLine.bounds ?: return null
        if (!inside(header)) return null

        val unique=FusionIndicatorAuditText.read(lines.map { it.text })
        val located=unique.mapNotNull { row ->
            val line=lines.filter {
                FusionIndicatorAuditText.read(listOf(it.text)).singleOrNull() == row
            }.singleOrNull() ?: return@mapNotNull null
            val b=line.bounds ?: return@mapNotNull null
            if (!inside(b) || overlaps(header,b)) null else FusionLocatedIndicator(row,b)
        }
        val clear=located.filter { a -> located.none { b -> a !== b && overlaps(a.bounds,b.bounds) } }
        return FusionAuditLayout(width,height,header,clear)
    }
}

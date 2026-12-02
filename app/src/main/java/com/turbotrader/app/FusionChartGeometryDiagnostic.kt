package com.turbotrader.app

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** Same-frame geometry hypothesis only. Bounds enclose color candidates,
 * NOT the plot; axis text is not independently verified price evidence.
 * No clipping, realtime-edge, chart fit or touch authorization is inferred. */
internal data class FusionChartGeometryCandidate(
    val componentExtent: FusionScreenRect,
    val spacingPx: Double,
    val axisCount: Int
)

internal object FusionChartGeometryDiagnostic {
    private val decimal=Regex("""^[0-9]{1,18}(?:\.[0-9]{1,12})?$""")
    private fun median(v: List<Double>): Double {
        val s=v.sorted()
        return if (s.size%2==1) s[s.size/2] else (s[s.size/2-1]+s[s.size/2])/2
    }
    fun measure(report: FusionCandlePixelReport,width: Int,height: Int,
                lines: List<FusionLocatedText>): FusionChartGeometryCandidate? {
        val gw=report.width; val gh=report.height
        if (width <= 0 || height <= 0 || gw !in 40..360 || gh !in 40..640 ||
            lines.size>200 || report.count !in 6..512 ||
            report.components.size != report.count) return null
        val boxes=report.components.sortedBy { it.left }
        if (boxes.any { !it.valid || it.left<0 || it.top<0 || it.right>gw || it.bottom>gh })
            return null
        if (boxes.zipWithNext().any { (a,b) -> a.right>b.left }) return null
        val extent=FusionScreenRect(boxes.minOf { it.left },boxes.minOf { it.top },
            boxes.maxOf { it.right },boxes.maxOf { it.bottom })
        if (extent!=report.extent || extent.width<gw/4 || extent.height<10) return null
        val centers=boxes.map { (it.left+it.right)/2.0 }
        val gaps=centers.zipWithNext { a,b -> b-a }
        val spacing=median(gaps)
        if (spacing<3 || gaps.any { abs(it-spacing)>spacing*0.25 }) return null
        val bodyWidth=median(boxes.map { it.width.toDouble() })
        if (bodyWidth>spacing*0.85 ||
            boxes.any { it.width<bodyWidth*0.5 || it.width>bodyWidth*1.8 }) return null

        fun scaleX(x: Int)=x.toDouble()*width/gw
        fun scaleY(y: Int)=y.toDouble()*height/gh
        val original=FusionScreenRect(floor(scaleX(extent.left)).toInt(),
            floor(scaleY(extent.top)).toInt(),ceil(scaleX(extent.right)).toInt(),
            ceil(scaleY(extent.bottom)).toInt())
        val axis=lines.mapNotNull { line ->
            val b=line.bounds ?: return@mapNotNull null
            val text=line.text.trim()
            if (!b.valid || b.left<original.right || b.right>width || b.top<0 ||
                b.bottom>height || b.left<width*0.75 || !decimal.matches(text))
                return@mapNotNull null
            val p=text.toDoubleOrNull() ?: return@mapNotNull null
            if (!p.isFinite() || p<=0) null else Triple(b,(b.top+b.bottom)/2.0,p)
        }.sortedBy { it.second }
        // All candidate right-axis labels must agree; don't cherry-pick a subset.
        if (axis.size !in 3..30 || axis.first().first.top>original.top ||
            axis.last().first.bottom<original.bottom) return null
        if (axis.maxOf { it.first.right }-axis.minOf { it.first.right }>width*0.05)
            return null
        val pairs=axis.zipWithNext()
        if (pairs.any { (a,b) -> a.first.bottom>b.first.top || b.second<=a.second ||
                a.third<=b.third }) return null
        val slopes=pairs.map { (a,b) -> (a.third-b.third)/(b.second-a.second) }
        val slope=median(slopes)
        if (!slope.isFinite() || slope<=0 || slopes.any { abs(it-slope)>slope*0.15 })
            return null
        return FusionChartGeometryCandidate(original,spacing*width/gw,axis.size)
    }
}

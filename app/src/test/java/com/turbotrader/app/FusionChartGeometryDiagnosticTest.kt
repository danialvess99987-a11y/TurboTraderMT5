package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionChartGeometryDiagnosticTest {
    private val boxes=(0..5).map { i -> FusionScreenRect(10+i*12,30+i,14+i*12,50+i) }
    private val report=FusionCandlePixelReport(120,160,6,FusionScreenRect(10,30,74,55),boxes)
    private fun axis(value: String,y: Int)=FusionLocatedText(value,FusionScreenRect(190,y,235,y+8))
    private val labels=listOf(axis("110.0",50),axis("100.0",80),axis("90.0",110))
    @Test fun mapsRegularCandidatesAndConsistentAxisToOriginalPixels() {
        val g=FusionChartGeometryDiagnostic.measure(report,240,320,labels)!!
        assertEquals(FusionScreenRect(20,60,148,110),g.componentExtent)
        assertEquals(24.0,g.spacingPx,0.0)
        assertEquals(3,g.axisCount)
    }
    @Test fun rejectsIrregularComponentsOrUnboundedList() {
        val bad=boxes.toMutableList().apply { this[2]=FusionScreenRect(39,32,43,52) }
        assertNull(FusionChartGeometryDiagnostic.measure(report.copy(components=bad),240,320,labels))
        assertNull(FusionChartGeometryDiagnostic.measure(report.copy(components=emptyList()),240,320,labels))
    }
    @Test fun rejectsUnprovenOrInconsistentAxis() {
        assertNull(FusionChartGeometryDiagnostic.measure(report,240,320,emptyList()))
        assertNull(FusionChartGeometryDiagnostic.measure(report,240,320,
            labels.dropLast(1)+axis("105.0",110)))
        assertNull(FusionChartGeometryDiagnostic.measure(report,240,320,
            labels.dropLast(1)+axis("20.0",110)))
        assertNull(FusionChartGeometryDiagnostic.measure(report,240,320,labels.map {
            it.copy(bounds=FusionScreenRect(100,it.bounds!!.top,140,it.bounds.bottom))
        }))
    }
}

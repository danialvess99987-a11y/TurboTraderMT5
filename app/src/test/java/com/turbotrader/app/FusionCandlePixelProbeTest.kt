package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionCandlePixelProbeTest {
    private val w=120
    private val h=160
    private val red=0xffef4444.toInt()
    private val green=0xff089981.toInt()
    private fun fill(p: IntArray,r: FusionScreenRect,c: Int) {
        for (y in r.top until r.bottom) for (x in r.left until r.right) p[y*w+x]=c
    }
    private fun fixture(): IntArray {
        val p=IntArray(w*h){0xff111827.toInt()}
        fill(p,FusionScreenRect(12,50,16,65),green)
        fill(p,FusionScreenRect(28,63,32,78),red)
        fill(p,FusionScreenRect(44,42,48,57),green)
        fill(p,FusionScreenRect(0,100,120,102),red)
        return p
    }
    @Test fun findsSeparatedComponentsAndIgnoresHorizontalLine() {
        val r=FusionCandlePixelProbe.read(w,h,fixture(),emptyList())!!
        assertEquals(3,r.count)
        assertEquals(FusionScreenRect(12,42,48,78),r.extent)
    }
    @Test fun excludesOcrBoundsAndRejectsInsufficientCandidates() {
        assertNull(FusionCandlePixelProbe.read(w,h,fixture(),
            listOf(FusionScreenRect(10,45,18,70))))
    }
    @Test fun rejectsEmptyOversizedOrInvalidInputs() {
        assertNull(FusionCandlePixelProbe.read(w,h,IntArray(w*h),emptyList()))
        assertNull(FusionCandlePixelProbe.read(2000,2000,IntArray(1),emptyList()))
        assertNull(FusionCandlePixelProbe.read(w,h,fixture(),
            listOf(FusionScreenRect(-1,0,5,10))))
    }
}

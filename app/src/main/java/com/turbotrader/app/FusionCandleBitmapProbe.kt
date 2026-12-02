package com.turbotrader.app

import android.graphics.Bitmap
import kotlin.math.ceil
import kotlin.math.floor

/** Bounded pixel diagnostics on a worker thread. Never owns the input bitmap. */
internal object FusionCandleBitmapProbe {
    fun read(source: Bitmap,boxes: List<FusionScreenRect>,
             located: List<FusionLocatedText> = emptyList()): FusionCandlePixelReport? {
        if (source.isRecycled || source.width<=0 || source.height<=0 || boxes.size>200)
            return null
        val ratio=minOf(1.0,360.0/source.width,640.0/source.height)
        val w=(source.width*ratio).toInt()
        val h=(source.height*ratio).toInt()
        if (w<40 || h<40) return null
        if (boxes.any { !it.valid || it.left<0 || it.top<0 ||
                it.right>source.width || it.bottom>source.height }) return null
        val scaled=Bitmap.createScaledBitmap(source,w,h,false)
        try {
            val pixels=IntArray(w*h)
            scaled.getPixels(pixels,0,w,0,0,w,h)
            val excluded=boxes.map {
                FusionScreenRect(
                    floor(it.left.toDouble()*w/source.width).toInt(),
                    floor(it.top.toDouble()*h/source.height).toInt(),
                    ceil(it.right.toDouble()*w/source.width).toInt(),
                    ceil(it.bottom.toDouble()*h/source.height).toInt())
            }
            val report=FusionCandlePixelProbe.read(w,h,pixels,excluded) ?: return null
            return report.copy(geometry=FusionChartGeometryDiagnostic.measure(
                report,source.width,source.height,located))
        } finally {
            if (scaled !== source) scaled.recycle()
        }
    }
}

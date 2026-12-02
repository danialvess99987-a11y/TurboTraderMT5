package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionInspectionTouchGateTest {
    private val frame = FusionChartInspectionFrame(FusionApp.TRADING_VIEW,"XAUUSD","M5",
        7,1L,100L,FusionScreenRect(20,40,380,550),true,true,false,
        FusionTouchPoint(250,300),null)
    private val cmd = FusionChartInspectionCommand(1L,
        FusionChartInspectionCommand.Action.LONG_PRESS_CANDLE,7,1L,FusionTouchPoint(250,300))
    private val bounds = FusionScreenRect(10,50,410,650)
    private val layer = FusionWindowLayer(7,1,bounds)
    private fun layers(vararg others: FusionWindowLayer) =
        FusionWindowLayerSnapshot(7,100L,listOf(layer)+others,true)
    private fun point(current: FusionScreenRect = bounds, width: Int = 400,
                      overlay: Boolean? = true, layers: FusionWindowLayerSnapshot? = layers(),
                      now: Long = 101L) =
        FusionInspectionTouchGate.point(frame,cmd,width,600,bounds,current,layers,overlay,now)

    @Test fun mapsWindowLocalCoordinatesWithOffset() {
        assertEquals(FusionPixel(260,350),point())
    }
    @Test fun rejectsChangedOrScaledWindow() {
        assertNull(point(current=FusionScreenRect(20,50,420,650)))
        assertNull(point(width=200))
    }
    @Test fun rejectsObstructionAndUnknownOverlay() {
        assertNull(point(overlay=null))
        assertNull(point(overlay=false))
        assertNull(point(layers=null))
        assertNull(point(layers=layers(FusionWindowLayer(9,2,FusionScreenRect(200,200,300,400)))))
    }
    @Test fun rejectsStaleFrameOrWrongWindowLayers() {
        assertNull(point(now=1601L))
        assertNull(point(layers=layers().copy(targetWindowId=8)))
    }
}

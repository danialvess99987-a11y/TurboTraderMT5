package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionChartInspectionBrainTest {
    private fun frame(id: Long = 1L, at: Long = 100L,
                      visible: Boolean? = false, symbol: String = "XAUUSD") =
        FusionChartInspectionFrame(FusionApp.TRADING_VIEW,symbol,"M5",7,id,at,
            FusionScreenRect(20,40,400,600),true,true,visible,
            FusionTouchPoint(250,300),
            FusionTvChartSourceProof.fromObservedChartLabels("OANDA",symbol,id,7,at,true))
    private val press = FusionChartInspectionCommand.Action.LONG_PRESS_CANDLE
    private val exit = FusionChartInspectionCommand.Action.TAP_TO_EXIT

    @Test fun freshPostActionFrameConfirmsInspectionAndExit() {
        val b=FusionChartInspectionBrain()
        val f=frame()
        val cmd=b.propose(f,101,press)!!
        assertTrue(b.beginDispatch(cmd,f,102))
        assertEquals(FusionChartInspectionBrain.Status.WAITING,b.observe(f,103))
        val inspected=frame(2,104,true)
        assertEquals(FusionChartInspectionBrain.Status.CONFIRMED,b.observe(inspected,105))
        val leave=b.propose(inspected,106,exit)!!
        assertTrue(b.beginDispatch(leave,inspected,107))
        assertEquals(FusionChartInspectionBrain.Status.CONFIRMED,b.observe(frame(3,108,false),109))
    }

    @Test fun wrongAppUnverifiedSourceUnknownModeAndObstructionRejected() {
        val b=FusionChartInspectionBrain()
        val f=frame()
        assertNull(b.propose(f.copy(app=FusionApp.META_TRADER_5),101,press))
        assertNull(b.propose(f.copy(sourceProof=null),101,press))
        assertNull(b.propose(f.copy(inspectionVisible=null),101,press))
        assertNull(b.propose(f.copy(clearPlot=false),101,press))
        assertNull(b.propose(f.copy(obstructed=listOf(FusionScreenRect(240,290,260,310))),101,press))
        assertNull(b.propose(f.copy(candlePoint=FusionTouchPoint(21,41)),101,press))
        assertNull(b.propose(f,2000,press))
    }

    @Test fun changedWindowOrGeometryCannotDispatch() {
        val b=FusionChartInspectionBrain()
        val f=frame()
        val cmd=b.propose(f,101,press)!!
        assertFalse(b.beginDispatch(cmd,f.copy(plot=FusionScreenRect(30,40,400,600)),102))
        assertEquals(FusionChartInspectionBrain.Status.FAILED,b.status)
    }

    @Test fun staleEvidenceAndUnexpectedChartCannotConfirm() {
        val b=FusionChartInspectionBrain()
        val f=frame()
        val cmd=b.propose(f,101,press)!!
        assertTrue(b.beginDispatch(cmd,f,102))
        assertEquals(FusionChartInspectionBrain.Status.WAITING,b.observe(frame(2,102,true),103))
        assertEquals(FusionChartInspectionBrain.Status.FAILED,b.observe(frame(3,104,true,"EURUSD"),105))
    }

    @Test fun timeoutNeverAuthorizesRepeatedGesture() {
        val b=FusionChartInspectionBrain()
        val f=frame()
        val cmd=b.propose(f,101,press)!!
        assertTrue(b.beginDispatch(cmd,f,102))
        assertFalse(b.beginDispatch(cmd,f,103))
        assertEquals(FusionChartInspectionBrain.Status.FAILED,b.tick(5103))
        assertNull(b.propose(frame(2,5104),5105,press))
    }
}

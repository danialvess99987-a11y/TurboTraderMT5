package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionInspectionSequenceTest {
    private fun frame(id: Long, at: Long, visible: Boolean) =
        FusionChartInspectionFrame(FusionApp.TRADING_VIEW,"XAUUSD","M5",7,id,at,
            FusionScreenRect(20,40,400,600),true,true,visible,
            FusionTouchPoint(250,300),
            FusionTvChartSourceProof.fromObservedChartLabels("OANDA","XAUUSD",id,7,at,true))
    private val labels=listOf("O 2 H 3 L 1 C 2.5")
    private class Harness {
        val brain=FusionChartInspectionBrain()
        val seq=FusionInspectionSequence(brain)
        var command: FusionChartInspectionCommand?=null
        fun send(f: FusionChartInspectionFrame, now: Long): (FusionChartInspectionCommand)->Boolean =
            { c -> command=c; brain.beginDispatch(c,f,now) }
    }
    @Test fun completeSequencePublishesOnlyAfterVerifiedExit() {
        val h=Harness()
        val first=frame(1,100,false)
        assertTrue(h.seq.start(first,101,h.send(first,101)))
        val open=h.command!!
        val inspected=frame(2,104,true)
        h.seq.observe(inspected,labels,105,h.send(inspected,105))
        assertEquals(FusionInspectionSequence.Phase.OPENING,h.seq.phase)
        h.seq.gestureFinished(open,true,106)
        h.seq.observe(inspected,labels,107,h.send(inspected,107))
        assertEquals(FusionInspectionSequence.Phase.OPENING,h.seq.phase)
        val fresh=frame(3,108,true)
        h.seq.observe(fresh,labels,109,h.send(fresh,109))
        assertEquals(FusionInspectionSequence.Phase.CLOSING,h.seq.phase)
        assertNull(h.seq.result)
        h.seq.gestureFinished(open,false,110)
        assertTrue(h.seq.physicalPending)
        h.seq.gestureFinished(h.command!!,true,111)
        val closed=frame(4,112,false)
        h.seq.observe(closed,emptyList(),113,h.send(closed,113))
        assertEquals(FusionInspectionSequence.Phase.COMPLETE,h.seq.phase)
        assertEquals(3L,h.seq.result!!.frameId)
    }
    @Test fun failedReadWaitsForNewFrame() {
        val h=Harness()
        val first=frame(1,100,false)
        h.seq.start(first,101,h.send(first,101))
        h.seq.gestureFinished(h.command!!,true,102)
        val f=frame(2,103,true)
        h.seq.observe(f,listOf("bad"),104,h.send(f,104))
        assertEquals(FusionInspectionSequence.Phase.READING,h.seq.phase)
        h.seq.observe(f,labels,105,h.send(f,105))
        assertEquals(FusionInspectionSequence.Phase.READING,h.seq.phase)
        val g=frame(3,106,true)
        h.seq.observe(g,labels,107,h.send(g,107))
        assertEquals(FusionInspectionSequence.Phase.CLOSING,h.seq.phase)
    }
    @Test fun timeoutDoesNotReleasePhysicalGesture() {
        val h=Harness()
        val f=frame(1,100,false)
        h.seq.start(f,101,h.send(f,101))
        h.seq.tick(6000)
        assertEquals(FusionInspectionSequence.Phase.FAILED,h.seq.phase)
        assertTrue(h.seq.physicalPending)
        assertFalse(h.seq.reset())
        h.seq.gestureFinished(h.command!!,true,6001)
        assertTrue(h.seq.reset())
    }
    @Test fun cancellationAndDispatchRejectionNeverPublish() {
        val h=Harness()
        val f=frame(1,100,false)
        h.seq.start(f,101,h.send(f,101))
        h.seq.gestureFinished(h.command!!,false,102)
        assertEquals(FusionInspectionSequence.Phase.FAILED,h.seq.phase)
        assertNull(h.seq.result)
        assertTrue(h.seq.reset())
        assertFalse(h.seq.start(f,103){false})
        assertNull(h.seq.result)
    }
    @Test fun cancellationAfterReadDoesNotPublishOrReleasePendingExit() {
        val h=Harness()
        val first=frame(1,100,false)
        assertTrue(h.seq.start(first,101,h.send(first,101)))
        h.seq.gestureFinished(h.command!!,true,102)
        val inspected=frame(2,103,true)
        h.seq.observe(inspected,labels,104,h.send(inspected,104))
        assertEquals(FusionInspectionSequence.Phase.CLOSING,h.seq.phase)
        h.seq.fail("service-stopped")
        assertNull(h.seq.result)
        assertTrue(h.seq.physicalPending)
        assertFalse(h.seq.reset())
        h.seq.gestureFinished(h.command!!,true,105)
        assertTrue(h.seq.reset())
    }
}

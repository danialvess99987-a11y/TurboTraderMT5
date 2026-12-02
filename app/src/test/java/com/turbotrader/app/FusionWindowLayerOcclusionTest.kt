package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

/** Pixel coordinates are screen-aligned, not window-only bitmap coordinates. */
class FusionWindowLayerOcclusionTest {
    private val app=FusionWindowLayer(10,5,FusionScreenRect(0,0,800,1600))
    private val plot=FusionScreenRect(40,120,760,1270)
    private val now=10_000L

    private fun snapshot(vararg others:FusionWindowLayer) =
        FusionWindowLayerSnapshot(10,now,listOf(app)+others,true)
    private fun result(s:FusionWindowLayerSnapshot?) =
        FusionWindowLayerOcclusion.evaluate(s,plot,now+200)

    @Test fun imeAboveChartAndIntersectingPlotBlocksAdjustments() {
        val keyboard=FusionWindowLayer(30,20,FusionScreenRect(0,800,800,1600))
        assertEquals(FusionObstruction.OBSTRUCTED,result(snapshot(keyboard)))
    }

    @Test fun systemDialogOrForeignWindowAboveChartBlocksGesture() {
        val dialog=FusionWindowLayer(22,12,FusionScreenRect(200,450,600,650))
        assertEquals(FusionObstruction.OBSTRUCTED,result(snapshot(dialog)))
    }

    @Test fun floatingOverlayOutsideActualPlotDoesNotOverlap() {
        val control=FusionWindowLayer(33,35,FusionScreenRect(0,0,800,80))
        assertEquals(FusionObstruction.NO_REPORTED_OBSTRUCTION,result(snapshot(control)))
    }

    @Test fun lowerLayerWindowDoesNotObstructForegroundPlot() {
        val background=FusionWindowLayer(8,2,FusionScreenRect(0,0,800,1600))
        assertEquals(FusionObstruction.NO_REPORTED_OBSTRUCTION,result(snapshot(background)))
    }

    @Test fun missingWindowMetadataIsNeverAssumedClear() {
        assertEquals(FusionObstruction.UNKNOWN,result(null))
        assertEquals(FusionObstruction.UNKNOWN,result(
            FusionWindowLayerSnapshot(10,now,emptyList(),false)))
        assertEquals(FusionObstruction.UNKNOWN,result(
            FusionWindowLayerSnapshot(10,now,listOf(app.copy(windowId=11)),true)))
    }

    @Test fun expiredOrFutureSnapshotIsUnknown() {
        assertEquals(FusionObstruction.UNKNOWN,
            FusionWindowLayerOcclusion.evaluate(snapshot(),plot,now+2000))
        assertEquals(FusionObstruction.UNKNOWN,
            FusionWindowLayerOcclusion.evaluate(snapshot(),plot,now-1))
    }

    @Test fun sameLayerOtherWindowHasAmbiguousDepth() {
        val equal=FusionWindowLayer(40,5,FusionScreenRect(50,300,400,500))
        assertEquals(FusionObstruction.UNKNOWN,result(snapshot(equal)))
    }

    @Test fun imageOnlyNoReportedObstructionDoesNotProveOwnOverlayClear() {
        assertNull(FusionChartObstructionGate.chartOccluded(
            FusionObstruction.NO_REPORTED_OBSTRUCTION,null))
        assertNull(FusionChartObstructionGate.chartOccluded(
            FusionObstruction.NO_REPORTED_OBSTRUCTION,false))
        assertEquals(false,FusionChartObstructionGate.chartOccluded(
            FusionObstruction.NO_REPORTED_OBSTRUCTION,true))
    }

    @Test fun confirmedUpperLayerBlocksEvenIfOwnOverlayWasClear() {
        assertEquals(true,FusionChartObstructionGate.chartOccluded(
            FusionObstruction.OBSTRUCTED,true))
        assertNull(FusionChartObstructionGate.chartOccluded(
            FusionObstruction.UNKNOWN,true))
    }

    @Test fun chartOutsideCapturedTargetBoundsCannotBeAssumedClear() {
        val outside=FusionScreenRect(-5,100,700,1270)
        assertEquals(FusionObstruction.UNKNOWN,
            FusionWindowLayerOcclusion.evaluate(snapshot(),outside,now+100))
    }
}

package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class WindowCaptureGeometryTest {
    @Test fun rejectsStaleOrResizedCaptureEvenWithSameWindowId() {
        val target = WindowCaptureGeometry.Target(7,0,48,720,1490,720,1600,false)
        assertTrue(WindowCaptureGeometry.accepts(target,target.copy(),100L,100L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,target.copy(top=50),100L,100L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,target.copy(width=690),100L,100L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,target.copy(height=1400),100L,100L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,target.copy(displayWidth=1600,displayHeight=720),100L,100L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,target.copy(multiple=true),100L,100L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,target.copy(id=8),100L,100L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,null,100L,100L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,target,100L,101L,true))
        assertFalse(WindowCaptureGeometry.accepts(target,target,100L,100L,false))
    }

    @Test fun choosesIsolatedMt5Window() {
        assertTrue(WindowCaptureGeometry.useWindowCapture(35,false,720,1490,720,1600))
        assertFalse(WindowCaptureGeometry.useWindowCapture(33,false,720,1490,720,1600))
        assertFalse(WindowCaptureGeometry.useWindowCapture(35,true,720,1490,720,1600))
        assertFalse(WindowCaptureGeometry.useWindowCapture(35,false,400,300,720,1600))
    }
    @Test fun separatelyCompositedMenuUsesCleanDisplayEvenWithOneReportedWindow() {
        assertFalse(WindowCaptureGeometry.useWindowCapture(35,false,720,1490,720,1600,true))
        assertTrue(WindowCaptureGeometry.useWindowCapture(35,false,720,1490,720,1600,false))
    }
    @Test fun restoresScreenCoordinatesWithoutScaling() {
        assertEquals(WindowCaptureGeometry.Placement(false,0,48),WindowCaptureGeometry.placement(true,720,1490,720,1600,0,48,720,1490))
        assertEquals(WindowCaptureGeometry.Placement(true,0,0),WindowCaptureGeometry.placement(true,720,1600,720,1600,0,48,720,1490))
        assertNull(WindowCaptureGeometry.placement(true,710,1490,720,1600,0,48,720,1490))
        assertNull(WindowCaptureGeometry.placement(false,720,1490,720,1600,0,48,720,1490))
    }
}

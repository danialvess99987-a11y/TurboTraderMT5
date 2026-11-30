package com.turbotrader.app
import org.junit.Assert.*
import org.junit.Test

class WindowCaptureGeometryTest {
    @Test fun choosesIsolatedMt5Window() {
        assertTrue(WindowCaptureGeometry.useWindowCapture(35,false,720,1490,720,1600))
        assertFalse(WindowCaptureGeometry.useWindowCapture(33,false,720,1490,720,1600))
        assertFalse(WindowCaptureGeometry.useWindowCapture(35,true,720,1490,720,1600))
        assertFalse(WindowCaptureGeometry.useWindowCapture(35,false,400,300,720,1600))
    }
    @Test fun restoresScreenCoordinatesWithoutScaling() {
        assertEquals(WindowCaptureGeometry.Placement(false,0,48),WindowCaptureGeometry.placement(true,720,1490,720,1600,0,48,720,1490))
        assertEquals(WindowCaptureGeometry.Placement(true,0,0),WindowCaptureGeometry.placement(true,720,1600,720,1600,0,48,720,1490))
        assertNull(WindowCaptureGeometry.placement(true,710,1490,720,1600,0,48,720,1490))
        assertNull(WindowCaptureGeometry.placement(false,720,1490,720,1600,0,48,720,1490))
    }
}

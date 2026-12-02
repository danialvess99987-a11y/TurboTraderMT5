package com.turbotrader.app

import org.junit.Assert.*
import org.junit.Test

class FusionWindowCoordinatesTest {
    @Test fun mapsTopLeftWithDisplayOffsetsAndScaling() {
        val rect = FusionScreenRect(100, 200, 500, 1000)
        assertEquals(
            FusionPixel(101, 201),
            FusionWindowCoordinates.mapImagePixelToScreen(
                FusionPixel(0, 0), 200, 400, rect
            )
        )
    }

    @Test fun mapsBottomRightWithoutExceedingWindow() {
        val rect = FusionScreenRect(100, 200, 500, 1000)
        assertEquals(
            FusionPixel(499, 999),
            FusionWindowCoordinates.mapImagePixelToScreen(
                FusionPixel(199, 399), 200, 400, rect
            )
        )
    }

    @Test fun mapsLandscapeOrRotatedWindowWithoutHardcodedPhoneSize() {
        val rect = FusionScreenRect(24, 52, 1024, 552)
        assertEquals(
            FusionPixel(523, 301),
            FusionWindowCoordinates.mapImagePixelToScreen(
                FusionPixel(999, 499), 2000, 1000, rect
            )
        )
    }

    @Test fun rejectsCoordinatesOutsideActualWindowBitmap() {
        val rect = FusionScreenRect(0, 0, 300, 700)
        assertNull(FusionWindowCoordinates.mapImagePixelToScreen(FusionPixel(-1, 0), 300, 700, rect))
        assertNull(FusionWindowCoordinates.mapImagePixelToScreen(FusionPixel(300, 0), 300, 700, rect))
        assertNull(FusionWindowCoordinates.mapImagePixelToScreen(FusionPixel(0, 700), 300, 700, rect))
    }

    @Test fun rejectsInvalidDimensions() {
        assertNull(FusionWindowCoordinates.mapImagePixelToScreen(
            FusionPixel(0, 0), 0, 20, FusionScreenRect(0, 0, 100, 100)
        ))
        assertNull(FusionWindowCoordinates.mapImagePixelToScreen(
            FusionPixel(0, 0), 50, 20, FusionScreenRect(100, 100, 100, 100)
        ))
    }

    @Test fun mapsASelectionRectangleWithoutUsingGlobalCoordinates() {
        val mapped = FusionWindowCoordinates.mapImageRectToScreen(
            FusionScreenRect(10, 20, 30, 40),
            100, 100, FusionScreenRect(200, 300, 400, 500)
        )
        assertEquals(FusionScreenRect(221, 341, 260, 380), mapped)
    }
}

package com.turbotrader.app

/**
 * Converts pixels from a window-only screenshot into absolute display
 * coordinates. This is math only: it does not tap the screen.
 *
 * Crops and scaling are explicitly represented. No fixed screen resolution,
 * bar height or device-specific coordinates are hard-coded.
 */
internal data class FusionScreenRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val valid: Boolean get() = width > 0 && height > 0
}

internal data class FusionPixel(val x: Int, val y: Int)

internal object FusionWindowCoordinates {
    fun mapImagePixelToScreen(
        imagePixel: FusionPixel,
        imageWidth: Int,
        imageHeight: Int,
        window: FusionScreenRect
    ): FusionPixel? {
        if (!window.valid || imageWidth <= 0 || imageHeight <= 0) return null
        if (imagePixel.x !in 0 until imageWidth || imagePixel.y !in 0 until imageHeight) return null
        val screenX = window.left +
            ((imagePixel.x.toDouble() + 0.5) * window.width / imageWidth).toInt()
        val screenY = window.top +
            ((imagePixel.y.toDouble() + 0.5) * window.height / imageHeight).toInt()
        return FusionPixel(
            screenX.coerceIn(window.left, window.right - 1),
            screenY.coerceIn(window.top, window.bottom - 1)
        )
    }

    fun mapImageRectToScreen(
        image: FusionScreenRect,
        imageWidth: Int,
        imageHeight: Int,
        window: FusionScreenRect
    ): FusionScreenRect? {
        if (!image.valid || image.left < 0 || image.top < 0 ||
            image.right > imageWidth || image.bottom > imageHeight) return null
        val upperLeft = mapImagePixelToScreen(
            FusionPixel(image.left, image.top), imageWidth, imageHeight, window
        ) ?: return null
        val lowerRight = mapImagePixelToScreen(
            FusionPixel(image.right - 1, image.bottom - 1), imageWidth, imageHeight, window
        ) ?: return null
        return FusionScreenRect(
            upperLeft.x, upperLeft.y, lowerRight.x + 1, lowerRight.y + 1
        )
    }
}

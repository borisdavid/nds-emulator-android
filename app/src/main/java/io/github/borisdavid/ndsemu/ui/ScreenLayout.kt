/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.graphics.RectF

/**
 * Where the two DS screens go on the phone's screen. Shared by the view that
 * draws the picture and the view that handles touches, so they always agree.
 */
class ScreenLayout(val width: Int, val height: Int) {
    val portrait = height >= width
    val top = RectF()
    val bottom = RectF()

    init {
        if (portrait) {
            // Screens stacked at the top, controls in the space below.
            val scale = minOf(width / 256f, height * 0.62f / 384f)
            val w = 256 * scale
            val h = 192 * scale
            val left = (width - w) / 2
            top.set(left, 0f, left + w, h)
            bottom.set(left, h, left + w, 2 * h)
        } else {
            // Screens stacked in the middle, controls on both sides.
            val scale = minOf(height / 384f, width * 0.5f / 256f)
            val w = 256 * scale
            val h = 192 * scale
            val left = (width - w) / 2
            val y = (height - 2 * h) / 2
            top.set(left, y, left + w, y + h)
            bottom.set(left, y + h, left + w, y + 2 * h)
        }
    }

    /** Converts a point on the phone's screen to DS touchscreen pixels, or null. */
    fun toTouchscreen(x: Float, y: Float): Pair<Int, Int>? {
        if (!bottom.contains(x, y)) return null
        val tx = ((x - bottom.left) / bottom.width() * 256).toInt().coerceIn(0, 255)
        val ty = ((y - bottom.top) / bottom.height() * 192).toInt().coerceIn(0, 191)
        return tx to ty
    }
}

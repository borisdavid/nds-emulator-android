/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.graphics.RectF

/** How the two DS screens are arranged. */
enum class LayoutMode(val id: Int, val label: String) {
    STACKED(0, "L'un au-dessus de l'autre"),
    SIDE_BY_SIDE(1, "Côte à côte"),
    LARGE_SMALL(2, "Un grand, un petit"),
    SINGLE(3, "Un seul écran");

    companion object {
        fun fromId(id: Int) = entries.firstOrNull { it.id == id } ?: STACKED
    }
}

/**
 * Where the two DS screens go on the phone's screen. Shared by the view that
 * draws the picture and the view that handles touches, so they always agree.
 *
 * [swap] exchanges the roles of the screens: in STACKED and SIDE_BY_SIDE the
 * touch screen comes first; in LARGE_SMALL and SINGLE the touch screen is the
 * big (or only) one. Without it, the top screen is the big (or only) one.
 *
 * An empty rectangle means that screen is not shown.
 */
class ScreenLayout(
    val width: Int,
    val height: Int,
    val mode: LayoutMode = LayoutMode.STACKED,
    val swap: Boolean = false,
    /** Screens and buttons moved by the user (layout editor). */
    val custom: CustomLayout = CustomLayout(),
) {
    val portrait = height >= width
    val top = RectF()
    val bottom = RectF()
    /** Smallest rectangle holding both screens. */
    val screens = RectF()

    /** Where the screens would be if the user had not moved them. */
    val defaultTop = RectF()
    val defaultBottom = RectF()
    /** Same as [screens] for the default places; the default controls go around it. */
    val defaultScreens = RectF()

    /**
     * Names under which the moved screens are kept: one per mode and swap,
     * so each arrangement remembers its own places.
     */
    val topId = "screen_${mode.id}_${if (swap) 1 else 0}_top"
    val bottomId = "screen_${mode.id}_${if (swap) 1 else 0}_bottom"

    init {
        val w = width.toFloat()
        val h = height.toFloat()
        // In portrait, the screens keep the top of the phone and the controls
        // get the rest.
        val maxH = if (portrait) h * 0.62f else h
        val first = if (swap) bottom else top
        val second = if (swap) top else bottom

        when (mode) {
            LayoutMode.STACKED -> {
                val s = minOf(w / 256f, maxH / 384f, if (portrait) Float.MAX_VALUE else w * 0.5f / 256f)
                val sw = 256 * s
                val sh = 192 * s
                val left = (w - sw) / 2
                val y = if (portrait) 0f else (h - 2 * sh) / 2
                first.set(left, y, left + sw, y + sh)
                second.set(left, y + sh, left + sw, y + 2 * sh)
            }
            LayoutMode.SIDE_BY_SIDE -> {
                val s = minOf(w / 512f, maxH / 192f)
                val sw = 256 * s
                val sh = 192 * s
                val left = (w - 2 * sw) / 2
                val y = if (portrait) 0f else (h - sh) / 2
                first.set(left, y, left + sw, y + sh)
                second.set(left + sw, y, left + 2 * sw, y + sh)
            }
            LayoutMode.LARGE_SMALL -> {
                // The big screen gets 3/4 of the room, the small one 1/4.
                val big = if (swap) bottom else top
                val small = if (swap) top else bottom
                if (portrait) {
                    val s = minOf(w / 256f, maxH / (192f * 1.5f))
                    val bw = 256 * s
                    val bh = 192 * s
                    val left = (w - bw) / 2
                    big.set(left, 0f, left + bw, bh)
                    val smw = bw / 2
                    val sl = (w - smw) / 2
                    small.set(sl, bh, sl + smw, bh + bh / 2)
                } else {
                    val s = minOf(h / 192f, w / (256f * 1.25f))
                    val bw = 256 * s
                    val bh = 192 * s
                    val total = bw * 1.25f
                    val left = (w - total) / 2
                    val y = (h - bh) / 2
                    big.set(left, y, left + bw, y + bh)
                    small.set(left + bw, y, left + bw + bw / 4, y + bh / 4)
                }
            }
            LayoutMode.SINGLE -> {
                val shown = if (swap) bottom else top
                val s = minOf(w / 256f, maxH / 192f)
                val sw = 256 * s
                val sh = 192 * s
                val left = (w - sw) / 2
                val y = if (portrait) 0f else (h - sh) / 2
                shown.set(left, y, left + sw, y + sh)
            }
        }

        defaultTop.set(top)
        defaultBottom.set(bottom)
        union(defaultScreens, defaultTop, defaultBottom)
        custom.place(topId, defaultTop, width, height, top)
        custom.place(bottomId, defaultBottom, width, height, bottom)
        union(screens, top, bottom)
    }

    private fun union(out: RectF, a: RectF, b: RectF) {
        out.set(a)
        if (out.isEmpty) out.set(b) else if (!b.isEmpty) out.union(b)
    }

    val touchScreenVisible: Boolean get() = !bottom.isEmpty

    /** Converts a point on the phone's screen to DS touchscreen pixels, or null. */
    fun toTouchscreen(x: Float, y: Float): Pair<Int, Int>? {
        if (!touchScreenVisible || !bottom.contains(x, y)) return null
        return clampToTouchscreen(x, y)
    }

    /** Same, but points outside the screen stick to its nearest edge. */
    fun clampToTouchscreen(x: Float, y: Float): Pair<Int, Int> {
        val tx = ((x - bottom.left) / bottom.width() * 256).toInt().coerceIn(0, 255)
        val ty = ((y - bottom.top) / bottom.height() * 192).toInt().coerceIn(0, 191)
        return tx to ty
    }
}

/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.graphics.RectF
import org.json.JSONObject

/**
 * Where the user moved an element (a button or a screen), and how big it is.
 * [x] and [y] are the centre, as a fraction of the phone's width and height,
 * so a layout still fits after a small change of screen size. [scale]
 * multiplies the element's default size.
 */
data class Placement(val x: Float, val y: Float, val scale: Float)

/**
 * The elements moved by the user for one orientation (portrait or landscape).
 * Elements not in the map keep their default place.
 */
class CustomLayout(private val map: MutableMap<String, Placement> = mutableMapOf()) {

    companion object {
        const val MIN_SCALE = 0.4f
        const val MAX_SCALE = 3f

        fun decode(raw: String?): CustomLayout {
            if (raw.isNullOrBlank()) return CustomLayout()
            return try {
                val o = JSONObject(raw)
                val map = mutableMapOf<String, Placement>()
                for (key in o.keys()) {
                    val p = o.getJSONObject(key)
                    map[key] = Placement(
                        p.getDouble("x").toFloat(),
                        p.getDouble("y").toFloat(),
                        p.optDouble("s", 1.0).toFloat(),
                    )
                }
                CustomLayout(map)
            } catch (_: Exception) {
                CustomLayout()
            }
        }
    }

    operator fun get(id: String): Placement? = map[id]

    operator fun set(id: String, value: Placement) {
        map[id] = Placement(
            value.x.coerceIn(0f, 1f),
            value.y.coerceIn(0f, 1f),
            value.scale.coerceIn(MIN_SCALE, MAX_SCALE),
        )
    }

    fun remove(id: String) {
        map.remove(id)
    }

    val isEmpty: Boolean get() = map.isEmpty()

    fun copy() = CustomLayout(map.toMutableMap())

    fun encode(): String {
        val o = JSONObject()
        for ((k, p) in map) {
            o.put(k, JSONObject().put("x", p.x.toDouble()).put("y", p.y.toDouble()).put("s", p.scale.toDouble()))
        }
        return o.toString()
    }

    /**
     * Puts in [out] the element whose default rectangle is [base], moved and
     * resized as the user asked, on a [width] × [height] view.
     */
    fun place(id: String, base: RectF, width: Int, height: Int, out: RectF) {
        val p = map[id]
        if (p == null || base.isEmpty) {
            out.set(base)
            return
        }
        val hw = base.width() * p.scale / 2
        val hh = base.height() * p.scale / 2
        val cx = p.x * width
        val cy = p.y * height
        out.set(cx - hw, cy - hh, cx + hw, cy + hh)
    }
}

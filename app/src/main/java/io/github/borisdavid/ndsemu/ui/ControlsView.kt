/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import io.github.borisdavid.ndsemu.input.DsKey
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Transparent overlay with the on-screen buttons. It also turns touches on
 * the bottom DS screen into stylus input. Handles several fingers at once.
 */
@SuppressLint("ViewConstructor")
class ControlsView(
    context: Context,
    private val onKeys: (Int) -> Unit,
    private val onTouch: (Int, Int) -> Unit,
    private val onRelease: () -> Unit,
    private val onMenu: () -> Unit,
) : View(context) {

    private class Button(val key: DsKey?, val label: String, val round: Boolean) {
        val rect = RectF()
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val buttons = listOf(
        Button(DsKey.A, "A", true), Button(DsKey.B, "B", true),
        Button(DsKey.X, "X", true), Button(DsKey.Y, "Y", true),
        Button(DsKey.L, "L", false), Button(DsKey.R, "R", false),
        Button(DsKey.START, "START", false), Button(DsKey.SELECT, "SELECT", false),
    )
    private val menuButton = Button(null, "☰", false)
    private val dpad = RectF()

    private var layout: ScreenLayout? = null
    private var currentKeys = 0
    private var stylusPointer = -1

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 255, 255, 255) }
    private val pressedFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 255, 255, 255) }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255)
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    fun setScreenLayout(value: ScreenLayout) {
        layout = value
        placeControls(value)
        invalidate()
    }

    private fun button(key: DsKey) = buttons.first { it.key == key }

    private fun placeControls(l: ScreenLayout) {
        val w = l.width.toFloat()
        val h = l.height.toFloat()
        val r = dp(30f)            // face button radius
        val pad = dp(58f)          // half size of the D-pad
        val gap = dp(12f)

        // Vertical band where the main controls are centered.
        val centerY: Float
        val leftX: Float
        val rightX: Float
        val shoulderTop: Float
        if (l.portrait) {
            val areaTop = l.bottom.bottom
            centerY = areaTop + (h - areaTop) * 0.45f
            leftX = gap + pad + dp(8f)
            rightX = w - gap - pad - dp(8f)
            shoulderTop = areaTop + gap
        } else {
            centerY = h * 0.55f
            leftX = l.top.left / 2
            rightX = (l.top.right + w) / 2
            shoulderTop = gap
        }

        dpad.set(leftX - pad, centerY - pad, leftX + pad, centerY + pad)

        val off = r * 1.25f
        button(DsKey.A).rect.set(rightX + off - r, centerY - r, rightX + off + r, centerY + r)
        button(DsKey.Y).rect.set(rightX - off - r, centerY - r, rightX - off + r, centerY + r)
        button(DsKey.X).rect.set(rightX - r, centerY - off - r, rightX + r, centerY - off + r)
        button(DsKey.B).rect.set(rightX - r, centerY + off - r, rightX + r, centerY + off + r)

        val sw = dp(84f)
        val sh = dp(38f)
        if (l.portrait) {
            button(DsKey.L).rect.set(gap, shoulderTop, gap + sw, shoulderTop + sh)
            button(DsKey.R).rect.set(w - gap - sw, shoulderTop, w - gap, shoulderTop + sh)
            val y = h - gap - sh
            button(DsKey.SELECT).rect.set(w / 2 - gap / 2 - sw, y, w / 2 - gap / 2, y + sh)
            button(DsKey.START).rect.set(w / 2 + gap / 2, y, w / 2 + gap / 2 + sw, y + sh)
            menuButton.rect.set(w / 2 - sh / 2, shoulderTop, w / 2 + sh / 2, shoulderTop + sh)
        } else {
            button(DsKey.L).rect.set(leftX - sw / 2, shoulderTop, leftX + sw / 2, shoulderTop + sh)
            button(DsKey.R).rect.set(rightX - sw / 2, shoulderTop, rightX + sw / 2, shoulderTop + sh)
            val y = h - gap - sh
            button(DsKey.SELECT).rect.set(leftX - sw / 2, y, leftX + sw / 2, y + sh)
            button(DsKey.START).rect.set(rightX - sw / 2, y, rightX + sw / 2, y + sh)
            menuButton.rect.set(rightX - sh / 2, shoulderTop + sh + gap, rightX + sh / 2, shoulderTop + 2 * sh + gap)
        }
        text.textSize = dp(16f)
    }

    override fun onDraw(canvas: Canvas) {
        if (layout == null) return

        // D-pad: a cross, with the pressed arms highlighted.
        val cx = dpad.centerX()
        val cy = dpad.centerY()
        val arm = dpad.width() / 3
        val half = arm / 2
        fun armPaint(key: DsKey) = if (currentKeys and key.mask != 0) pressedFill else fill
        canvas.drawRoundRect(cx - half, dpad.top, cx + half, cy - half, dp(6f), dp(6f), armPaint(DsKey.UP))
        canvas.drawRoundRect(cx - half, cy + half, cx + half, dpad.bottom, dp(6f), dp(6f), armPaint(DsKey.DOWN))
        canvas.drawRoundRect(dpad.left, cy - half, cx - half, cy + half, dp(6f), dp(6f), armPaint(DsKey.LEFT))
        canvas.drawRoundRect(cx + half, cy - half, dpad.right, cy + half, dp(6f), dp(6f), armPaint(DsKey.RIGHT))
        canvas.drawRect(cx - half, cy - half, cx + half, cy + half, fill)

        for (b in buttons + menuButton) {
            val pressed = b.key != null && currentKeys and b.key.mask != 0
            val p = if (pressed) pressedFill else fill
            if (b.round) {
                canvas.drawOval(b.rect, p)
            } else {
                canvas.drawRoundRect(b.rect, dp(12f), dp(12f), p)
            }
            val label = b.label
            text.textSize = if (label.length > 2) dp(12f) else dp(18f)
            canvas.drawText(label, b.rect.centerX(), b.rect.centerY() - (text.ascent() + text.descent()) / 2, text)
        }
    }

    private fun keysAt(x: Float, y: Float): Int {
        // Generous hit areas: a finger is less precise than a cursor.
        val slop = dp(10f)
        var mask = 0
        for (b in buttons) {
            val k = b.key ?: continue
            if (x >= b.rect.left - slop && x <= b.rect.right + slop &&
                y >= b.rect.top - slop && y <= b.rect.bottom + slop
            ) {
                mask = mask or k.mask
            }
        }
        if (mask != 0) return mask

        val grow = dp(24f)
        if (x >= dpad.left - grow && x <= dpad.right + grow && y >= dpad.top - grow && y <= dpad.bottom + grow) {
            val dx = x - dpad.centerX()
            val dy = y - dpad.centerY()
            val dead = dpad.width() / 8
            if (hypot(dx, dy) < dead) return 0
            // 8 directions: a diagonal when both axes are clearly pushed.
            val ax = abs(dx)
            val ay = abs(dy)
            if (ax > ay * 0.4f) mask = mask or (if (dx > 0) DsKey.RIGHT.mask else DsKey.LEFT.mask)
            if (ay > ax * 0.4f) mask = mask or (if (dy > 0) DsKey.DOWN.mask else DsKey.UP.mask)
        }
        return mask
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val l = layout ?: return false
        val action = event.actionMasked
        val actionIndex = event.actionIndex

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val x = event.getX(actionIndex)
            val y = event.getY(actionIndex)
            if (menuButton.rect.contains(x, y)) {
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onMenu()
                return true
            }
            if (stylusPointer == -1 && keysAt(x, y) == 0 && l.toTouchscreen(x, y) != null) {
                stylusPointer = event.getPointerId(actionIndex)
            }
        }

        // Recompute the full state from every finger still on the screen.
        var keys = 0
        var stylusActive = false
        for (i in 0 until event.pointerCount) {
            val ended = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP ||
                action == MotionEvent.ACTION_CANCEL) && i == actionIndex
            if (ended || action == MotionEvent.ACTION_CANCEL) continue
            val x = event.getX(i)
            val y = event.getY(i)
            if (event.getPointerId(i) == stylusPointer) {
                // The stylus stays down even if the finger slides off the screen edge.
                val b = l.bottom
                val tx = ((x - b.left) / b.width() * 256).toInt().coerceIn(0, 255)
                val ty = ((y - b.top) / b.height() * 192).toInt().coerceIn(0, 191)
                onTouch(tx, ty)
                stylusActive = true
            } else {
                keys = keys or keysAt(x, y)
            }
        }
        if (!stylusActive && stylusPointer != -1) {
            stylusPointer = -1
            onRelease()
        }

        if (keys != currentKeys) {
            if (keys and currentKeys.inv() != 0) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            currentKeys = keys
            onKeys(keys)
            invalidate()
        }
        return true
    }
}

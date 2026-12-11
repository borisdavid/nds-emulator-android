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
    private val onFastForward: () -> Unit,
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
    private val fastForwardButton = Button(null, "»", false)
    private val dpad = RectF()

    private var layout: ScreenLayout? = null
    private var currentKeys = 0
    private var stylusPointer = -1

    /** Button size, 1.0 = default. */
    var sizeScale = 1f
        set(value) {
            field = value
            layout?.let(::placeControls)
            invalidate()
        }

    /** Button opacity, 0..100. */
    var opacity = 60
        set(value) {
            field = value
            updatePaints()
            invalidate()
        }

    var haptics = true

    /** When false only the menu and fast-forward buttons are drawn (gamepad play). */
    var controlsVisible = true
        set(value) {
            if (field == value) return
            field = value
            if (!value && currentKeys != 0) {
                currentKeys = 0
                onKeys(0)
            }
            invalidate()
        }

    var fastForwardOn = false
        set(value) {
            field = value
            invalidate()
        }

    /** Text drawn in a corner, e.g. the frame rate. Null = nothing. */
    var statusText: String? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pressedFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val statusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 255, 255, 80)
        textSize = dp(13f)
        setShadowLayer(dp(2f), 0f, 0f, Color.BLACK)
    }

    init {
        updatePaints()
    }

    private fun updatePaints() {
        val o = opacity.coerceIn(0, 100) / 100f
        fill.color = Color.argb((120 * o).toInt(), 255, 255, 255)
        pressedFill.color = Color.argb((60 + 160 * o).toInt().coerceAtMost(255), 255, 255, 255)
        text.color = Color.argb((60 + 195 * o).toInt().coerceAtMost(255), 255, 255, 255)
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
        val k = sizeScale
        val r = dp(30f) * k          // face button radius
        val pad = dp(58f) * k        // half size of the D-pad
        val gap = dp(12f)
        val sw = dp(84f) * k
        val sh = dp(38f) * k
        val small = dp(40f)          // menu and fast-forward buttons

        val centerY: Float
        val leftX: Float
        val rightX: Float
        val shoulderTop: Float
        if (l.portrait) {
            // Controls in the space under the screens. If that space is too
            // small, they slide up over the screens rather than off the phone.
            val areaTop = l.screens.bottom
            shoulderTop = minOf(areaTop + gap, h - 3 * gap - 2 * sh - 2 * pad)
            centerY = minOf(
                maxOf(areaTop + (h - areaTop) * 0.45f, shoulderTop + sh + gap + pad),
                h - 2 * gap - sh - pad - r * 0.3f,
            )
            leftX = gap + pad + dp(8f)
            rightX = w - gap - pad - dp(8f)
        } else {
            // Controls on both sides of the screens, but always fully on the phone.
            centerY = h * 0.55f
            leftX = maxOf(l.screens.left / 2, gap + pad)
            rightX = minOf((l.screens.right + w) / 2, w - gap - pad)
            shoulderTop = gap
        }

        dpad.set(leftX - pad, centerY - pad, leftX + pad, centerY + pad)

        val off = r * 1.25f
        button(DsKey.A).rect.set(rightX + off - r, centerY - r, rightX + off + r, centerY + r)
        button(DsKey.Y).rect.set(rightX - off - r, centerY - r, rightX - off + r, centerY + r)
        button(DsKey.X).rect.set(rightX - r, centerY - off - r, rightX + r, centerY - off + r)
        button(DsKey.B).rect.set(rightX - r, centerY + off - r, rightX + r, centerY + off + r)

        if (l.portrait) {
            button(DsKey.L).rect.set(gap, shoulderTop, gap + sw, shoulderTop + sh)
            button(DsKey.R).rect.set(w - gap - sw, shoulderTop, w - gap, shoulderTop + sh)
            val y = h - gap - sh
            button(DsKey.SELECT).rect.set(w / 2 - gap / 2 - sw, y, w / 2 - gap / 2, y + sh)
            button(DsKey.START).rect.set(w / 2 + gap / 2, y, w / 2 + gap / 2 + sw, y + sh)
            val my = shoulderTop + (sh - small) / 2
            menuButton.rect.set(w / 2 - gap / 2 - small, my, w / 2 - gap / 2, my + small)
            fastForwardButton.rect.set(w / 2 + gap / 2, my, w / 2 + gap / 2 + small, my + small)
        } else {
            button(DsKey.L).rect.set(leftX - sw / 2, shoulderTop, leftX + sw / 2, shoulderTop + sh)
            button(DsKey.R).rect.set(rightX - sw / 2, shoulderTop, rightX + sw / 2, shoulderTop + sh)
            val y = h - gap - sh
            button(DsKey.SELECT).rect.set(leftX - sw / 2, y, leftX + sw / 2, y + sh)
            button(DsKey.START).rect.set(rightX - sw / 2, y, rightX + sw / 2, y + sh)
            val my = shoulderTop + sh + gap
            menuButton.rect.set(rightX - gap / 2 - small, my, rightX - gap / 2, my + small)
            fastForwardButton.rect.set(rightX + gap / 2, my, rightX + gap / 2 + small, my + small)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return

        if (controlsVisible) {
            // D-pad: a cross, with the pressed arms highlighted.
            val cx = dpad.centerX()
            val cy = dpad.centerY()
            val arm = dpad.width() / 3
            val half = arm / 2
            val rr = dp(6f)
            fun armPaint(key: DsKey) = if (currentKeys and key.mask != 0) pressedFill else fill
            canvas.drawRoundRect(cx - half, dpad.top, cx + half, cy - half, rr, rr, armPaint(DsKey.UP))
            canvas.drawRoundRect(cx - half, cy + half, cx + half, dpad.bottom, rr, rr, armPaint(DsKey.DOWN))
            canvas.drawRoundRect(dpad.left, cy - half, cx - half, cy + half, rr, rr, armPaint(DsKey.LEFT))
            canvas.drawRoundRect(cx + half, cy - half, dpad.right, cy + half, rr, rr, armPaint(DsKey.RIGHT))
            canvas.drawRect(cx - half, cy - half, cx + half, cy + half, fill)

            for (b in buttons) {
                val pressed = b.key != null && currentKeys and b.key.mask != 0
                drawButton(canvas, b, if (pressed) pressedFill else fill)
            }
        }
        drawButton(canvas, menuButton, fill)
        drawButton(canvas, fastForwardButton, if (fastForwardOn) pressedFill else fill)

        statusText?.let {
            val x = if (l.portrait) dp(8f) else l.screens.left + dp(6f)
            canvas.drawText(it, x, l.screens.top + dp(18f), statusPaint)
        }
    }

    private fun drawButton(canvas: Canvas, b: Button, p: Paint) {
        if (b.round) canvas.drawOval(b.rect, p) else canvas.drawRoundRect(b.rect, dp(12f), dp(12f), p)
        val label = b.label
        text.textSize = (if (label.length > 2) dp(12f) else dp(18f)) * (if (b.key != null) sizeScale else 1f)
        canvas.drawText(label, b.rect.centerX(), b.rect.centerY() - (text.ascent() + text.descent()) / 2, text)
    }

    private fun keysAt(x: Float, y: Float): Int {
        if (!controlsVisible) return 0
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

    private fun haptic() {
        if (haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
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
                haptic()
                onMenu()
                return true
            }
            if (fastForwardButton.rect.contains(x, y)) {
                haptic()
                onFastForward()
                return true
            }
            val onTouchscreen = l.toTouchscreen(x, y) != null
            if (!controlsVisible && !onTouchscreen) {
                // Touching outside the screens brings the buttons back.
                controlsVisible = true
            }
            if (stylusPointer == -1 && keysAt(x, y) == 0 && onTouchscreen) {
                stylusPointer = event.getPointerId(actionIndex)
            }
        }

        // Recompute the full state from every finger still on the screen.
        var keys = 0
        var stylusActive = false
        for (i in 0 until event.pointerCount) {
            val ended = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) &&
                i == actionIndex
            if (ended || action == MotionEvent.ACTION_CANCEL) continue
            val x = event.getX(i)
            val y = event.getY(i)
            if (event.getPointerId(i) == stylusPointer) {
                // The stylus stays down even if the finger slides off the screen edge.
                val (tx, ty) = l.clampToTouchscreen(x, y)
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
            if (keys and currentKeys.inv() != 0) haptic()
            currentKeys = keys
            onKeys(keys)
            invalidate()
        }
        return true
    }
}

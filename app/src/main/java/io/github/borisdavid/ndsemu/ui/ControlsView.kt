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
import android.view.ViewConfiguration
import io.github.borisdavid.ndsemu.input.DsKey
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Transparent overlay with the on-screen buttons. It also turns touches on
 * the bottom DS screen into stylus input. Handles several fingers at once.
 *
 * In [editing] mode nothing reaches the game: each button and each screen can
 * be dragged with a finger, and resized with two fingers (pinch) or
 * [resizeSelected]. [onLayoutEdited] is called after each change.
 */
@SuppressLint("ViewConstructor")
class ControlsView(
    context: Context,
    private val onKeys: (Int) -> Unit,
    private val onTouch: (Int, Int) -> Unit,
    private val onRelease: () -> Unit,
    private val onMenu: () -> Unit,
    private val onFastForward: () -> Unit,
    private val onQuickSave: () -> Unit,
    private val onQuickLoad: () -> Unit,
    /** Long press on the quick load button. */
    private val onQuickLoadChoice: () -> Unit,
    private val onHiddenChanged: (Boolean) -> Unit,
    private val onLayoutEdited: () -> Unit,
) : View(context) {

    private enum class Kind { KEY, DPAD, MENU, FAST_FORWARD, HIDE, QUICK_SAVE, QUICK_LOAD, SCREEN }

    private class Element(
        val id: String,
        val kind: Kind,
        val label: String,
        val round: Boolean = false,
        val key: DsKey? = null,
    ) {
        /** Default place, before the user's changes. */
        val base = RectF()
        /** Where it is drawn and touched. */
        val rect = RectF()
        /** Part of the DS gamepad, hidden by the hide button. */
        val gamepad get() = kind == Kind.KEY || kind == Kind.DPAD
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val keyButtons = listOf(
        Element("a", Kind.KEY, "A", true, DsKey.A), Element("b", Kind.KEY, "B", true, DsKey.B),
        Element("x", Kind.KEY, "X", true, DsKey.X), Element("y", Kind.KEY, "Y", true, DsKey.Y),
        Element("l", Kind.KEY, "L", key = DsKey.L), Element("r", Kind.KEY, "R", key = DsKey.R),
        Element("start", Kind.KEY, "START", key = DsKey.START),
        Element("select", Kind.KEY, "SELECT", key = DsKey.SELECT),
    )
    private val dpad = Element("dpad", Kind.DPAD, "")
    private val menuButton = Element("menu", Kind.MENU, "☰")
    private val fastForwardButton = Element("ff", Kind.FAST_FORWARD, "»")
    private val hideButton = Element("hide", Kind.HIDE, "🎮")
    private val quickSaveButton = Element("qsave", Kind.QUICK_SAVE, "Sauv.")
    private val quickLoadButton = Element("qload", Kind.QUICK_LOAD, "Charg.")
    private val tools = listOf(menuButton, fastForwardButton, hideButton, quickSaveButton, quickLoadButton)
    private val allButtons = keyButtons + dpad + tools

    // The screens, only used while editing.
    private val topScreen = Element("", Kind.SCREEN, "Écran du haut")
    private val bottomScreen = Element("", Kind.SCREEN, "Écran tactile")

    private var layout: ScreenLayout? = null
    private var currentKeys = 0
    private var stylusPointer = -1

    // Quick load acts on release, so that a long press can do something else.
    private var quickLoadPointer = -1
    private val quickLoadLongPress = Runnable {
        quickLoadPointer = -1
        haptic()
        onQuickLoadChoice()
    }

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

    /** When false the gamepad buttons are hidden for now (a gamepad is in use). */
    var controlsVisible = true
        set(value) {
            if (field == value) return
            field = value
            releaseKeysIfHidden()
            invalidate()
        }

    /** The user hid the gamepad buttons (touch-only play), with the hide button. */
    var userHidden = false
        set(value) {
            if (field == value) return
            field = value
            releaseKeysIfHidden()
            invalidate()
        }

    private val gamepadShown get() = editing || (controlsVisible && !userHidden)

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

    // ---- Editing ----

    /** The layout being edited; changes go straight into it. */
    var editing = false
        private set
    private var edited: CustomLayout? = null
    private var selected: Element? = null
    private var dragPointer = -1
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragStartCx = 0f
    private var dragStartCy = 0f
    private var pinchStartDistance = 0f
    private var pinchStartScale = 1f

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
    private val editFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255) }
    private val editText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        color = Color.WHITE
    }
    private val screenFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 60, 120, 230) }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.argb(200, 255, 255, 255)
    }
    private val selectedOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        color = Color.rgb(255, 210, 0)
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

    private fun releaseKeysIfHidden() {
        if (!gamepadShown && currentKeys != 0) {
            currentKeys = 0
            onKeys(0)
        }
    }

    /** Forgets the fingers on the screen (the game went to the background). */
    fun releaseAll() {
        currentKeys = 0
        stylusPointer = -1
        cancelQuickLoad()
        invalidate()
    }

    fun setScreenLayout(value: ScreenLayout) {
        layout = value
        placeControls(value)
        invalidate()
    }

    /** Starts the layout editor on [layout]; the caller saves it or throws it away. */
    fun startEditing(layout: CustomLayout) {
        edited = layout
        editing = true
        selected = null
        dragPointer = -1
        cancelQuickLoad()
        if (currentKeys != 0) {
            currentKeys = 0
            onKeys(0)
        }
        if (stylusPointer != -1) {
            stylusPointer = -1
            onRelease()
        }
        invalidate()
    }

    fun stopEditing() {
        editing = false
        edited = null
        selected = null
        dragPointer = -1
        invalidate()
    }

    /** Makes the selected element bigger (factor > 1) or smaller. Returns false if nothing is selected. */
    fun resizeSelected(factor: Float): Boolean {
        val e = selected ?: return false
        setPlacement(e, centerOf(e).first, centerOf(e).second, scaleOf(e) * factor)
        return true
    }

    /** Puts the selected element back in its default place. Returns false if nothing is selected. */
    fun resetSelected(): Boolean {
        val e = selected ?: return false
        val c = edited ?: return false
        c.remove(idOf(e) ?: return false)
        onLayoutEdited()
        return true
    }

    private fun button(key: DsKey) = keyButtons.first { it.key == key }

    private fun placeControls(l: ScreenLayout) {
        val w = l.width.toFloat()
        val h = l.height.toFloat()
        val k = sizeScale
        val r = dp(30f) * k          // face button radius
        val pad = dp(58f) * k        // half size of the D-pad
        val gap = dp(12f)
        val sw = dp(84f) * k
        val sh = dp(38f) * k
        val small = dp(40f)          // menu, fast-forward and hide buttons
        val qw = dp(60f)             // quick save / load buttons
        val qh = dp(36f)
        // The default places follow the default screens, so that moving a
        // screen does not move the buttons too.
        val area = l.defaultScreens

        val centerY: Float
        val leftX: Float
        val rightX: Float
        val shoulderTop: Float
        if (l.portrait) {
            // Controls in the space under the screens. If that space is too
            // small, they slide up over the screens rather than off the phone.
            val areaTop = area.bottom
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
            leftX = maxOf(area.left / 2, gap + pad)
            rightX = minOf((area.right + w) / 2, w - gap - pad)
            shoulderTop = gap
        }

        dpad.base.set(leftX - pad, centerY - pad, leftX + pad, centerY + pad)

        val off = r * 1.25f
        button(DsKey.A).base.set(rightX + off - r, centerY - r, rightX + off + r, centerY + r)
        button(DsKey.Y).base.set(rightX - off - r, centerY - r, rightX - off + r, centerY + r)
        button(DsKey.X).base.set(rightX - r, centerY - off - r, rightX + r, centerY - off + r)
        button(DsKey.B).base.set(rightX - r, centerY + off - r, rightX + r, centerY + off + r)

        if (l.portrait) {
            button(DsKey.L).base.set(gap, shoulderTop, gap + sw, shoulderTop + sh)
            button(DsKey.R).base.set(w - gap - sw, shoulderTop, w - gap, shoulderTop + sh)
            val y = h - gap - sh
            button(DsKey.SELECT).base.set(w / 2 - gap / 2 - sw, y, w / 2 - gap / 2, y + sh)
            button(DsKey.START).base.set(w / 2 + gap / 2, y, w / 2 + gap / 2 + sw, y + sh)
            // Top row, between L and R: hide, menu, fast-forward.
            val my = shoulderTop + (sh - small) / 2
            menuButton.base.set(w / 2 - small / 2, my, w / 2 + small / 2, my + small)
            hideButton.base.set(w / 2 - small * 1.5f - gap, my, w / 2 - small / 2 - gap, my + small)
            fastForwardButton.base.set(w / 2 + small / 2 + gap, my, w / 2 + small * 1.5f + gap, my + small)
            // Quick save and load between the D-pad and the face buttons.
            val qx = (dpad.base.right + button(DsKey.Y).base.left) / 2
            quickSaveButton.base.set(qx - qw / 2, centerY - gap / 2 - qh, qx + qw / 2, centerY - gap / 2)
            quickLoadButton.base.set(qx - qw / 2, centerY + gap / 2, qx + qw / 2, centerY + gap / 2 + qh)
        } else {
            button(DsKey.L).base.set(leftX - sw / 2, shoulderTop, leftX + sw / 2, shoulderTop + sh)
            button(DsKey.R).base.set(rightX - sw / 2, shoulderTop, rightX + sw / 2, shoulderTop + sh)
            val y = h - gap - sh
            button(DsKey.SELECT).base.set(leftX - sw / 2, y, leftX + sw / 2, y + sh)
            button(DsKey.START).base.set(rightX - sw / 2, y, rightX + sw / 2, y + sh)
            // Right: hide, menu, fast-forward. Left: quick save and load.
            val my = shoulderTop + sh + gap
            menuButton.base.set(rightX - small / 2, my, rightX + small / 2, my + small)
            hideButton.base.set(rightX - small * 1.5f - gap, my, rightX - small / 2 - gap, my + small)
            fastForwardButton.base.set(rightX + small / 2 + gap, my, rightX + small * 1.5f + gap, my + small)
            val qy = my + (small - qh) / 2
            quickSaveButton.base.set(leftX - gap / 2 - qw, qy, leftX - gap / 2, qy + qh)
            quickLoadButton.base.set(leftX + gap / 2, qy, leftX + gap / 2 + qw, qy + qh)
        }

        for (e in allButtons) l.custom.place(e.id, e.base, l.width, l.height, e.rect)
        topScreen.base.set(l.defaultTop)
        topScreen.rect.set(l.top)
        bottomScreen.base.set(l.defaultBottom)
        bottomScreen.rect.set(l.bottom)
    }

    // ---- Drawing ----

    override fun onDraw(canvas: Canvas) {
        val l = layout ?: return
        if (editing) {
            drawEditor(canvas)
            return
        }

        if (gamepadShown) {
            drawDpad(canvas, fill, pressedFill)
            for (b in keyButtons) {
                val pressed = b.key != null && currentKeys and b.key.mask != 0
                drawButton(canvas, b, if (pressed) pressedFill else fill, text)
            }
        }
        drawButton(canvas, menuButton, fill, text)
        drawButton(canvas, fastForwardButton, if (fastForwardOn) pressedFill else fill, text)
        drawButton(canvas, hideButton, if (userHidden) pressedFill else fill, text)
        drawButton(canvas, quickSaveButton, fill, text)
        drawButton(canvas, quickLoadButton, fill, text)

        statusText?.let { drawStatus(canvas, it, l) }
    }

    /**
     * The status text, over the top of the screens: wrapped on several lines
     * to fit the width, and below the quick save / load buttons when they
     * stand in its way.
     */
    private fun drawStatus(canvas: Canvas, status: String, l: ScreenLayout) {
        val x = if (l.portrait) dp(8f) else l.defaultScreens.left + dp(6f)
        val right = (if (l.portrait) width.toFloat() else l.defaultScreens.right) - dp(6f)
        val lineHeight = statusPaint.fontSpacing
        var top = l.defaultScreens.top + dp(4f)
        val band = RectF(x, top, right, top + lineHeight * 2)
        for (b in listOf(quickSaveButton.rect, quickLoadButton.rect)) {
            if (!b.isEmpty && RectF.intersects(band, b)) top = maxOf(top, b.bottom + dp(4f))
        }
        val lines = mutableListOf<String>()
        var line = ""
        for (part in status.split("  ")) {
            val candidate = if (line.isEmpty()) part else "$line  $part"
            if (line.isNotEmpty() && statusPaint.measureText(candidate) > right - x) {
                lines += line
                line = part
            } else {
                line = candidate
            }
        }
        if (line.isNotEmpty()) lines += line
        lines.forEachIndexed { i, text ->
            canvas.drawText(text, x, top + lineHeight * (i + 1) - statusPaint.descent(), statusPaint)
        }
    }

    private fun drawEditor(canvas: Canvas) {
        // A dark backdrop: the game picture does not follow the screens while editing.
        canvas.drawColor(Color.argb(235, 15, 15, 20))
        for (s in listOf(topScreen, bottomScreen)) {
            if (s.rect.isEmpty) continue
            canvas.drawRect(s.rect, screenFill)
            canvas.drawRect(s.rect, if (s === selected) selectedOutline else outline)
            editText.textSize = dp(15f)
            canvas.drawText(s.label, s.rect.centerX(), s.rect.centerY() - (editText.ascent() + editText.descent()) / 2, editText)
        }
        drawDpad(canvas, editFill, editFill)
        if (selected === dpad) canvas.drawRect(dpad.rect, selectedOutline)
        for (b in keyButtons + tools) {
            drawButton(canvas, b, editFill, editText)
            if (b === selected) {
                if (b.round) canvas.drawOval(b.rect, selectedOutline)
                else canvas.drawRoundRect(b.rect, dp(12f), dp(12f), selectedOutline)
            }
        }
    }

    private fun drawDpad(canvas: Canvas, normal: Paint, pressed: Paint) {
        // A cross, with the pressed arms highlighted.
        val d = dpad.rect
        val cx = d.centerX()
        val cy = d.centerY()
        val arm = d.width() / 3
        val half = arm / 2
        val armH = d.height() / 3 / 2
        val rr = dp(6f)
        fun armPaint(key: DsKey) = if (currentKeys and key.mask != 0) pressed else normal
        canvas.drawRoundRect(cx - half, d.top, cx + half, cy - armH, rr, rr, armPaint(DsKey.UP))
        canvas.drawRoundRect(cx - half, cy + armH, cx + half, d.bottom, rr, rr, armPaint(DsKey.DOWN))
        canvas.drawRoundRect(d.left, cy - armH, cx - half, cy + armH, rr, rr, armPaint(DsKey.LEFT))
        canvas.drawRoundRect(cx + half, cy - armH, d.right, cy + armH, rr, rr, armPaint(DsKey.RIGHT))
        canvas.drawRect(cx - half, cy - armH, cx + half, cy + armH, normal)
    }

    private fun drawButton(canvas: Canvas, b: Element, p: Paint, t: Paint) {
        if (b.round) canvas.drawOval(b.rect, p) else canvas.drawRoundRect(b.rect, dp(12f), dp(12f), p)
        val label = b.label
        // The label follows the button's size, so it still fits once resized.
        val k = if (b.base.height() > 0) b.rect.height() / b.base.height() else 1f
        val base = when {
            label.length > 4 -> 11f
            label.length > 2 -> 12f
            else -> 18f
        }
        t.textSize = dp(base) * k * (if (b.key != null) sizeScale else 1f)
        canvas.drawText(label, b.rect.centerX(), b.rect.centerY() - (t.ascent() + t.descent()) / 2, t)
    }

    // ---- Touch ----

    private fun keysAt(x: Float, y: Float): Int {
        if (!gamepadShown) return 0
        // Generous hit areas: a finger is less precise than a cursor.
        val slop = dp(10f)
        var mask = 0
        for (b in keyButtons) {
            val k = b.key ?: continue
            if (x >= b.rect.left - slop && x <= b.rect.right + slop &&
                y >= b.rect.top - slop && y <= b.rect.bottom + slop
            ) {
                mask = mask or k.mask
            }
        }
        if (mask != 0) return mask

        val d = dpad.rect
        val grow = dp(24f)
        if (x >= d.left - grow && x <= d.right + grow && y >= d.top - grow && y <= d.bottom + grow) {
            val dx = (x - d.centerX()) / d.width()
            val dy = (y - d.centerY()) / d.height()
            if (hypot(dx, dy) < 1f / 8) return 0
            // 8 directions: a diagonal when both axes are clearly pushed.
            val ax = abs(dx)
            val ay = abs(dy)
            if (ax > ay * 0.4f) mask = mask or (if (dx > 0) DsKey.RIGHT.mask else DsKey.LEFT.mask)
            if (ay > ax * 0.4f) mask = mask or (if (dy > 0) DsKey.DOWN.mask else DsKey.UP.mask)
        }
        return mask
    }

    private fun cancelQuickLoad() {
        quickLoadPointer = -1
        removeCallbacks(quickLoadLongPress)
    }

    private fun haptic() {
        if (haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val l = layout ?: return false
        if (editing) return onEditTouch(event, l)
        val action = event.actionMasked
        val actionIndex = event.actionIndex

        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            val x = event.getX(actionIndex)
            val y = event.getY(actionIndex)
            val tool = tools.firstOrNull { it.rect.contains(x, y) }
            if (tool != null) {
                haptic()
                when (tool.kind) {
                    Kind.MENU -> onMenu()
                    Kind.FAST_FORWARD -> onFastForward()
                    Kind.QUICK_SAVE -> onQuickSave()
                    Kind.QUICK_LOAD -> {
                        cancelQuickLoad()
                        quickLoadPointer = event.getPointerId(actionIndex)
                        postDelayed(quickLoadLongPress, ViewConfiguration.getLongPressTimeout().toLong())
                    }
                    Kind.HIDE -> {
                        userHidden = !userHidden
                        if (!userHidden) controlsVisible = true
                        onHiddenChanged(userHidden)
                    }
                    else -> {}
                }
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

        if (action == MotionEvent.ACTION_CANCEL) {
            cancelQuickLoad()
        } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) &&
            quickLoadPointer != -1 && event.getPointerId(actionIndex) == quickLoadPointer
        ) {
            cancelQuickLoad()
            onQuickLoad()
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

    private fun idOf(e: Element): String? {
        val l = layout ?: return null
        return when (e) {
            topScreen -> l.topId
            bottomScreen -> l.bottomId
            else -> e.id
        }
    }

    private fun centerOf(e: Element) = e.rect.centerX() to e.rect.centerY()

    private fun scaleOf(e: Element) = if (e.base.width() > 0) e.rect.width() / e.base.width() else 1f

    private fun setPlacement(e: Element, cx: Float, cy: Float, scale: Float) {
        val l = layout ?: return
        val c = edited ?: return
        val id = idOf(e) ?: return
        c[id] = Placement(cx / l.width, cy / l.height, scale)
        onLayoutEdited()
    }

    /** Buttons first (they are drawn on top), then the screens. */
    private fun elementAt(x: Float, y: Float): Element? {
        val slop = dp(6f)
        (tools + keyButtons + dpad).lastOrNull {
            x >= it.rect.left - slop && x <= it.rect.right + slop && y >= it.rect.top - slop && y <= it.rect.bottom + slop
        }?.let { return it }
        return listOf(bottomScreen, topScreen).firstOrNull { !it.rect.isEmpty && it.rect.contains(x, y) }
    }

    private fun onEditTouch(event: MotionEvent, l: ScreenLayout): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val e = elementAt(event.x, event.y)
                selected = e
                if (e != null) {
                    haptic()
                    dragPointer = event.getPointerId(0)
                    dragStartX = event.x
                    dragStartY = event.y
                    dragStartCx = e.rect.centerX()
                    dragStartCy = e.rect.centerY()
                    pinchStartDistance = 0f
                } else {
                    dragPointer = -1
                }
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> startPinch(event)
            MotionEvent.ACTION_MOVE -> {
                val e = selected ?: return true
                val i = event.findPointerIndex(dragPointer)
                if (i < 0) return true
                val cx = (dragStartCx + event.getX(i) - dragStartX).coerceIn(0f, l.width.toFloat())
                val cy = (dragStartCy + event.getY(i) - dragStartY).coerceIn(0f, l.height.toFloat())
                var scale = scaleOf(e)
                if (event.pointerCount >= 2 && pinchStartDistance > 0f) {
                    scale = pinchStartScale * pointerDistance(event) / pinchStartDistance
                }
                setPlacement(e, cx, cy, scale)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                pinchStartDistance = 0f
                if (id == dragPointer) {
                    // Carry on dragging with the finger still down.
                    val other = (0 until event.pointerCount).firstOrNull { it != event.actionIndex }
                    val e = selected
                    if (other != null && e != null) {
                        dragPointer = event.getPointerId(other)
                        dragStartX = event.getX(other)
                        dragStartY = event.getY(other)
                        dragStartCx = e.rect.centerX()
                        dragStartCy = e.rect.centerY()
                    } else {
                        dragPointer = -1
                    }
                }
                if (event.pointerCount > 2) startPinch(event, skip = event.actionIndex)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragPointer = -1
                pinchStartDistance = 0f
            }
        }
        return true
    }

    private fun startPinch(event: MotionEvent, skip: Int = -1) {
        val e = selected ?: return
        if (event.pointerCount - (if (skip >= 0) 1 else 0) < 2) return
        pinchStartDistance = pointerDistance(event, skip)
        pinchStartScale = scaleOf(e)
    }

    private fun pointerDistance(event: MotionEvent, skip: Int = -1): Float {
        val idx = (0 until event.pointerCount).filter { it != skip }.take(2)
        if (idx.size < 2) return 0f
        return hypot(event.getX(idx[0]) - event.getX(idx[1]), event.getY(idx[0]) - event.getY(idx[1]))
            .coerceAtLeast(1f)
    }
}

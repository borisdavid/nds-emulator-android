/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.SurfaceHolder
import android.view.SurfaceView

/** Draws the two DS screens. [drawFrame] is called from the emulation thread. */
class ScreenView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {

    @Volatile private var layout: ScreenLayout? = null
    @Volatile private var surfaceReady = false

    private val bitmap = Bitmap.createBitmap(256, 384, Bitmap.Config.ARGB_8888)
    private val srcTop = Rect(0, 0, 256, 192)
    private val srcBottom = Rect(0, 192, 256, 384)
    // Sharp pixels by default: no bilinear filtering when scaling up.
    private val paint = Paint().apply { isFilterBitmap = false }

    /** Smooth (bilinear) scaling instead of sharp pixels. */
    var smooth: Boolean
        get() = paint.isFilterBitmap
        set(value) { paint.isFilterBitmap = value }

    init {
        holder.addCallback(this)
    }

    fun setScreenLayout(value: ScreenLayout) {
        layout = value
    }

    fun drawFrame(pixels: IntArray) {
        val l = layout ?: return
        if (!surfaceReady) return
        bitmap.setPixels(pixels, 0, 256, 0, 0, 256, 384)
        val canvas = try {
            holder.lockHardwareCanvas()
        } catch (e: Exception) {
            null
        } ?: return
        try {
            canvas.drawColor(Color.BLACK)
            if (!l.top.isEmpty) canvas.drawBitmap(bitmap, srcTop, l.top, paint)
            if (!l.bottom.isEmpty) canvas.drawBitmap(bitmap, srcBottom, l.bottom, paint)
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        surfaceReady = true
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
    }
}

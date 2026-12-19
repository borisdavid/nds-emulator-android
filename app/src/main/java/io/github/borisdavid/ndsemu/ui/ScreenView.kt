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

/**
 * Draws the two DS screens.
 *
 * [drawFrame] is called from the emulation thread and only copies the pixels:
 * the drawing itself happens on a separate thread. Posting a frame to the
 * display can wait up to a whole screen refresh, and the emulation must never
 * wait for it (in a wireless game, the other console would wait as well, and
 * a frame that misses a refresh would drop the game to 30 frames a second).
 * When the display is slower than the emulation, older frames are skipped.
 */
class ScreenView(context: Context) : SurfaceView(context), SurfaceHolder.Callback {

    @Volatile private var layout: ScreenLayout? = null

    private val bitmap = Bitmap.createBitmap(256, 384, Bitmap.Config.ARGB_8888)
    private val srcTop = Rect(0, 0, 256, 192)
    private val srcBottom = Rect(0, 192, 256, 384)
    // Sharp pixels by default: no bilinear filtering when scaling up.
    private val paint = Paint().apply { isFilterBitmap = false }

    // Latest frame from the emulation (pending) and the one being drawn.
    private val frameLock = Object()
    private var pending = IntArray(256 * 384)
    private var shown = IntArray(256 * 384)
    private var hasPending = false
    private var hasShown = false
    private var redraw = false
    private var running = false
    private var renderThread: Thread? = null

    /** Smooth (bilinear) scaling instead of sharp pixels. */
    var smooth: Boolean
        get() = paint.isFilterBitmap
        set(value) {
            paint.isFilterBitmap = value
            requestRedraw()
        }

    init {
        holder.addCallback(this)
    }

    fun setScreenLayout(value: ScreenLayout) {
        layout = value
        requestRedraw()
    }

    /** Emulation thread: hands over a finished frame (256x384 ARGB) without waiting. */
    fun drawFrame(pixels: IntArray) {
        synchronized(frameLock) {
            if (!running) return
            System.arraycopy(pixels, 0, pending, 0, pending.size)
            hasPending = true
            frameLock.notifyAll()
        }
    }

    /** Draws the last frame again (layout changed, surface recreated...). */
    private fun requestRedraw() {
        synchronized(frameLock) {
            redraw = true
            frameLock.notifyAll()
        }
    }

    private fun renderLoop() {
        while (true) {
            synchronized(frameLock) {
                while (running && !hasPending && !redraw) frameLock.wait()
                if (!running) return
                if (hasPending) {
                    val t = shown
                    shown = pending
                    pending = t
                    hasPending = false
                    hasShown = true
                    // Only this thread touches the bitmap.
                    bitmap.setPixels(shown, 0, 256, 0, 0, 256, 384)
                }
                redraw = false
            }
            render()
        }
    }

    private fun render() {
        val l = layout ?: return
        val canvas = try {
            holder.lockHardwareCanvas()
        } catch (e: Exception) {
            null
        } ?: return
        try {
            canvas.drawColor(Color.BLACK)
            if (hasShown) {
                if (!l.top.isEmpty) canvas.drawBitmap(bitmap, srcTop, l.top, paint)
                if (!l.bottom.isEmpty) canvas.drawBitmap(bitmap, srcBottom, l.bottom, paint)
            }
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        synchronized(frameLock) {
            if (running) return
            running = true
            redraw = true
        }
        renderThread = Thread(::renderLoop, "ScreenRender").apply {
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        requestRedraw()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // The surface must not be drawn on once this returns.
        synchronized(frameLock) {
            running = false
            frameLock.notifyAll()
        }
        renderThread?.join()
        renderThread = null
    }
}

/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.util.Log

/**
 * Tells Android how long each emulated frame took against the time it may
 * take (Android 12+, "performance hints"), so the CPU is kept fast enough.
 *
 * Without it the phone sees an emulation thread that sleeps between frames
 * (or waits for the other console in a wireless game), lowers the CPU speed,
 * and the next frame takes longer: the frame rate wobbles.
 */
class PerformanceBoost private constructor(private val session: Any?) {

    companion object {
        private const val TAG = "PerformanceBoost"

        /** [threadIds]: kernel ids of the threads doing the emulation work. */
        fun create(context: Context, threadIds: IntArray, targetNanos: Long): PerformanceBoost {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return PerformanceBoost(null)
            val session = try {
                context.getSystemService(PerformanceHintManager::class.java)
                    ?.createHintSession(threadIds, targetNanos)
            } catch (t: Throwable) {
                Log.w(TAG, "No performance hint session", t)
                null
            }
            return PerformanceBoost(session)
        }
    }

    val active: Boolean get() = session != null

    fun reportFrame(nanos: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || nanos <= 0) return
        try {
            (session as? PerformanceHintManager.Session)?.reportActualWorkDuration(nanos)
        } catch (_: Throwable) {
        }
    }

    fun setTarget(nanos: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || nanos <= 0) return
        try {
            (session as? PerformanceHintManager.Session)?.updateTargetWorkDuration(nanos)
        } catch (_: Throwable) {
        }
    }

    fun close() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        try {
            (session as? PerformanceHintManager.Session)?.close()
        } catch (_: Throwable) {
        }
    }
}

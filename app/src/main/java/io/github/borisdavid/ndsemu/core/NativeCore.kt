/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import io.github.borisdavid.ndsemu.net.NativeRelay

/**
 * Thin Kotlin handle on the native emulator (melonDS + EmulatorCore).
 * Every method except [create] must be called from the emulation thread.
 */
class NativeCore private constructor() {

    private var handle: Long = 0L

    companion object {
        const val SCREEN_WIDTH = 256
        const val SCREEN_HEIGHT = 192
        const val FRAMEBUFFER_PIXELS = SCREEN_WIDTH * SCREEN_HEIGHT * 2

        init {
            System.loadLibrary("ndsemu")
        }

        fun create(
            dataDir: String,
            useJit: Boolean,
            sampleRate: Int,
            macSuffix: ByteArray,
            nickname: String,
            language: Int,
            threaded3D: Boolean,
        ): NativeCore = NativeCore().apply {
            handle = nativeCreate(dataDir, useJit, sampleRate, macSuffix, nickname, language, threaded3D)
        }

        /** Kernel thread ids of the emulator's own helper threads (threaded 3D renderer). */
        fun workerThreadIds(): IntArray = nativeWorkerThreadIds() ?: IntArray(0)

        /** Results of [checkCheat]; same values as CheatProblem in EmulatorCore.h. */
        const val CHEAT_OK = 0
        const val CHEAT_INCOMPLETE = 1
        const val CHEAT_UNSUPPORTED = 2
        const val CHEAT_TOO_HEAVY = 3

        /** Whether an Action Replay code can be run. Can be called from any thread. */
        fun checkCheat(code: IntArray): Int = nativeCheckCheat(code)

        @JvmStatic private external fun nativeCheckCheat(code: IntArray): Int
        @JvmStatic private external fun nativeWorkerThreadIds(): IntArray?
    }

    /** Takes ownership of [fd]. Returns null on success, or an error message. */
    fun loadRom(fd: Int, romName: String, savePath: String): String? =
        nativeLoadRomFd(handle, fd, romName, savePath)

    val isRunning: Boolean get() = handle != 0L && nativeIsRunning(handle)
    fun reset() = nativeReset(handle)
    fun runFrame() = nativeRunFrame(handle)
    /** Fast-forward: draw only one frame out of [period] (1 = all). */
    fun setRenderPeriod(period: Int) = nativeSetRenderPeriod(handle, period)
    /** Whether the frame just run was drawn (worth showing). */
    val lastFrameDrawn: Boolean get() = nativeLastFrameDrawn(handle)
    /** Total µs the emulation waited for the other consoles (wireless game). */
    val netWaitMicros: Long get() = nativeNetWaitMicros(handle)
    /** Whether the JIT recompiler is really in use. */
    val jitEnabled: Boolean get() = nativeIsJitEnabled(handle)
    fun setKeys(mask: Int) = nativeSetKeys(handle, mask)
    fun touch(x: Int, y: Int) = nativeTouch(handle, x, y)
    fun releaseTouch() = nativeReleaseTouch(handle)
    fun copyFramebuffer(dst: IntArray): Boolean = nativeCopyFramebuffer(handle, dst)
    fun readAudio(dst: ShortArray): Int = nativeReadAudio(handle, dst)
    fun flushSave() = nativeFlushSave(handle)

    /** Both return null on success, or a message for the user. */
    /** [background]: written on another thread, without stopping the game (errors only logged). */
    fun saveState(path: String, background: Boolean = false): String? = nativeSaveState(handle, path, background)
    fun loadState(path: String): String? = nativeLoadState(handle, path)

    /** Replaces the Action Replay codes in use. Returns how many were accepted. */
    fun setCheats(codes: List<IntArray>): Int = nativeSetCheats(handle, codes.toTypedArray())

    /** Plugs online play into the emulated DS wireless; null unplugs it. */
    fun attachRelay(relay: NativeRelay?) = nativeAttachRelay(handle, relay?.handle ?: 0L)

    fun destroy() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private external fun nativeCreate(
        dataDir: String, useJit: Boolean, sampleRate: Int,
        macSuffix: ByteArray, nickname: String, language: Int, threaded3D: Boolean,
    ): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeLoadRomFd(handle: Long, fd: Int, romName: String, savePath: String): String?
    private external fun nativeIsRunning(handle: Long): Boolean
    private external fun nativeReset(handle: Long)
    private external fun nativeRunFrame(handle: Long)
    private external fun nativeSetKeys(handle: Long, mask: Int)
    private external fun nativeTouch(handle: Long, x: Int, y: Int)
    private external fun nativeReleaseTouch(handle: Long)
    private external fun nativeCopyFramebuffer(handle: Long, dst: IntArray): Boolean
    private external fun nativeReadAudio(handle: Long, dst: ShortArray): Int
    private external fun nativeFlushSave(handle: Long)
    private external fun nativeSaveState(handle: Long, path: String, background: Boolean): String?
    private external fun nativeSetRenderPeriod(handle: Long, period: Int)
    private external fun nativeLastFrameDrawn(handle: Long): Boolean
    private external fun nativeIsJitEnabled(handle: Long): Boolean
    private external fun nativeNetWaitMicros(handle: Long): Long
    private external fun nativeLoadState(handle: Long, path: String): String?
    private external fun nativeSetCheats(handle: Long, codes: Array<IntArray>): Int
    private external fun nativeAttachRelay(handle: Long, relay: Long)
}

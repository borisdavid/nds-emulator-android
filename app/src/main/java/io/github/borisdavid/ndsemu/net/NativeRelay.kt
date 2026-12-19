/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

/**
 * The native side of online play (RelayBackend in C++): the emulated DS
 * wireless, turned into messages for the relay server. Outgoing messages come
 * out through [onSend] (on the emulation thread); incoming ones go in with
 * [receive] (any thread).
 */
class NativeRelay(private val onSend: (ByteArray) -> Unit) {

    companion object {
        init {
            System.loadLibrary("ndsemu")
        }
    }

    internal var handle: Long = nativeCreate()
        private set

    /** Called from native code. */
    @Suppress("unused")
    private fun onNativeSend(data: ByteArray) = onSend(data)

    /** Our player number in the room, or -1 when not in a room. */
    fun setLocalId(id: Int) {
        if (handle != 0L) nativeSetLocalId(handle, id)
    }

    fun setTimeoutMs(ms: Int) {
        if (handle != 0L) nativeSetTimeout(handle, ms)
    }

    /** How long a received frame may wait for the emulator before being dropped. */
    fun setStaleMs(ms: Int) {
        if (handle != 0L) nativeSetStale(handle, ms)
    }

    /**
     * Counters for diagnostics: frames out, frames in, CMDs in, replies in,
     * stale replies, reply timeouts (host side), host timeouts (client side),
     * frames dropped for waiting too long, total ms the emulation waited for
     * the other consoles.
     */
    val stats: IntArray get() = if (handle != 0L) nativeStats(handle) else IntArray(9)

    fun receive(data: ByteArray) {
        if (handle != 0L) nativeReceive(handle, data)
    }

    /** Bit N set = player N's game has its DS wireless on. */
    val connectedMask: Int get() = if (handle != 0L) nativeConnectedMask(handle) else 0

    /** Must be detached from the emulator first (see NativeCore.attachRelay). */
    fun destroy() {
        if (handle != 0L) {
            val h = handle
            handle = 0L
            nativeDestroy(h)
        }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeSetLocalId(handle: Long, id: Int)
    private external fun nativeSetTimeout(handle: Long, ms: Int)
    private external fun nativeConnectedMask(handle: Long): Int
    private external fun nativeSetStale(handle: Long, ms: Int)
    private external fun nativeStats(handle: Long): IntArray
    private external fun nativeReceive(handle: Long, data: ByteArray)
}

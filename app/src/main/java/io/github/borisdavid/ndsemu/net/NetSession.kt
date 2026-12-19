/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

/** A player of a multiplayer party. [id] is their DS wireless player number (0-15). */
data class NetPlayer(val id: Int, val name: String, val game: String)

/**
 * A multiplayer party, online ([OnlineSession]) or on the local Wi-Fi
 * ([LocalSession]). Either way, the emulated DS wireless goes through
 * [relay], which must be plugged into the emulator (NativeCore.attachRelay).
 */
interface NetSession {
    interface Listener {
        /** We are in (also called each time someone joins or leaves). Main thread. */
        fun onPlayers(session: NetSession, players: List<NetPlayer>)
        /** The party could not start, or ended. Not called after [close]. Main thread. */
        fun onClosed(session: NetSession, reason: String)
        /**
         * The host changed the game speed (1 = normal, 2 or 3 = faster): every
         * console must follow it, the DS wireless needs them at the same speed.
         * Main thread.
         */
        fun onSpeed(session: NetSession, speed: Int) {}
    }

    /** Short text for the status line, e.g. "En ligne ABCDE". */
    val label: String
    val players: List<NetPlayer>
    /** Our player number, -1 until we are in. */
    val myId: Int
    val relay: NativeRelay

    fun setTimeoutMs(ms: Int)

    /** Whether we host the party: only the host chooses the game speed. */
    val isHost: Boolean

    /** The game speed chosen by the host (1 = normal), for everyone. */
    val speed: Int

    /** Host only: makes every console of the party run at [speed]. */
    fun setSpeed(speed: Int)

    /**
     * Leaves the party. The relay must then be detached from the emulator and
     * destroyed, on the emulation thread.
     */
    fun close()
}

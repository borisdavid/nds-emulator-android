/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

import java.security.SecureRandom

/**
 * The 4-digit code of a Wi-Fi Direct party. The name and password of the
 * direct network both follow from it, so the joining phone needs neither a
 * search nor an "accept the invitation" window on the host. It is there to
 * find the right phone, not to keep secrets: only the game goes through.
 */
object DirectCode {
    const val LENGTH = 4

    private val random = SecureRandom()

    fun random(): String = random.nextInt(10_000).toString().padStart(LENGTH, '0')

    /** The code in what the player typed, or null if it can't be one. */
    fun normalize(typed: String): String? =
        typed.filterNot { it.isWhitespace() }.takeIf { it.length == LENGTH && it.all { c -> c in '0'..'9' } }

    /** Android requires "DIRECT-", two letters or digits, then anything (32 characters at most). */
    fun networkName(code: String) = "DIRECT-DS-$code"

    /** Android requires 8 to 63 characters. */
    fun passphrase(code: String) = "ndsemu-direct-$code"
}

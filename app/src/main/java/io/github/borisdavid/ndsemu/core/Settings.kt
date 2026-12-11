/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.content.Context
import android.net.Uri
import java.security.SecureRandom

/** App preferences. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var useJit: Boolean
        get() = prefs.getBoolean("jit", true)
        set(value) = prefs.edit().putBoolean("jit", value).apply()

    var nickname: String
        get() = prefs.getString("nickname", "Joueur") ?: "Joueur"
        set(value) = prefs.edit().putString("nickname", value).apply()

    var lastRomUri: Uri?
        get() = prefs.getString("last_rom_uri", null)?.let(Uri::parse)
        set(value) = prefs.edit().putString("last_rom_uri", value?.toString()).apply()

    var lastRomName: String?
        get() = prefs.getString("last_rom_name", null)
        set(value) = prefs.edit().putString("last_rom_name", value).apply()

    /**
     * Last 3 bytes of the emulated DS's MAC address, random per install, so
     * that two phones never look like the same console in multiplayer.
     */
    val macSuffix: ByteArray
        get() {
            prefs.getString("mac_suffix", null)?.let { hex ->
                if (hex.length == 6) return ByteArray(3) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            }
            val bytes = ByteArray(3).also { SecureRandom().nextBytes(it) }
            prefs.edit().putString("mac_suffix", bytes.joinToString("") { "%02x".format(it) }).apply()
            return bytes
        }
}

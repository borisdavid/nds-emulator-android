/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.content.Context
import android.net.Uri
import io.github.borisdavid.ndsemu.input.InputMap
import io.github.borisdavid.ndsemu.ui.CustomLayout
import io.github.borisdavid.ndsemu.ui.LayoutMode
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/** App preferences. */
class Settings(context: Context) {
    companion object {
        /** Relay server used when none is set in the settings (Boris's, see server/README.md). */
        const val DEFAULT_SERVER = "https://ds-emulateur-relais.bdavid-b99.workers.dev"
    }

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun bool(key: String, default: Boolean) = prefs.getBoolean(key, default)
    private fun putBool(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
    private fun int(key: String, default: Int) = prefs.getInt(key, default)
    private fun putInt(key: String, value: Int) = prefs.edit().putInt(key, value).apply()

    /** Look for a new version of the app when it opens. */
    var checkUpdates: Boolean
        get() = bool("check_updates", true)
        set(value) = putBool("check_updates", value)

    // ---- Emulation ----

    var useJit: Boolean
        get() = bool("jit", true)
        set(value) = putBool("jit", value)

    /** Fast-forward leaves undrawn the frames that are not shown (much faster). */
    var frameSkip: Boolean
        get() = bool("frame_skip", true)
        set(value) = putBool("frame_skip", value)

    /** 3D graphics drawn on a second CPU core. */
    var threaded3D: Boolean
        get() = bool("threaded_3d", true)
        set(value) = putBool("threaded_3d", value)

    /** Fast-forward speed: 2, 3 or 4 times normal speed, or 0 for "as fast as possible". */
    var fastForwardSpeed: Int
        get() = int("ff_speed", 3)
        set(value) = putInt("ff_speed", value)

    /**
     * When switching to another app: 0 = the game goes on only during a
     * game with other players (so the connection holds), 1 = always goes on,
     * 2 = always paused.
     */
    var backgroundMode: Int
        get() = int("background_mode", 0)
        set(value) = putInt("background_mode", value)

    /** Minutes of play between two automatic save states, 0 = never. */
    var autoSaveMinutes: Int
        get() = int("auto_save_minutes", 5)
        set(value) = putInt("auto_save_minutes", value)

    var nickname: String
        get() = prefs.getString("nickname", "Joueur") ?: "Joueur"
        set(value) = prefs.edit().putString("nickname", value).apply()

    // ---- Online play ----

    /** Address of the relay server (see server/README.md). Both players must use the same one. */
    var serverUrl: String
        get() = prefs.getString("server_url", null)?.takeUnless { it.isBlank() } ?: DEFAULT_SERVER
        set(value) = prefs.edit().putString("server_url", value.trim()).apply()

    /**
     * How long (ms) a console waits for the others before giving up on a
     * message. Must cover the network round trip through the server.
     */
    /** Multiplayer client answers right away instead of at its next frame (see EmulationThread.lead). */
    var fastSync: Boolean
        get() = bool("fast_sync", true)
        set(value) = putBool("fast_sync", value)

    var netTimeoutMs: Int
        get() = int("net_timeout", 120)
        set(value) = putInt("net_timeout", value)

    /** Action Replay codes stay on during a game with other players (off: they could break the link). */
    var cheatsInMultiplayer: Boolean
        get() = bool("cheats_multiplayer", false)
        set(value) = putBool("cheats_multiplayer", value)

    // ---- Screens ----

    var layoutPortrait: LayoutMode
        get() = LayoutMode.fromId(int("layout_portrait", LayoutMode.STACKED.id))
        set(value) = putInt("layout_portrait", value.id)

    var layoutLandscape: LayoutMode
        get() = LayoutMode.fromId(int("layout_landscape", LayoutMode.STACKED.id))
        set(value) = putInt("layout_landscape", value.id)

    /** Exchanges the roles of the two DS screens in every layout. */
    var swapScreens: Boolean
        get() = bool("swap_screens", false)
        set(value) = putBool("swap_screens", value)

    /** Smooth (bilinear) scaling instead of sharp pixels. */
    var smoothScreens: Boolean
        get() = bool("smooth_screens", false)
        set(value) = putBool("smooth_screens", value)

    /** 0 = follow the phone, 1 = always portrait, 2 = always landscape. */
    var orientation: Int
        get() = int("orientation", 0)
        set(value) = putInt("orientation", value)

    var showFps: Boolean
        get() = bool("show_fps", false)
        set(value) = putBool("show_fps", value)

    // ---- On-screen controls ----

    /** Button opacity in percent. */
    var controlsOpacity: Int
        get() = int("controls_opacity", 60)
        set(value) = putInt("controls_opacity", value)

    /** Button size in percent of the default size. */
    var controlsSize: Int
        get() = int("controls_size", 100)
        set(value) = putInt("controls_size", value)

    var haptics: Boolean
        get() = bool("haptics", true)
        set(value) = putBool("haptics", value)

    /** Hide the on-screen buttons as soon as a gamepad button is pressed. */
    var hideControlsWithGamepad: Boolean
        get() = bool("hide_controls_gamepad", true)
        set(value) = putBool("hide_controls_gamepad", value)

    /** The gamepad buttons were hidden with the on-screen hide button (touch-only play). */
    var controlsHidden: Boolean
        get() = bool("controls_hidden", false)
        set(value) = putBool("controls_hidden", value)

    /** Buttons and screens moved in the layout editor, one layout per orientation. */
    fun customLayout(portrait: Boolean): CustomLayout =
        CustomLayout.decode(prefs.getString(customKey(portrait), null))

    fun setCustomLayout(portrait: Boolean, value: CustomLayout) {
        prefs.edit().apply {
            if (value.isEmpty) remove(customKey(portrait)) else putString(customKey(portrait), value.encode())
        }.apply()
    }

    private fun customKey(portrait: Boolean) = if (portrait) "custom_layout_portrait" else "custom_layout_landscape"

    // ---- Gamepad ----

    var inputMap: InputMap
        get() = prefs.getString("input_map", null)?.let(InputMap::decode) ?: InputMap.default()
        set(value) = prefs.edit().putString("input_map", value.encode()).apply()

    // ---- Library ----

    /** Folder chosen by the user, scanned for .nds files. */
    var romFolder: Uri?
        get() = prefs.getString("rom_folder", null)?.let(Uri::parse)
        set(value) = prefs.edit().putString("rom_folder", value?.toString()).apply()

    /**
     * Folder chosen in the settings for the copy of the saves (see SaveFolder).
     * Null: a "Sauvegardes DS" folder inside [romFolder].
     */
    var saveFolder: Uri?
        get() = prefs.getString("save_folder", null)?.let(Uri::parse)
        set(value) = prefs.edit().putString("save_folder", value?.toString()).apply()

    data class RecentGame(val uri: Uri, val name: String, val playedAt: Long)

    /** Most recently played games, newest first. */
    val recentGames: List<RecentGame>
        get() {
            val raw = prefs.getString("recent_games", null) ?: return legacyLastGame()
            return try {
                val arr = JSONArray(raw)
                (0 until arr.length()).map {
                    val o = arr.getJSONObject(it)
                    RecentGame(Uri.parse(o.getString("uri")), o.getString("name"), o.optLong("at"))
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

    fun addRecentGame(uri: Uri, name: String) {
        val list = listOf(RecentGame(uri, name, System.currentTimeMillis())) +
            recentGames.filter { it.uri != uri }
        val arr = JSONArray()
        list.take(20).forEach {
            arr.put(JSONObject().put("uri", it.uri.toString()).put("name", it.name).put("at", it.playedAt))
        }
        prefs.edit().putString("recent_games", arr.toString()).apply()
    }

    fun removeRecentGame(uri: Uri) {
        val arr = JSONArray()
        recentGames.filter { it.uri != uri }.forEach {
            arr.put(JSONObject().put("uri", it.uri.toString()).put("name", it.name).put("at", it.playedAt))
        }
        prefs.edit().putString("recent_games", arr.toString()).apply()
    }

    // Version 1 of the app only remembered the last game.
    private fun legacyLastGame(): List<RecentGame> {
        val uri = prefs.getString("last_rom_uri", null) ?: return emptyList()
        val name = prefs.getString("last_rom_name", null) ?: return emptyList()
        return listOf(RecentGame(Uri.parse(uri), name, 0))
    }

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

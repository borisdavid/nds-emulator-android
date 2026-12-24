/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.content.Context
import java.io.File

/**
 * Where the app keeps a player's progress, in Android/data/<app>/files/:
 *  - saves/  the in-game saves (game.sav), written by the game itself;
 *  - states/ the save states (game.ml1 ... game.ml5, game.auto.mls);
 *  - cheats/ the Action Replay codes (game.mch), see [CheatFile].
 *
 * That folder is deleted when the app is uninstalled, which is why
 * [SaveBackup] (one zip file) and [SaveFolder] (a copy in a folder chosen by
 * the user) exist.
 */
object SaveFiles {
    /** The sub-folders, as they also appear in backups. */
    val KINDS = listOf("saves", "states", "cheats")

    private fun root(context: Context) = context.getExternalFilesDir(null) ?: context.filesDir

    fun dir(context: Context, kind: String): File = File(root(context), kind).apply { mkdirs() }

    fun savesDir(context: Context) = dir(context, "saves")

    fun statesDir(context: Context) = dir(context, "states")

    fun cheatsFile(context: Context, romName: String) =
        File(dir(context, "cheats"), baseName(romName) + ".mch")

    /** A ROM file name without its extension, as used to name its saves. */
    fun baseName(romName: String) = romName.substringBeforeLast('.')

    /** Names of all the files that belong to one game, per kind. */
    fun gameFileNames(romName: String): Map<String, List<String>> {
        val base = baseName(romName)
        return mapOf(
            "saves" to listOf("$base.sav"),
            "states" to (1..SaveStates.SLOTS).map { "$base.ml$it" } + "$base.auto.mls",
            "cheats" to listOf("$base.mch"),
        )
    }

    /**
     * Accepts only plain file names, so that a backup or a folder can never
     * make the app write outside its save folders.
     */
    fun isSafeName(name: String): Boolean =
        name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name && '\u0000' !in name
}

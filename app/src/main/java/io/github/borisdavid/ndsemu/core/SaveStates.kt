/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.content.Context
import java.io.File

/**
 * Where a game's save states live: Android/data/<app>/files/states/.
 * Slots use melonDS's names (game.ml1 ... game.ml5) so they can be copied to
 * melonDS on a computer; the automatic one is game.auto.mls.
 */
class SaveStates(context: Context, romName: String) {
    companion object {
        const val SLOTS = 5
    }

    private val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "states").apply { mkdirs() }
    private val base = romName.substringBeforeLast('.')

    fun slotFile(slot: Int) = File(dir, "$base.ml$slot")

    /** Written when leaving the game, offered when starting it again. */
    val autoFile: File get() = File(dir, "$base.auto.mls")
}

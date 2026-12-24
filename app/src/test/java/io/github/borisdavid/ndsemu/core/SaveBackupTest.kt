/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveBackupTest {
    @Test
    fun acceptsBackupEntries() {
        assertEquals("saves" to "Pokemon.sav", SaveBackup.entryRelativePath("saves/Pokemon.sav"))
        assertEquals("states" to "Mario Kart DS.ml1", SaveBackup.entryRelativePath("states/Mario Kart DS.ml1"))
        // Zipped by hand with a top folder.
        assertEquals("states" to "a.auto.mls", SaveBackup.entryRelativePath("Backup/states/a.auto.mls"))
    }

    @Test
    fun rejectsEverythingElse() {
        assertNull(SaveBackup.entryRelativePath("Pokemon.sav"))
        assertNull(SaveBackup.entryRelativePath("other/Pokemon.sav"))
        assertNull(SaveBackup.entryRelativePath("saves/"))
        assertNull(SaveBackup.entryRelativePath("saves/x.sav.tmp"))
        assertNull(SaveBackup.entryRelativePath("saves/.."))
        // Never anything but a plain name inside our own folders.
        assertEquals("saves" to "x.sav", SaveBackup.entryRelativePath("../../saves/x.sav"))
        assertEquals("saves" to "x.sav", SaveBackup.entryRelativePath("saves\\x.sav"))
    }

    @Test
    fun gameFileNames() {
        val names = SaveFiles.gameFileNames("Pokemon Version Noire.nds")
        assertEquals(listOf("Pokemon Version Noire.sav"), names["saves"])
        assertTrue("Pokemon Version Noire.ml5" in names["states"]!!)
        assertTrue("Pokemon Version Noire.auto.mls" in names["states"]!!)
        assertEquals(listOf("Pokemon Version Noire.mch"), names["cheats"])
        assertFalse(SaveFiles.isSafeName("a/b"))
    }
}

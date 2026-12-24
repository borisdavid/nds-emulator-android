/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SaveStatesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var states: SaveStates

    @Before
    fun setUp() {
        states = SaveStates(folder.root, "Mario Kart DS")
    }

    private fun quickSave(content: String, time: Long) {
        val file = states.nextQuickFile()
        file.writeText(content)
        states.markSaved(file, time)
    }

    private fun quickContents() = states.quickSaves().map { it.readText() }

    @Test
    fun keepsTheLastThreeQuickSaves() {
        assertNull(states.latestQuickFile())
        for (i in 1..5) quickSave("save $i", 1000L * i)
        assertEquals(listOf("save 5", "save 4", "save 3"), quickContents())
        assertEquals("save 5", states.latestQuickFile()!!.readText())
        assertEquals(5000L, states.savedAt(states.latestQuickFile()!!))
    }

    @Test
    fun orderSurvivesCopiesThatChangeTheFileDates() {
        for (i in 1..4) quickSave("save $i", 1000L * i)
        // What a copy to the save folder or a restored backup does.
        states.quickSaves().forEachIndexed { i, f -> f.setLastModified(1_000_000L + 10_000L * i) }
        assertEquals(listOf("save 4", "save 3", "save 2"), quickContents())
        quickSave("save 5", 5000)
        assertEquals(listOf("save 5", "save 4", "save 3"), quickContents())
    }

    @Test
    fun quickLoadFindsTheQuickSaveOfOlderVersions() {
        states.slotFile(1).writeText("old quick save")
        assertEquals("old quick save", states.latestQuickFile()!!.readText())
        quickSave("new", 1000)
        assertEquals("new", states.latestQuickFile()!!.readText())
        assertEquals("old quick save", states.slotFile(1).readText())
    }

    @Test
    fun resumesFromTheNewestAutomaticSave() {
        assertNull(states.latestAutoFile())
        // From an older version: no recorded time.
        states.autoFile.writeText("leaving")
        states.autoFile.setLastModified(1000)
        assertEquals(states.autoFile, states.latestAutoFile())
        states.playFile.writeText("playing")
        states.markSaved(states.playFile, 2000)
        assertEquals(states.playFile, states.latestAutoFile())
        states.markSaved(states.autoFile, 3000)
        assertEquals(states.autoFile, states.latestAutoFile())
    }

    @Test
    fun undoFileIsReplacedOnlyOnceTheLoadHasWorked() {
        states.pendingUndoFile.writeText("first")
        assertTrue(states.commitUndo(1000))
        // The next load fails: its copy is dropped, the previous one stays.
        states.pendingUndoFile.writeText("second")
        states.pendingUndoFile.delete()
        assertEquals("first", states.undoFile.readText())
        assertEquals(1000L, states.savedAt(states.undoFile))
        // Never mistaken for a quick save.
        assertNull(states.latestQuickFile())
    }

    @Test
    fun everyFileIsCopiedOutOfTheApp() {
        for (i in 1..3) quickSave("$i", 1000L * i)
        states.playFile.writeText("")
        states.autoFile.writeText("")
        states.undoFile.writeText("")
        for (i in 1..SaveStates.SLOTS) states.slotFile(i).writeText("")
        val copied = SaveFiles.gameFileNames("Mario Kart DS.nds")["states"]!!
        assertEquals(copied.toSet(), folder.root.listFiles()!!.map(File::getName).toSet())
        assertTrue(copied.all(SaveFiles::isSafeName))
    }
}

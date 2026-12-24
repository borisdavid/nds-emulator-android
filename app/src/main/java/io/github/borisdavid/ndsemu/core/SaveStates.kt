/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.content.Context
import java.io.File
import java.io.IOException

/**
 * Where a game's save states live: Android/data/<app>/files/states/.
 *  - game.ml1 ... game.ml5: the slots of the menu, with melonDS's names so
 *    they can be copied to melonDS on a computer;
 *  - game.quick1.mls ... game.quick3.mls: the last quick saves. A new one
 *    replaces the oldest, so the previous ones stay available;
 *  - game.play.mls: written every few minutes while playing;
 *  - game.auto.mls: written when leaving the game;
 *  - game.undo.mls: the game as it was just before the last load, to undo it;
 *  - game.states.txt: when the quick and automatic ones were made. The files'
 *    own dates can't tell: copying them ([SaveFolder], [SaveBackup]) changes them.
 */
class SaveStates(private val dir: File, private val base: String) {
    constructor(context: Context, romName: String) :
        this(SaveFiles.statesDir(context), SaveFiles.baseName(romName))

    companion object {
        const val SLOTS = 5
        const val QUICK_SLOTS = 3

        /** Names of all the files of the game called [base]. */
        fun fileNames(base: String): List<String> =
            (1..SLOTS).map { "$base.ml$it" } +
                (1..QUICK_SLOTS).map { "$base.quick$it.mls" } +
                listOf("$base.play.mls", "$base.auto.mls", "$base.undo.mls", "$base.states.txt")
    }

    private val timesFile = File(dir, "$base.states.txt")

    fun slotFile(slot: Int) = File(dir, "$base.ml$slot")

    /** Written when leaving the game, offered when starting it again. */
    val autoFile = File(dir, "$base.auto.mls")

    /** Written every few minutes while playing. */
    val playFile = File(dir, "$base.play.mls")

    /** The game just before the last load. */
    val undoFile = File(dir, "$base.undo.mls")

    /** Written before a load; becomes [undoFile] with [commitUndo] once the load has worked. */
    val pendingUndoFile = File(dir, "$base.undo.new.tmp")

    fun commitUndo(time: Long = System.currentTimeMillis()): Boolean {
        if (!pendingUndoFile.renameTo(undoFile)) {
            pendingUndoFile.delete()
            return false
        }
        markSaved(undoFile, time)
        return true
    }

    private val quickFiles = (1..QUICK_SLOTS).map { File(dir, "$base.quick$it.mls") }

    /** The quick saves, newest first. */
    fun quickSaves(): List<File> {
        val times = readTimes()
        return quickFiles.filter { it.exists() }.sortedByDescending { timeOf(it, times) }
    }

    /** Where the next quick save goes: an unused file, or else the oldest quick save. */
    fun nextQuickFile(): File = quickFiles.firstOrNull { !it.exists() } ?: quickSaves().last()

    /** What a quick load loads. Until the first quick save, slot 1: older versions used it for quick saves. */
    fun latestQuickFile(): File? = quickSaves().firstOrNull() ?: slotFile(1).takeIf { it.exists() }

    /** The most recent automatic save: on leaving the game, or while playing if the app was then killed. */
    fun latestAutoFile(): File? {
        val times = readTimes()
        return listOf(autoFile, playFile).filter { it.exists() }.maxByOrNull { timeOf(it, times) }
    }

    /** When [file] was saved. */
    fun savedAt(file: File): Long = timeOf(file, readTimes())

    /** Remembers that [file] has just been written. */
    @Synchronized
    fun markSaved(file: File, time: Long = System.currentTimeMillis()) {
        val times = readTimes() + (file.name to time)
        val tmp = File(dir, timesFile.name + ".tmp")
        try {
            tmp.writeText(times.entries.joinToString("") { "${it.value} ${it.key}\n" })
            if (!tmp.renameTo(timesFile)) tmp.delete()
        } catch (_: IOException) {
            // The files' own dates are used instead.
            tmp.delete()
        }
    }

    private fun timeOf(file: File, times: Map<String, Long>) = times[file.name] ?: file.lastModified()

    /** One "time name" line per file. */
    private fun readTimes(): Map<String, Long> = try {
        timesFile.readLines().mapNotNull { line ->
            line.substringBefore(' ').toLongOrNull()?.let { line.substringAfter(' ') to it }
        }.toMap()
    } catch (_: IOException) {
        emptyMap()
    }
}

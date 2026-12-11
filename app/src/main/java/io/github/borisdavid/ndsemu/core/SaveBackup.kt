/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * All the saves and save states in one zip file, to move them to another
 * phone or keep them on Drive. Inside the zip: saves/game.sav,
 * states/game.ml1... (the same layout as melonDS on a computer).
 */
object SaveBackup {
    /** Largest file accepted from a backup (a DS save is at most a few MB, a save state ~20 MB). */
    private const val MAX_FILE_BYTES = 64L * 1024 * 1024

    fun defaultFileName(): String {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
        return "sauvegardes-ds-$date.zip"
    }

    /** Writes the zip to [uri]. Returns the number of files saved. */
    fun export(context: Context, uri: Uri): Int {
        val out = context.contentResolver.openOutputStream(uri, "w") ?: throw IllegalStateException("cannot open")
        return out.use { write(context, it) }
    }

    fun write(context: Context, out: OutputStream): Int {
        var count = 0
        ZipOutputStream(out.buffered()).use { zip ->
            for (kind in SaveFiles.KINDS) {
                val files = SaveFiles.dir(context, kind).listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }
                for (file in files.orEmpty().sortedBy { it.name }) {
                    zip.putNextEntry(ZipEntry("$kind/${file.name}").apply { time = file.lastModified() })
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                    count++
                }
            }
        }
        return count
    }

    /**
     * Restores the files of a backup made by [export], replacing the files
     * with the same names. Anything else in the zip is ignored. Returns the
     * number of files restored.
     */
    fun import(context: Context, uri: Uri): Int {
        val input = context.contentResolver.openInputStream(uri) ?: throw IllegalStateException("cannot open")
        return input.use { read(context, it) }
    }

    fun read(context: Context, input: InputStream): Int {
        var count = 0
        ZipInputStream(input.buffered()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val target = targetFor(context, entry.name) ?: continue
                val tmp = File(target.parentFile, target.name + ".tmp")
                try {
                    tmp.outputStream().use { out -> copyLimited(zip, out) }
                    if (!tmp.renameTo(target)) throw IllegalStateException("cannot write ${target.name}")
                } finally {
                    tmp.delete()
                }
                // Marked as just changed, so this copy wins over the one in the save folder.
                target.setLastModified(System.currentTimeMillis())
                count++
            }
        }
        return count
    }

    /** "saves/x.sav" or "states/x.ml1" (also inside one top folder) -> the local file; anything else -> null. */
    internal fun targetFor(context: Context, entryName: String): File? {
        val kindAndName = entryRelativePath(entryName) ?: return null
        return File(SaveFiles.dir(context, kindAndName.first), kindAndName.second)
    }

    internal fun entryRelativePath(entryName: String): Pair<String, String>? {
        val parts = entryName.replace('\\', '/').split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val kind = parts[parts.size - 2]
        val name = parts.last()
        if (kind !in SaveFiles.KINDS || !SaveFiles.isSafeName(name) || name.endsWith(".tmp")) return null
        return kind to name
    }

    private fun copyLimited(input: InputStream, out: OutputStream) {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_FILE_BYTES) throw IllegalStateException("file too large")
            out.write(buf, 0, n)
        }
    }
}

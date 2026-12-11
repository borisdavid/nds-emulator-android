/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** A game found in the user's folder (or opened directly). */
class Game(val uri: Uri, val fileName: String, val size: Long, val modified: Long) {
    @Volatile var title: String? = null
    @Volatile var publisher: String? = null
    @Volatile var icon: Bitmap? = null
    @Volatile var infoLoaded = false

    val displayTitle: String get() = title ?: fileName.substringBeforeLast('.')
}

/**
 * Finds .nds files in a folder picked with the Storage Access Framework, and
 * reads each game's title and icon from its banner (the same ones the DS menu
 * shows). Titles and icons are cached on disk so the list opens fast.
 */
class RomLibrary(private val context: Context) {

    companion object {
        private const val TAG = "RomLibrary"
        private const val MAX_DEPTH = 4
    }

    private val cacheDir = File(context.cacheDir, "library").apply { mkdirs() }

    /** Lists the .nds files in [tree] and its sub-folders. Slow: call off the UI thread. */
    fun scan(tree: Uri): List<Game> {
        val out = mutableListOf<Game>()
        try {
            scanDir(tree, DocumentsContract.getTreeDocumentId(tree), 0, out)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot scan $tree", e)
        }
        return out.sortedBy { it.fileName.lowercase() }
    }

    private fun scanDir(tree: Uri, docId: String, depth: Int, out: MutableList<Game>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        val subDirs = mutableListOf<String>()
        context.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                val mime = c.getString(2)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (!name.startsWith(".")) subDirs += id
                } else if (name.endsWith(".nds", ignoreCase = true)) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    out += Game(uri, name, if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
                }
            }
        }
        if (depth < MAX_DEPTH) subDirs.forEach { scanDir(tree, it, depth + 1, out) }
    }

    /** Fills the game's title and icon, from the cache or the ROM. Slow. */
    fun loadInfo(game: Game) {
        if (game.infoLoaded) return
        val key = cacheKey(game)
        val textFile = File(cacheDir, "$key.txt")
        val iconFile = File(cacheDir, "$key.png")
        if (textFile.exists()) {
            val lines = textFile.readLines()
            game.title = lines.getOrNull(0)?.takeIf { it.isNotBlank() }
            game.publisher = lines.getOrNull(1)?.takeIf { it.isNotBlank() }
            if (iconFile.exists()) game.icon = BitmapFactory.decodeFile(iconFile.absolutePath)
            game.infoLoaded = true
            return
        }

        val banner = try {
            readBanner(game.uri)
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read ${game.fileName}", e)
            null
        }
        if (banner != null) {
            val (title, publisher) = Banner.title(banner)
            game.title = title
            game.publisher = publisher
            game.icon = Banner.icon(banner)
        }
        game.infoLoaded = true
        try {
            textFile.writeText("${game.title.orEmpty()}\n${game.publisher.orEmpty()}\n")
            game.icon?.let { bmp -> iconFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        } catch (_: Exception) {
        }
    }

    private fun cacheKey(game: Game): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest("${game.uri}|${game.size}|${game.modified}".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(24)
    }

    /** Reads the banner: its offset is at 0x68 in the ROM header. */
    private fun readBanner(uri: Uri): ByteArray? {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).use { input ->
                val header = ByteArray(0x200)
                if (readFully(input, header) < 0x6C) return null
                val offset = ByteBuffer.wrap(header, 0x68, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                if (offset < 0x200 || offset > 0x40000000L) return null
                val banner = ByteArray(Banner.SIZE)
                try {
                    input.channel.position(offset)
                } catch (_: Exception) {
                    // Not seekable (some cloud providers): skip forward instead.
                    var toSkip = offset - header.size
                    while (toSkip > 0) {
                        val n = input.skip(toSkip)
                        if (n <= 0) return null
                        toSkip -= n
                    }
                }
                return if (readFully(input, banner) == banner.size) banner else null
            }
        }
        return null
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }
}

/** The DS "banner": a 32x32 icon and the game's title in several languages. */
object Banner {
    const val SIZE = 0x840
    private const val ICON = 0x20
    private const val PALETTE = 0x220
    private const val TITLES = 0x240
    private const val FRENCH = 2
    private const val ENGLISH = 1

    /** Title (first line) and the rest (usually the publisher). */
    fun title(banner: ByteArray): Pair<String?, String?> {
        for (lang in intArrayOf(FRENCH, ENGLISH)) {
            val start = TITLES + lang * 0x100
            val chars = CharArray(128) { i ->
                val lo = banner[start + i * 2].toInt() and 0xFF
                val hi = banner[start + i * 2 + 1].toInt() and 0xFF
                ((hi shl 8) or lo).toChar()
            }
            val text = String(chars).substringBefore('\u0000').trim()
            if (text.isEmpty()) continue
            val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            return when (lines.size) {
                0 -> null to null
                1 -> lines[0] to null
                2 -> lines[0] to lines[1]
                // Three lines: usually title, subtitle, publisher.
                else -> "${lines[0]} ${lines[1]}" to lines.last()
            }
        }
        return null to null
    }

    /** The 32x32 icon: 4x4 tiles of 8x8 pixels, 4 bits per pixel, color 0 transparent. */
    fun icon(banner: ByteArray): Bitmap {
        val palette = IntArray(16) { i ->
            val c = (banner[PALETTE + i * 2].toInt() and 0xFF) or ((banner[PALETTE + i * 2 + 1].toInt() and 0xFF) shl 8)
            val r = (c and 0x1F) * 255 / 31
            val g = ((c shr 5) and 0x1F) * 255 / 31
            val b = ((c shr 10) and 0x1F) * 255 / 31
            if (i == 0) 0 else (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        val pixels = IntArray(32 * 32)
        for (tile in 0 until 16) {
            val tx = (tile % 4) * 8
            val ty = (tile / 4) * 8
            for (y in 0 until 8) for (x in 0 until 8 step 2) {
                val byte = banner[ICON + tile * 32 + y * 4 + x / 2].toInt() and 0xFF
                pixels[(ty + y) * 32 + tx + x] = palette[byte and 0xF]
                pixels[(ty + y) * 32 + tx + x + 1] = palette[byte shr 4]
            }
        }
        return Bitmap.createBitmap(pixels, 32, 32, Bitmap.Config.ARGB_8888)
    }
}

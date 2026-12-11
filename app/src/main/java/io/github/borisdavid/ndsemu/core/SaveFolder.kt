/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.core

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import java.io.File

/**
 * Keeps a copy of the saves and save states in a folder outside the app, so
 * they survive an uninstall (or a lost phone, when that folder is synced).
 *
 * The emulator itself works on the files in the app's own folder ([SaveFiles]),
 * because melonDS needs real file paths. This class copies them both ways:
 * whichever copy is newer wins. Files are never deleted.
 *
 * The folder is, by default, a "Sauvegardes DS" folder inside the user's game
 * folder; another one can be chosen in the settings.
 */
class SaveFolder(private val context: Context) {
    companion object {
        private const val TAG = "SaveFolder"
        const val DEFAULT_NAME = "Sauvegardes DS"

        /** File systems such as FAT only keep times to 2 s. */
        private const val TIME_SLACK_MS = 2000L

        private val lock = Any()
    }

    private val resolver: ContentResolver = context.contentResolver
    private val settings = Settings(context)

    enum class Kind { CHOSEN, IN_GAME_FOLDER, NONE }

    /** Which folder is used right now. */
    val kind: Kind
        get() = when {
            settings.saveFolder?.let(::canWrite) == true -> Kind.CHOSEN
            settings.romFolder?.let(::canWrite) == true -> Kind.IN_GAME_FOLDER
            else -> Kind.NONE
        }

    /** True when there is a game folder but the app was only allowed to read it (folders chosen with older versions). */
    val gameFolderNeedsWriteAccess: Boolean
        get() = kind == Kind.NONE && settings.romFolder != null

    fun canWrite(tree: Uri): Boolean =
        resolver.persistedUriPermissions.any { it.uri == tree && it.isWritePermission && it.isReadPermission }

    /** Copies everything both ways. Returns the number of files copied, or -1 if there is no folder. */
    fun syncAll(): Int = sync(null)

    /** Copies one game's files both ways. */
    fun syncGame(romName: String): Int = sync(SaveFiles.gameFileNames(romName))

    private fun sync(only: Map<String, List<String>>?): Int = synchronized(lock) {
        try {
            val root = rootDocument() ?: return -1
            var copied = 0
            for (kind in SaveFiles.KINDS) {
                val localDir = SaveFiles.dir(context, kind)
                val dirDoc = findOrCreate(root.first, root.second, kind, Document.MIME_TYPE_DIR) ?: continue
                val remote = list(root.first, dirDoc)
                val local = (localDir.listFiles()?.filter { it.isFile } ?: emptyList()).associateBy { it.name }
                val wanted = only?.get(kind)
                val names = (remote.keys + local.keys)
                    .filter { SaveFiles.isSafeName(it) && !it.endsWith(".tmp") }
                    .filter { wanted == null || it in wanted }
                for (name in names) {
                    val l = local[name]
                    val r = remote[name]
                    if (l != null && (r == null || l.lastModified() > r.lastModified + TIME_SLACK_MS)) {
                        push(root.first, dirDoc, r?.docId, l)
                        copied++
                    } else if (r != null && (l == null || r.lastModified > l.lastModified() + TIME_SLACK_MS)) {
                        pull(root.first, r, File(localDir, name))
                        copied++
                    }
                }
            }
            copied
        } catch (e: Exception) {
            Log.w(TAG, "Sync failed", e)
            -1
        }
    }

    // ---- Documents ----

    private class Entry(val docId: String, val name: String, val mime: String, val lastModified: Long)

    /** The tree and the document id of the folder that holds saves/ and states/. */
    private fun rootDocument(): Pair<Uri, String>? {
        settings.saveFolder?.takeIf(::canWrite)?.let { tree ->
            return tree to DocumentsContract.getTreeDocumentId(tree)
        }
        val games = settings.romFolder?.takeIf(::canWrite) ?: return null
        val dir = findOrCreate(games, DocumentsContract.getTreeDocumentId(games), DEFAULT_NAME, Document.MIME_TYPE_DIR)
            ?: return null
        return games to dir
    }

    private fun list(tree: Uri, parentId: String): Map<String, Entry> {
        val out = HashMap<String, Entry>()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId)
        val cols = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED,
        )
        resolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val e = Entry(c.getString(0), c.getString(1) ?: continue, c.getString(2) ?: "", c.getLong(3))
                // Keep the first one if a provider shows duplicates.
                out.putIfAbsent(e.name, e)
            }
        }
        return out
    }

    private fun findOrCreate(tree: Uri, parentId: String, name: String, mime: String): String? {
        list(tree, parentId)[name]?.let { return it.docId }
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, parentId)
        val created = DocumentsContract.createDocument(resolver, parent, mime, name) ?: return null
        return DocumentsContract.getDocumentId(created)
    }

    private fun push(tree: Uri, dirId: String, existingId: String?, file: File) {
        val docId = existingId ?: run {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, dirId)
            // A neutral type, so the provider doesn't add an extension.
            val created = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", file.name)
                ?: throw IllegalStateException("cannot create ${file.name}")
            DocumentsContract.getDocumentId(created)
        }
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
        val stream = try {
            resolver.openOutputStream(uri, "wt")
        } catch (_: Exception) {
            null // Some providers don't know "wt" (truncate); "w" truncates there.
        } ?: resolver.openOutputStream(uri, "w")!!
        stream.use { out -> file.inputStream().use { it.copyTo(out) } }
        // Align the local time on the copy's, so it isn't copied back next time.
        remoteTime(uri)?.let { file.setLastModified(it) }
    }

    private fun pull(tree: Uri, entry: Entry, target: File) {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.docId)
        val tmp = File(target.parentFile, target.name + ".tmp")
        resolver.openInputStream(uri)!!.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            throw IllegalStateException("cannot write ${target.name}")
        }
        if (entry.lastModified > 0) target.setLastModified(entry.lastModified)
    }

    private fun remoteTime(uri: Uri): Long? =
        resolver.query(uri, arrayOf(Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).takeIf { it > 0 } else null
        }
}

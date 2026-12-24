/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.SaveFolder
import io.github.borisdavid.ndsemu.core.Settings
import io.github.borisdavid.ndsemu.library.Game
import io.github.borisdavid.ndsemu.library.RomLibrary
import io.github.borisdavid.ndsemu.update.UpdateInfo
import java.util.concurrent.Executors

/**
 * Home screen: the game library (the user's ROM folder, plus recently played
 * games), with the game icons and titles.
 */
class MainActivity : Activity() {

    companion object {
        private const val REQUEST_OPEN_ROM = 1
        private const val REQUEST_OPEN_FOLDER = 2
        private const val REQUEST_SAVE_FOLDER = 3
        private const val UPDATE_CHECK_INTERVAL_MS = 15 * 60 * 1000L

        /** Access asked for folders: read the games, write the save copies. */
        private const val TREE_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }

    private lateinit var settings: Settings
    private lateinit var library: RomLibrary
    private lateinit var folderButton: Button
    private lateinit var message: TextView
    private lateinit var saveWarning: TextView
    private lateinit var saveFolder: SaveFolder
    private lateinit var updateBanner: TextView
    private lateinit var updates: UpdateFlow
    private var update: UpdateInfo? = null
    private var updateCheckedAt = 0L
    private val adapter = GameAdapter()
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var scanGeneration = 0

    private val pad by lazy { (16 * resources.displayMetrics.density).toInt() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        library = RomLibrary(this)
        saveFolder = SaveFolder(this)
        updates = UpdateFlow(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, 0)
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 26f
            setTextColor(Color.WHITE)
        })

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, pad / 2, 0, pad / 2)
        }
        folderButton = Button(this).apply {
            isAllCaps = false
            setOnClickListener { openFolderPicker() }
        }
        buttons.addView(folderButton, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        buttons.addView(Button(this).apply {
            isAllCaps = false
            text = getString(R.string.open_rom)
            setOnClickListener { openRomPicker() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        buttons.addView(Button(this).apply {
            text = "⚙"
            contentDescription = getString(R.string.settings)
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(buttons)

        updateBanner = banner(Color.rgb(0x10, 0x55, 0x30)) { update?.let(updates::propose) }
        root.addView(updateBanner, bannerParams())
        saveWarning = banner(Color.rgb(0x70, 0x30, 0x10)) { protectSaves() }
        saveWarning.text = getString(R.string.save_warning)
        root.addView(saveWarning, bannerParams())

        message = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.LTGRAY)
            setPadding(0, pad / 2, 0, pad / 2)
        }
        root.addView(message)

        val list = ListView(this).apply {
            adapter = this@MainActivity.adapter
            divider = null
            setOnItemClickListener { _, _, position, _ -> this@MainActivity.adapter.rows[position].game?.let(::launch) }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(TextView(this).apply {
            text = getString(R.string.about)
            textSize = 11f
            setTextColor(Color.GRAY)
            setPadding(0, pad / 2, 0, pad / 2)
        })
        setContentView(root)
    }

    private fun banner(color: Int, onClick: () -> Unit) = TextView(this).apply {
        textSize = 14f
        setTextColor(Color.WHITE)
        setPadding(pad / 2, pad / 2, pad / 2, pad / 2)
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = pad / 2f
        }
        visibility = View.GONE
        setOnClickListener { onClick() }
    }

    private fun bannerParams() =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = pad / 2 }

    override fun onResume() {
        super.onResume()
        refresh()
        checkForUpdate()
    }

    /** Shows the banner if a newer version is out. Silent without internet. */
    private fun checkForUpdate() {
        if (!settings.checkUpdates) {
            update = null
            updateBanner.visibility = View.GONE
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (updateCheckedAt != 0L && now - updateCheckedAt < UPDATE_CHECK_INTERVAL_MS) return
        updateCheckedAt = now
        updates.check(failed = { updateCheckedAt = 0L }) { info ->
            update = info
            updateBanner.visibility = if (info != null) View.VISIBLE else View.GONE
            info?.let { updateBanner.text = getString(R.string.update_banner, it.versionName) }
        }
    }

    override fun onDestroy() {
        updates.onDestroy()
        worker.shutdownNow()
        super.onDestroy()
    }

    // ---- Library ----

    private fun hasAccess(uri: Uri): Boolean =
        contentResolver.persistedUriPermissions.any { it.isReadPermission && (it.uri == uri || isInside(uri, it.uri)) }

    // A file found in the chosen folder is covered by the folder's permission.
    private fun isInside(uri: Uri, tree: Uri) =
        uri.authority == tree.authority && uri.toString().startsWith(tree.toString() + "/document/")

    private fun refresh() {
        saveWarning.visibility = if (saveFolder.kind == SaveFolder.Kind.NONE) View.VISIBLE else View.GONE
        // Keep the copy of the saves outside the app up to date (also brings
        // them back after a reinstall, and moves the old ones there once).
        worker.execute { saveFolder.syncAll() }

        val folder = settings.romFolder?.takeIf(::hasAccess)
        folderButton.text = getString(if (folder == null) R.string.choose_folder else R.string.change_folder)
        val recents = settings.recentGames.filter { hasAccess(it.uri) }

        if (folder == null && recents.isEmpty()) {
            message.text = getString(R.string.intro)
            message.visibility = View.VISIBLE
            adapter.setGames(emptyList(), emptyList())
            return
        }
        message.visibility = if (folder != null) View.VISIBLE else View.GONE
        message.text = getString(R.string.library_loading)

        val generation = ++scanGeneration
        worker.execute {
            val folderGames = folder?.let(library::scan).orEmpty()
            val byUri = folderGames.associateBy { it.uri }
            val recentGames = recents.map { r ->
                (byUri[r.uri] ?: Game(r.uri, r.name, 0, 0)).also { playedAt[r.uri] = r.playedAt }
            }
            ui.post {
                if (generation != scanGeneration) return@post
                adapter.setGames(recentGames, folderGames)
                if (folder != null && folderGames.isEmpty()) {
                    message.text = getString(R.string.library_empty)
                } else {
                    message.visibility = View.GONE
                }
            }
            // Titles and icons, a few at a time.
            var pending = 0
            for (game in (recentGames + folderGames).distinctBy { it.uri }) {
                if (generation != scanGeneration) return@execute
                library.loadInfo(game)
                if (++pending >= 4) {
                    pending = 0
                    ui.post { adapter.notifyDataSetChanged() }
                }
            }
            ui.post { adapter.notifyDataSetChanged() }
        }
    }

    private val playedAt = java.util.concurrent.ConcurrentHashMap<Uri, Long>()

    private fun launch(game: Game) {
        val ok = try {
            contentResolver.openFileDescriptor(game.uri, "r")?.use { true } ?: false
        } catch (_: Exception) {
            false
        }
        if (!ok) {
            Toast.makeText(this, R.string.cannot_open, Toast.LENGTH_LONG).show()
            settings.removeRecentGame(game.uri)
            refresh()
            return
        }
        settings.addRecentGame(game.uri, game.fileName)
        startActivity(Intent(this, EmulatorActivity::class.java).apply {
            putExtra(EmulatorActivity.EXTRA_ROM_URI, game.uri)
            putExtra(EmulatorActivity.EXTRA_ROM_NAME, game.fileName)
        })
    }

    // ---- Pickers ----

    private fun openFolderPicker(request: Int = REQUEST_OPEN_FOLDER, initial: Uri? = null) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(TREE_FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            initial?.let { putExtra(DocumentsContract.EXTRA_INITIAL_URI, it) }
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, request)
    }

    /**
     * Saves only live in the app's folder: ask for a folder to keep a copy
     * in. With a game folder (picked when the app could only read it), simply
     * pick it again; otherwise any folder.
     */
    private fun protectSaves() {
        val games = settings.romFolder
        if (games != null) {
            Toast.makeText(this, R.string.save_warning_pick_games, Toast.LENGTH_LONG).show()
            openFolderPicker(REQUEST_OPEN_FOLDER, DocumentsContract.buildDocumentUriUsingTree(games, DocumentsContract.getTreeDocumentId(games)))
        } else {
            Toast.makeText(this, R.string.save_warning_pick_any, Toast.LENGTH_LONG).show()
            openFolderPicker(REQUEST_SAVE_FOLDER)
        }
    }

    private fun openRomPicker() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // .nds files have no standard MIME type: accept anything.
            type = "*/*"
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, REQUEST_OPEN_ROM)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (updates.onActivityResult(requestCode)) return
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return

        // Keep access after a reboot. Folders: also write, for the save copies.
        val isTree = requestCode != REQUEST_OPEN_ROM
        try {
            contentResolver.takePersistableUriPermission(uri, if (isTree) TREE_FLAGS else Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
        }

        when (requestCode) {
            REQUEST_OPEN_FOLDER -> {
                // Give back the previous folder's permission (Android limits how many we keep).
                settings.romFolder?.takeIf { it != uri && it != settings.saveFolder }?.let(::release)
                settings.romFolder = uri
                refresh()
            }
            REQUEST_SAVE_FOLDER -> {
                settings.saveFolder?.takeIf { it != uri && it != settings.romFolder }?.let(::release)
                settings.saveFolder = uri
                refresh()
            }
            REQUEST_OPEN_ROM -> {
                val name = displayName(uri) ?: "game.nds"
                launch(Game(uri, name, 0, 0))
            }
        }
    }

    private fun release(old: Uri) {
        try {
            contentResolver.releasePersistableUriPermission(old, TREE_FLAGS)
        } catch (_: SecurityException) {
            try {
                contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
            }
        }
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    // ---- List ----

    private class Row(val header: String?, val game: Game?)

    private inner class GameAdapter : BaseAdapter() {
        var rows: List<Row> = emptyList()

        fun setGames(recent: List<Game>, all: List<Game>) {
            val r = mutableListOf<Row>()
            if (recent.isNotEmpty()) {
                r += Row(getString(R.string.library_recent), null)
                recent.take(5).forEach { r += Row(null, it) }
            }
            if (all.isNotEmpty()) {
                if (recent.isNotEmpty()) r += Row(getString(R.string.library_all), null)
                all.forEach { r += Row(null, it) }
            }
            rows = r
            notifyDataSetChanged()
        }

        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (rows[position].game == null) 0 else 1
        override fun isEnabled(position: Int) = rows[position].game != null

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = rows[position]
            if (row.game == null) {
                val tv = convertView as? TextView ?: TextView(this@MainActivity).apply {
                    textSize = 13f
                    isAllCaps = true
                    setTextColor(Color.rgb(0xFF, 0x60, 0x70))
                    setPadding(0, pad, 0, pad / 3)
                }
                tv.text = row.header
                return tv
            }
            val holder = (convertView?.tag as? GameRowViews) ?: GameRowViews()
            holder.bind(row.game)
            return holder.view
        }
    }

    private inner class GameRowViews {
        val icon = ImageView(this@MainActivity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = GradientDrawable().apply {
                setColor(Color.rgb(0x2A, 0x2A, 0x2E))
                cornerRadius = pad / 3f
            }
        }
        val title = TextView(this@MainActivity).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 2
        }
        val subtitle = TextView(this@MainActivity).apply {
            textSize = 12f
            setTextColor(Color.GRAY)
            maxLines = 1
        }
        val view = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, pad / 2, 0, pad / 2)
            val size = pad * 4
            addView(icon, LinearLayout.LayoutParams(size, size))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, 0, 0, 0)
                addView(title)
                addView(subtitle)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tag = this@GameRowViews
        }

        fun bind(game: Game) {
            title.text = game.displayTitle
            // Keep the icon's pixels sharp when scaled up.
            icon.setImageDrawable(game.icon?.let { BitmapDrawable(resources, it).apply { isFilterBitmap = false } })
            val played = playedAt[game.uri]?.takeIf { it > 0 }
            subtitle.text = listOfNotNull(
                game.publisher,
                played?.let { DateUtils.getRelativeTimeSpanString(it).toString() },
                game.fileName,
            ).joinToString(" · ")
        }
    }
}

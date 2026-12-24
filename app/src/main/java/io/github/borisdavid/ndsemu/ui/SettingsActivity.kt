/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.SaveBackup
import io.github.borisdavid.ndsemu.core.SaveFolder
import io.github.borisdavid.ndsemu.core.Settings
import io.github.borisdavid.ndsemu.update.UpdateInstaller

/** All the app's settings, on one scrolling page. Changes are saved immediately. */
class SettingsActivity : Activity() {

    companion object {
        /** Set when opened from a running game: importing saves is then not offered. */
        const val EXTRA_FROM_GAME = "from_game"

        private const val REQUEST_SAVE_FOLDER = 1
        private const val REQUEST_EXPORT = 2
        private const val REQUEST_IMPORT = 3
        private const val TREE_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }

    private lateinit var saveFolder: SaveFolder
    private lateinit var updates: UpdateFlow
    private var saveFolderRow: TwoLineRow? = null

    private lateinit var settings: Settings
    private lateinit var list: LinearLayout
    private val pad by lazy { (16 * resources.displayMetrics.density).toInt() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad * 2)
        }
        setContentView(ScrollView(this).apply { addView(list) })

        title(getString(R.string.settings))
        saveFolder = SaveFolder(this)
        updates = UpdateFlow(this)
        savesSection()

        section(R.string.settings_screens)
        choice(R.string.settings_layout_portrait, LayoutMode.entries.map { it.label },
            { settings.layoutPortrait.ordinal }, { settings.layoutPortrait = LayoutMode.entries[it] })
        choice(R.string.settings_layout_landscape, LayoutMode.entries.map { it.label },
            { settings.layoutLandscape.ordinal }, { settings.layoutLandscape = LayoutMode.entries[it] })
        check(R.string.settings_swap, { settings.swapScreens }, { settings.swapScreens = it })
        choice(R.string.settings_orientation, listOf("Suivre le téléphone", "Toujours en portrait", "Toujours en paysage"),
            { settings.orientation }, { settings.orientation = it })
        check(R.string.settings_smooth, { settings.smoothScreens }, { settings.smoothScreens = it })
        check(R.string.settings_show_fps, { settings.showFps }, { settings.showFps = it })

        section(R.string.settings_controls)
        slider(R.string.settings_opacity, 0, 100, { settings.controlsOpacity }, { settings.controlsOpacity = it }) { "$it %" }
        slider(R.string.settings_size, 60, 150, { settings.controlsSize }, { settings.controlsSize = it }) { "$it %" }
        check(R.string.settings_haptics, { settings.haptics }, { settings.haptics = it })
        label(R.string.settings_layout_hint)
        list.addView(Button(this).apply {
            text = getString(R.string.settings_reset_layout)
            setOnClickListener {
                settings.setCustomLayout(true, CustomLayout())
                settings.setCustomLayout(false, CustomLayout())
                settings.controlsHidden = false
                Toast.makeText(this@SettingsActivity, R.string.settings_layout_reset_done, Toast.LENGTH_SHORT).show()
            }
        })

        section(R.string.settings_gamepad)
        check(R.string.settings_hide_gamepad, { settings.hideControlsWithGamepad }, { settings.hideControlsWithGamepad = it })
        list.addView(Button(this).apply {
            text = getString(R.string.settings_configure_gamepad)
            setOnClickListener { startActivity(Intent(this@SettingsActivity, GamepadActivity::class.java)) }
        })

        section(R.string.settings_online)
        label(R.string.settings_server)
        list.addView(EditText(this).apply {
            setText(settings.serverUrl)
            hint = "mon-relais.exemple.workers.dev"
            setHintTextColor(Color.GRAY)
            setTextColor(Color.WHITE)
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    settings.serverUrl = s?.toString().orEmpty()
                }
            })
        })
        val timeouts = listOf(60, 120, 250)
        choice(R.string.settings_net_timeout,
            listOf("Courte (60 ms) : bonne connexion", "Normale (120 ms)", "Longue (250 ms) : connexion lente"),
            { timeouts.indexOf(settings.netTimeoutMs).coerceAtLeast(0) }, { settings.netTimeoutMs = timeouts[it] })
        note(R.string.settings_online_note)
        check(R.string.settings_fast_sync, { settings.fastSync }, { settings.fastSync = it })
        note(R.string.settings_fast_sync_note)

        section(R.string.settings_emulation)
        val speeds = listOf(2, 3, 4, 0)
        choice(R.string.settings_ff_speed, speeds.map { if (it == 0) "Maximum" else "×$it" },
            { speeds.indexOf(settings.fastForwardSpeed).coerceAtLeast(0) }, { settings.fastForwardSpeed = speeds[it] })
        choice(R.string.settings_background,
            listOf("Seulement en jeu à plusieurs", "Toujours", "Jamais (pause)"),
            { settings.backgroundMode }, { settings.backgroundMode = it })
        note(R.string.settings_background_note)
        check(R.string.settings_jit, { settings.useJit }, { settings.useJit = it })
        check(R.string.settings_threaded_3d, { settings.threaded3D }, { settings.threaded3D = it })
        check(R.string.settings_frame_skip, { settings.frameSkip }, { settings.frameSkip = it })
        label(R.string.settings_nickname)
        list.addView(EditText(this).apply {
            setText(settings.nickname)
            setTextColor(Color.WHITE)
            isSingleLine = true
            // The DS allows 10 characters.
            filters = arrayOf(InputFilter.LengthFilter(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val name = s?.toString()?.trim().orEmpty()
                    if (name.isNotEmpty()) settings.nickname = name
                }
            })
        })
        note(R.string.settings_restart_note)
        updateSection()
    }

    override fun onDestroy() {
        updates.onDestroy()
        super.onDestroy()
    }

    // ---- App update ----

    private fun updateSection() {
        section(R.string.update_section)
        label(getString(R.string.update_installed, UpdateInstaller.installedVersionName(this)))
        check(R.string.update_auto_check, { settings.checkUpdates }, { settings.checkUpdates = it })
        // Installing closes the app, and the game with it.
        val fromGame = intent.getBooleanExtra(EXTRA_FROM_GAME, false)
        list.addView(Button(this).apply {
            text = getString(R.string.update_check)
            isEnabled = !fromGame
            setOnClickListener {
                isEnabled = false
                text = getString(R.string.update_checking)
                fun restore() {
                    isEnabled = true
                    text = getString(R.string.update_check)
                }
                updates.check(failed = {
                    restore()
                    Toast.makeText(this@SettingsActivity, R.string.update_check_failed, Toast.LENGTH_LONG).show()
                }) { info ->
                    restore()
                    if (info != null) updates.propose(info)
                    else Toast.makeText(this@SettingsActivity, R.string.update_none, Toast.LENGTH_LONG).show()
                }
            }
        })
        if (fromGame) note(R.string.update_note_in_game)
    }

    // ---- Saves ----

    private fun savesSection() {
        section(R.string.settings_saves)
        val row = TwoLineRow(getString(R.string.saves_folder))
        saveFolderRow = row
        updateSaveFolderRow()
        row.view.setOnClickListener {
            val options = mutableListOf(getString(R.string.saves_folder_choose))
            if (settings.saveFolder != null) options += getString(R.string.saves_folder_use_games)
            AlertDialog.Builder(this)
                .setTitle(R.string.saves_folder)
                .setItems(options.toTypedArray()) { _, which ->
                    if (which == 0) {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                            .addFlags(TREE_FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQUEST_SAVE_FOLDER)
                    } else {
                        settings.saveFolder?.takeIf { it != settings.romFolder }?.let(::release)
                        settings.saveFolder = null
                        updateSaveFolderRow()
                        syncNow()
                    }
                }
                .show()
        }
        list.addView(row.view)

        list.addView(Button(this).apply {
            text = getString(R.string.saves_export)
            setOnClickListener {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/zip"
                    putExtra(Intent.EXTRA_TITLE, SaveBackup.defaultFileName())
                }
                @Suppress("DEPRECATION")
                startActivityForResult(intent, REQUEST_EXPORT)
            }
        })
        val fromGame = intent.getBooleanExtra(EXTRA_FROM_GAME, false)
        list.addView(Button(this).apply {
            text = getString(R.string.saves_import)
            isEnabled = !fromGame
            setOnClickListener {
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle(R.string.saves_import)
                    .setMessage(R.string.saves_import_confirm)
                    .setPositiveButton(R.string.saves_import_go) { _, _ ->
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            // Some file managers don't tag .zip files: accept anything.
                            type = "*/*"
                            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/octet-stream", "*/*"))
                        }
                        @Suppress("DEPRECATION")
                        startActivityForResult(intent, REQUEST_IMPORT)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        })
        note(if (fromGame) R.string.saves_note_in_game else R.string.saves_note)
        val minutes = listOf(0, 2, 5, 10)
        choice(R.string.settings_auto_save, minutes.map { if (it == 0) "Jamais" else "Toutes les $it minutes" },
            { minutes.indexOf(settings.autoSaveMinutes).coerceAtLeast(0) }, { settings.autoSaveMinutes = minutes[it] })
        note(R.string.settings_auto_save_note)
    }

    private fun updateSaveFolderRow() {
        val row = saveFolderRow ?: return
        row.value.text = when (saveFolder.kind) {
            SaveFolder.Kind.CHOSEN -> getString(R.string.saves_folder_chosen, folderName(settings.saveFolder))
            SaveFolder.Kind.IN_GAME_FOLDER -> getString(R.string.saves_folder_in_games, SaveFolder.DEFAULT_NAME)
            SaveFolder.Kind.NONE -> getString(R.string.saves_folder_none)
        }
    }

    private fun folderName(tree: Uri?): String {
        tree ?: return ""
        // "primary:Jeux/DS" -> "Jeux/DS"
        return DocumentsContract.getTreeDocumentId(tree).substringAfter(':').ifEmpty { "/" }
    }

    private fun release(old: Uri) {
        try {
            contentResolver.releasePersistableUriPermission(old, TREE_FLAGS)
        } catch (_: SecurityException) {
        }
    }

    /** Runs [work] away from the screen, then shows its message. */
    private fun background(work: () -> String) {
        Thread({
            val message = try {
                work()
            } catch (e: Exception) {
                getString(R.string.saves_error, e.message ?: e.toString())
            }
            runOnUiThread {
                updateSaveFolderRow()
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }, "Saves").start()
    }

    private fun syncNow() = background {
        val n = saveFolder.syncAll()
        if (n < 0) getString(R.string.saves_sync_failed) else getString(R.string.saves_synced, n)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (updates.onActivityResult(requestCode)) return
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQUEST_SAVE_FOLDER -> {
                try {
                    contentResolver.takePersistableUriPermission(uri, TREE_FLAGS)
                } catch (_: SecurityException) {
                    Toast.makeText(this, R.string.saves_folder_no_write, Toast.LENGTH_LONG).show()
                    return
                }
                settings.saveFolder?.takeIf { it != uri && it != settings.romFolder }?.let(::release)
                settings.saveFolder = uri
                updateSaveFolderRow()
                syncNow()
            }
            REQUEST_EXPORT -> background {
                // Pick up anything newer from the save folder first.
                saveFolder.syncAll()
                getString(R.string.saves_exported, SaveBackup.export(this, uri))
            }
            REQUEST_IMPORT -> background {
                val n = SaveBackup.import(this, uri)
                saveFolder.syncAll()
                if (n == 0) getString(R.string.saves_import_empty) else getString(R.string.saves_imported, n)
            }
        }
    }

    private fun title(text: String) = list.addView(TextView(this).apply {
        this.text = text
        textSize = 24f
        setTextColor(Color.WHITE)
    })

    private fun section(res: Int) = list.addView(TextView(this).apply {
        text = getString(res)
        textSize = 14f
        isAllCaps = true
        setTextColor(Color.rgb(0xFF, 0x60, 0x70))
        setPadding(0, pad * 3 / 2, 0, pad / 2)
    })

    private fun label(res: Int) = label(getString(res))

    private fun label(value: String) = list.addView(TextView(this).apply {
        text = value
        textSize = 16f
        setTextColor(Color.WHITE)
        setPadding(0, pad / 2, 0, 0)
    })

    private fun note(res: Int) = list.addView(TextView(this).apply {
        text = getString(res)
        textSize = 12f
        setTextColor(Color.GRAY)
        setPadding(0, pad, 0, 0)
    })

    private fun check(res: Int, get: () -> Boolean, set: (Boolean) -> Unit) = list.addView(CheckBox(this).apply {
        text = getString(res)
        textSize = 16f
        setTextColor(Color.WHITE)
        isChecked = get()
        setOnCheckedChangeListener { _, checked -> set(checked) }
        setPadding(pad / 2, pad / 2, 0, pad / 2)
    })

    /** A row showing the current value; tapping it opens the list of choices. */
    private fun choice(res: Int, options: List<String>, get: () -> Int, set: (Int) -> Unit) {
        val row = TwoLineRow(getString(res))
        row.value.text = options.getOrElse(get()) { options[0] }
        row.view.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(res)
                .setSingleChoiceItems(options.toTypedArray(), get()) { d, which ->
                    set(which)
                    row.value.text = options[which]
                    d.dismiss()
                }
                .show()
        }
        list.addView(row.view)
    }

    private fun slider(res: Int, min: Int, max: Int, get: () -> Int, set: (Int) -> Unit, format: (Int) -> String) {
        val row = TwoLineRow(getString(res))
        row.value.text = format(get())
        list.addView(row.view)
        list.addView(SeekBar(this).apply {
            this.max = max - min
            progress = get() - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    set(progress + min)
                    row.value.text = format(progress + min)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) {}
                override fun onStopTrackingTouch(bar: SeekBar?) {}
            })
        })
    }

    private inner class TwoLineRow(title: String) {
        val value = TextView(this@SettingsActivity).apply {
            textSize = 14f
            setTextColor(Color.LTGRAY)
        }
        val view: View = LinearLayout(this@SettingsActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(pad / 2, pad / 2, 0, pad / 2)
            addView(TextView(this@SettingsActivity).apply {
                text = title
                textSize = 16f
                setTextColor(Color.WHITE)
            })
            addView(value)
        }
    }
}

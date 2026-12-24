/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.Cheat
import io.github.borisdavid.ndsemu.core.CheatFile
import io.github.borisdavid.ndsemu.core.NativeCore
import io.github.borisdavid.ndsemu.core.SaveFiles
import io.github.borisdavid.ndsemu.core.Settings
import java.io.File
import java.io.IOException

/**
 * The Action Replay codes of the running game: add (paste), turn on or off,
 * change, delete. Every change is saved at once; the game reads the file again
 * when it comes back on screen.
 */
class CheatsActivity : Activity() {

    private lateinit var settings: Settings
    private lateinit var file: File
    private lateinit var rows: LinearLayout
    private var cheats = listOf<Cheat>()
    private val pad by lazy { (16 * resources.displayMetrics.density).toInt() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val romName = intent.getStringExtra(EmulatorActivity.EXTRA_ROM_NAME) ?: run { finish(); return }
        settings = Settings(this)
        file = SaveFiles.cheatsFile(this, romName)
        cheats = CheatFile.load(file)

        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad * 2)
        }
        list.addView(text(getString(R.string.cheats_title), 24f, Color.WHITE))
        list.addView(text(SaveFiles.baseName(romName), 16f, Color.LTGRAY))
        val gameId = text("", 16f, Color.LTGRAY).apply { visibility = View.GONE }
        list.addView(gameId)
        list.addView(text(getString(R.string.cheats_help), 14f, Color.GRAY).apply { setPadding(0, pad / 2, 0, pad / 2) })

        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(rows)
        list.addView(Button(this).apply {
            setText(R.string.cheats_add)
            setOnClickListener { edit(null) }
        })
        list.addView(CheckBox(this).apply {
            setText(R.string.cheats_multiplayer)
            textSize = 16f
            setTextColor(Color.WHITE)
            isChecked = settings.cheatsInMultiplayer
            setOnCheckedChangeListener { _, checked -> settings.cheatsInMultiplayer = checked }
        })
        list.addView(text(getString(R.string.cheats_multiplayer_note), 12f, Color.GRAY))
        setContentView(ScrollView(this).apply { addView(list) })
        refresh()

        intent.getParcelableExtra<Uri>(EmulatorActivity.EXTRA_ROM_URI)?.let { showGameId(it, gameId) }
    }

    private fun text(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    /** The 4-character code in the ROM header, which websites use to tell versions apart. */
    private fun showGameId(uri: Uri, view: TextView) {
        Thread {
            val id = try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val header = ByteArray(16)
                    var n = 0
                    while (n < header.size) {
                        val read = input.read(header, n, header.size - n)
                        if (read < 0) break
                        n += read
                    }
                    String(header, 12, 4, Charsets.US_ASCII).takeIf { s -> s.all { it in 'A'..'Z' || it in '0'..'9' } }
                }
            } catch (_: Exception) {
                null
            } ?: return@Thread
            val region = REGIONS[id.last()]
            runOnUiThread {
                view.text = if (region != null) getString(R.string.cheats_game_id_region, id, region)
                else getString(R.string.cheats_game_id, id)
                view.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun refresh() {
        rows.removeAllViews()
        if (cheats.isEmpty()) {
            rows.addView(text(getString(R.string.cheats_empty), 16f, Color.LTGRAY).apply { setPadding(0, pad, 0, pad) })
        }
        var group = cheats.firstOrNull()?.group
        cheats.forEachIndexed { i, cheat ->
            val g = cheat.group
            if (g != null && (i == 0 || g != group)) {
                rows.addView(text(g.name, 14f, Color.rgb(0xFF, 0x60, 0x70)).apply { setPadding(0, pad, 0, 0) })
            }
            group = g
            rows.addView(row(i, cheat))
        }
    }

    private fun row(index: Int, cheat: Cheat) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(
            CheckBox(this@CheatsActivity).apply {
                text = if (cheat.description.isEmpty()) cheat.name else "${cheat.name}\n${cheat.description}"
                textSize = 16f
                setTextColor(Color.WHITE)
                isChecked = cheat.enabled
                setPadding(pad / 2, pad / 2, 0, pad / 2)
                setOnCheckedChangeListener { _, checked -> setEnabled(index, checked) }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
        )
        addView(Button(this@CheatsActivity).apply {
            setText(R.string.cheats_edit)
            isAllCaps = false
            setOnClickListener { edit(index) }
        })
    }

    private fun setEnabled(index: Int, enabled: Boolean) {
        val group = cheats[index].group
        update(cheats.mapIndexed { i, c ->
            when {
                i == index -> c.with(enabled = enabled)
                // melonDS folders where only one code may be on.
                enabled && group?.onlyOne == true && c.group == group -> c.with(enabled = false)
                else -> c
            }
        })
    }

    private fun update(new: List<Cheat>) {
        try {
            CheatFile.save(file, new)
            cheats = new
        } catch (_: IOException) {
            Toast.makeText(this, R.string.cheats_write_error, Toast.LENGTH_LONG).show()
        }
        refresh()
    }

    /** Adds codes ([index] null) or changes one. */
    private fun edit(index: Int?) {
        val old = index?.let { cheats[it] }
        val name = EditText(this).apply {
            setHint(R.string.cheats_name)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(old?.name.orEmpty())
        }
        val code = EditText(this).apply {
            setHint(R.string.cheats_code_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            textSize = 14f
            gravity = Gravity.TOP
            minLines = 5
            setText(old?.codeText.orEmpty())
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(name)
            addView(code)
            if (old == null) addView(text(getString(R.string.cheats_paste_note), 12f, Color.GRAY))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (old == null) R.string.cheats_add else R.string.cheats_edit)
            .setView(ScrollView(this).apply { addView(content) })
            .setPositiveButton(R.string.cheats_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .apply { if (index != null) setNeutralButton(R.string.cheats_delete) { _, _ -> confirmDelete(index) } }
            .show()
        // Set here so that the dialog stays open, with its text, when the code is wrong.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                val typed = CheatFile.cleanName(name.text.toString())
                val entered = named(CheatFile.parsePasted(code.text.toString()), typed)
                entered.forEach(::check)
                update(
                    if (index == null || old == null) {
                        // Just added: meant to be used.
                        cheats + entered.map { it.with(enabled = true) }
                    } else {
                        // Extra codes pasted into an existing one follow it.
                        cheats.take(index) + old.with(entered[0].name, entered[0].code) +
                            entered.drop(1) + cheats.drop(index + 1)
                    },
                )
                dialog.dismiss()
            } catch (e: InvalidCode) {
                code.error = e.message
                code.requestFocus()
            } catch (e: CheatFile.PasteException) {
                code.error = message(e)
                code.requestFocus()
            }
        }
    }

    /** The name typed by the user goes to the first code; codes without any get a number. */
    private fun named(entered: List<Cheat>, typed: String): List<Cheat> {
        var number = cheats.size
        return entered.mapIndexed { i, c ->
            number++
            val own = CheatFile.cleanName(c.name)
            val chosen = if (i == 0 && typed.isNotEmpty()) typed else own
            c.with(name = chosen.ifEmpty { getString(R.string.cheats_default_name, number) })
        }
    }

    private class InvalidCode(message: String) : Exception(message)

    private fun check(cheat: Cheat) {
        val message = when (NativeCore.checkCheat(cheat.code)) {
            NativeCore.CHEAT_OK -> return
            NativeCore.CHEAT_INCOMPLETE -> R.string.cheats_error_incomplete
            NativeCore.CHEAT_UNSUPPORTED -> R.string.cheats_error_unsupported
            else -> R.string.cheats_error_heavy
        }
        throw InvalidCode(getString(message, cheat.name))
    }

    private fun message(e: CheatFile.PasteException) = when (e.error) {
        CheatFile.PasteError.NO_CODE -> getString(R.string.cheats_error_none)
        CheatFile.PasteError.BAD_LINE -> getString(R.string.cheats_error_line, e.detail)
        CheatFile.PasteError.PLACEHOLDER -> getString(R.string.cheats_error_placeholder, e.detail)
        CheatFile.PasteError.HALF_LINE -> getString(R.string.cheats_error_incomplete, e.detail)
    }

    private fun confirmDelete(index: Int) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.cheats_delete_confirm, cheats[index].name))
            .setPositiveButton(R.string.cheats_delete) { _, _ -> update(cheats.filterIndexed { i, _ -> i != index }) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private companion object {
        /** Last letter of the game code. */
        val REGIONS = mapOf(
            'P' to "Europe", 'E' to "USA", 'J' to "Japon", 'F' to "France", 'D' to "Allemagne",
            'S' to "Espagne", 'I' to "Italie", 'K' to "Corée",
        )
    }
}

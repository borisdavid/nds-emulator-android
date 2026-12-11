/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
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
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.Settings

/** All the app's settings, on one scrolling page. Changes are saved immediately. */
class SettingsActivity : Activity() {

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

        section(R.string.settings_emulation)
        val speeds = listOf(2, 3, 4, 0)
        choice(R.string.settings_ff_speed, speeds.map { if (it == 0) "Maximum" else "×$it" },
            { speeds.indexOf(settings.fastForwardSpeed).coerceAtLeast(0) }, { settings.fastForwardSpeed = speeds[it] })
        check(R.string.settings_jit, { settings.useJit }, { settings.useJit = it })
        check(R.string.settings_threaded_3d, { settings.threaded3D }, { settings.threaded3D = it })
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

    private fun label(res: Int) = list.addView(TextView(this).apply {
        text = getString(res)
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

/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.Settings

/** Home screen: pick a ROM (the user's own file), or resume the last one. */
class MainActivity : Activity() {

    companion object {
        private const val REQUEST_OPEN_ROM = 1
    }

    private lateinit var settings: Settings
    private lateinit var resumeButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = Settings(this)

        val pad = (24 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, pad * 2, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 28f
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = getString(R.string.intro)
            textSize = 15f
            setTextColor(Color.LTGRAY)
            setPadding(0, pad, 0, pad)
        })

        root.addView(Button(this).apply {
            text = getString(R.string.open_rom)
            setOnClickListener { openRomPicker() }
        })

        resumeButton = Button(this).apply {
            setOnClickListener {
                val uri = settings.lastRomUri ?: return@setOnClickListener
                launch(uri, settings.lastRomName ?: "game.nds")
            }
        }
        root.addView(resumeButton)

        root.addView(CheckBox(this).apply {
            text = getString(R.string.use_jit)
            setTextColor(Color.LTGRAY)
            isChecked = settings.useJit
            setOnCheckedChangeListener { _, checked -> settings.useJit = checked }
            setPadding(0, pad / 2, 0, pad / 2)
        })

        root.addView(TextView(this).apply {
            text = getString(R.string.about)
            textSize = 12f
            setTextColor(Color.GRAY)
            setPadding(0, pad, 0, 0)
        })

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val name = settings.lastRomName
        val hasLast = settings.lastRomUri != null && name != null &&
            contentResolver.persistedUriPermissions.any { it.uri == settings.lastRomUri }
        resumeButton.visibility = if (hasLast) Button.VISIBLE else Button.GONE
        if (hasLast) resumeButton.text = getString(R.string.resume_last, name)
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
        if (requestCode != REQUEST_OPEN_ROM || resultCode != RESULT_OK) return
        val uri = data?.data ?: return

        // Keep access to the file after a reboot, for "Reprendre".
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }

        val name = displayName(uri) ?: "game.nds"
        settings.lastRomUri = uri
        settings.lastRomName = name
        launch(uri, name)
    }

    private fun displayName(uri: Uri): String? =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private fun launch(uri: Uri, name: String) {
        startActivity(Intent(this, EmulatorActivity::class.java).apply {
            putExtra(EmulatorActivity.EXTRA_ROM_URI, uri)
            putExtra(EmulatorActivity.EXTRA_ROM_NAME, name)
        })
    }
}

/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.EmulationThread
import io.github.borisdavid.ndsemu.core.NativeCore
import io.github.borisdavid.ndsemu.core.Settings
import io.github.borisdavid.ndsemu.input.DsKey
import java.io.File

/** Full-screen game: the two DS screens, on-screen controls and gamepad input. */
class EmulatorActivity : Activity() {

    companion object {
        const val EXTRA_ROM_URI = "rom_uri"
        const val EXTRA_ROM_NAME = "rom_name"
    }

    private lateinit var screenView: ScreenView
    private lateinit var controlsView: ControlsView
    private lateinit var emulation: EmulationThread

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val romUri: Uri = intent.getParcelableExtra(EXTRA_ROM_URI) ?: run { finish(); return }
        val romName = intent.getStringExtra(EXTRA_ROM_NAME) ?: "game.nds"
        val settings = Settings(this)

        screenView = ScreenView(this)
        emulation = EmulationThread(
            createCore = {
                NativeCore.create(
                    dataDir = filesDir.absolutePath,
                    useJit = settings.useJit,
                    sampleRate = EmulationThread.SAMPLE_RATE,
                    macSuffix = settings.macSuffix,
                    nickname = settings.nickname,
                    language = 2, // French
                )
            },
            onFrame = screenView::drawFrame,
            onError = { message -> runOnUiThread { showError(message) } },
        )
        controlsView = ControlsView(
            this,
            onKeys = emulation::setVirtualKeys,
            onTouch = emulation::setTouch,
            onRelease = emulation::releaseTouch,
            onMenu = ::showMenu,
        )

        val root = object : FrameLayout(this) {
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                val layout = ScreenLayout(w, h)
                screenView.setScreenLayout(layout)
                controlsView.setScreenLayout(layout)
            }
        }
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(screenView, FrameLayout.LayoutParams(match, match))
        root.addView(controlsView, FrameLayout.LayoutParams(match, match))
        setContentView(root)
        hideSystemBars()

        // Open the ROM and load it on the emulation thread.
        val fd = try {
            contentResolver.openFileDescriptor(romUri, "r")?.detachFd()
        } catch (e: Exception) {
            null
        }
        if (fd == null) {
            showError("Impossible d'ouvrir le fichier. Choisis-le à nouveau depuis l'écran d'accueil.")
            return
        }
        val savePath = File(saveDirectory(), romName.substringBeforeLast('.') + ".sav").absolutePath
        emulation.post { core ->
            val error = core.loadRom(fd, romName, savePath)
            if (error != null) runOnUiThread { showError(error) }
        }
        emulation.start()
    }

    /** Saves go to Android/data/<app>/files/saves so they can be backed up by hand. */
    private fun saveDirectory(): File {
        val dir = File(getExternalFilesDir(null) ?: filesDir, "saves")
        dir.mkdirs()
        return dir
    }

    private fun hideSystemBars() {
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } ?: run {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        if (::emulation.isInitialized) emulation.setPaused(false)
    }

    override fun onPause() {
        // Pausing also writes the save file to disk.
        if (::emulation.isInitialized) emulation.setPaused(true)
        super.onPause()
    }

    override fun onDestroy() {
        if (::emulation.isInitialized) emulation.stopAndJoin()
        super.onDestroy()
    }

    private fun showMenu() {
        emulation.setPaused(true)
        AlertDialog.Builder(this)
            .setItems(arrayOf(getString(R.string.menu_reset), getString(R.string.menu_quit))) { _, which ->
                when (which) {
                    0 -> emulation.post { it.reset() }
                    1 -> finish()
                }
            }
            .setOnDismissListener { if (!isFinishing) emulation.setPaused(false) }
            .show()
    }

    private fun showError(message: String) {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle(R.string.error_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok) { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    // ---- Physical controls (Bluetooth / USB gamepads, keyboards) ----

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_BUTTON_MODE) {
            if (event.repeatCount == 0) showMenu()
            return true
        }
        val key = DsKey.fromKeyCode(keyCode) ?: return super.onKeyDown(keyCode, event)
        emulation.setHardwareKey(key.bit, true)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        val key = DsKey.fromKeyCode(keyCode) ?: return super.onKeyUp(keyCode, event)
        emulation.setHardwareKey(key.bit, false)
        return true
    }
}

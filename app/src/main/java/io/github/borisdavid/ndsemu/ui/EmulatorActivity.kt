/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.EmulationThread
import io.github.borisdavid.ndsemu.core.NativeCore
import io.github.borisdavid.ndsemu.core.SaveStates
import io.github.borisdavid.ndsemu.core.Settings
import io.github.borisdavid.ndsemu.input.Binding
import io.github.borisdavid.ndsemu.input.DsKey
import io.github.borisdavid.ndsemu.input.Hotkey
import io.github.borisdavid.ndsemu.input.InputMap
import io.github.borisdavid.ndsemu.net.OnlineSession
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

/** Full-screen game: the two DS screens, on-screen controls and gamepad input. */
class EmulatorActivity : Activity() {

    companion object {
        const val EXTRA_ROM_URI = "rom_uri"
        const val EXTRA_ROM_NAME = "rom_name"
        private const val QUICK_SLOT = 1
    }

    private lateinit var settings: Settings
    private lateinit var screenView: ScreenView
    private lateinit var controlsView: ControlsView
    private lateinit var emulation: EmulationThread
    private lateinit var states: SaveStates
    private lateinit var inputMap: InputMap

    private lateinit var gameTitle: String
    private var online: OnlineSession? = null

    private var viewWidth = 0
    private var viewHeight = 0
    private var romLoaded = false
    private var menuOpen = false

    // Fast-forward: toggled by the on-screen button, or held on a gamepad.
    private var fastForwardToggled = false
    private var fastForwardHeld = false
    private var lastFps = 0

    // Analog triggers reported as axes, turned into L2/R2 presses.
    private var leftTriggerDown = false
    private var rightTriggerDown = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val romUri: Uri = intent.getParcelableExtra(EXTRA_ROM_URI) ?: run { finish(); return }
        val romName = intent.getStringExtra(EXTRA_ROM_NAME) ?: "game.nds"
        settings = Settings(this)
        states = SaveStates(this, romName)
        gameTitle = romName.substringBeforeLast('.')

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
                    threaded3D = settings.threaded3D,
                )
            },
            onFrame = screenView::drawFrame,
            onError = { message -> runOnUiThread { showError(message) } },
            onFps = { fps -> runOnUiThread { lastFps = fps; updateStatus() } },
        )
        controlsView = ControlsView(
            this,
            onKeys = emulation::setVirtualKeys,
            onTouch = emulation::setTouch,
            onRelease = emulation::releaseTouch,
            onMenu = ::showMenu,
            onFastForward = { fastForwardToggled = !fastForwardToggled; updateSpeed() },
        )

        val root = object : FrameLayout(this) {
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                viewWidth = w
                viewHeight = h
                applyLayout()
            }
        }
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(screenView, FrameLayout.LayoutParams(match, match))
        root.addView(controlsView, FrameLayout.LayoutParams(match, match))
        setContentView(root)
        hideSystemBars()
        applySettings()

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
            runOnUiThread {
                if (error != null) {
                    showError(error)
                } else {
                    romLoaded = true
                    offerResume()
                }
            }
        }
        emulation.start()
    }

    /** Saves go to Android/data/<app>/files/saves so they can be backed up by hand. */
    private fun saveDirectory(): File {
        val dir = File(getExternalFilesDir(null) ?: filesDir, "saves")
        dir.mkdirs()
        return dir
    }

    // ---- Settings and screen layout ----

    /** (Re)reads everything the settings screen can change. */
    private fun applySettings() {
        inputMap = settings.inputMap
        screenView.smooth = settings.smoothScreens
        controlsView.opacity = settings.controlsOpacity
        controlsView.sizeScale = settings.controlsSize / 100f
        controlsView.haptics = settings.haptics
        requestedOrientation = when (settings.orientation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        online?.setTimeoutMs(settings.netTimeoutMs)
        updateSpeed()
        applyLayout()
    }

    private fun applyLayout() {
        if (viewWidth == 0 || viewHeight == 0) return
        val mode = if (viewHeight >= viewWidth) settings.layoutPortrait else settings.layoutLandscape
        val layout = ScreenLayout(viewWidth, viewHeight, mode, settings.swapScreens)
        screenView.setScreenLayout(layout)
        controlsView.setScreenLayout(layout)
    }

    private fun swapScreens() {
        settings.swapScreens = !settings.swapScreens
        applyLayout()
    }

    private fun updateSpeed() {
        val ff = fastForwardToggled || fastForwardHeld
        emulation.speed = if (ff) settings.fastForwardSpeed else 1
        controlsView.fastForwardOn = ff
        updateStatus()
    }

    private fun updateStatus() {
        val speed = emulation.speed
        val parts = mutableListOf<String>()
        if (settings.showFps && lastFps > 0) parts += "$lastFps i/s"
        if (speed != 1) parts += if (speed == 0) "» max" else "» ×$speed"
        online?.let { parts += "En ligne ${it.code} · ${it.players.size.coerceAtLeast(1)} j." }
        controlsView.statusText = parts.takeIf { it.isNotEmpty() }?.joinToString("  ")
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

    // ---- Lifecycle ----

    override fun onResume() {
        super.onResume()
        if (!::emulation.isInitialized) return
        // Coming back from the settings screen.
        applySettings()
        if (!menuOpen) emulation.setPaused(false)
    }

    override fun onPause() {
        // Pausing also writes the save file to disk.
        if (::emulation.isInitialized) emulation.setPaused(true)
        super.onPause()
    }

    override fun onStop() {
        // Leaving the game (home button, quit, phone call...): keep a snapshot
        // to resume exactly here next time.
        if (::emulation.isInitialized && romLoaded) {
            val path = states.autoFile.absolutePath
            emulation.post { it.saveState(path) }
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (::emulation.isInitialized) {
            leaveOnline()
            emulation.stopAndJoin()
        }
        super.onDestroy()
    }

    // ---- Save states ----

    private fun offerResume() {
        val auto = states.autoFile
        if (!auto.exists()) return
        pauseForDialog()
        AlertDialog.Builder(this)
            .setTitle(R.string.resume_title)
            .setMessage(getString(R.string.resume_message, formatDate(auto.lastModified())))
            .setPositiveButton(R.string.resume_yes) { _, _ -> loadState(auto, quiet = true) }
            .setNegativeButton(R.string.resume_no, null)
            .setOnDismissListener { resumeAfterDialog() }
            .show()
    }

    private fun saveState(slot: Int) {
        val path = states.slotFile(slot).absolutePath
        emulation.post { core ->
            val error = core.saveState(path)
            runOnUiThread { toast(error ?: getString(R.string.state_saved, slot)) }
        }
    }

    private fun loadState(file: File, quiet: Boolean = false) {
        val path = file.absolutePath
        emulation.post { core ->
            val error = core.loadState(path)
            runOnUiThread {
                if (error != null) toast(error) else if (!quiet) toast(getString(R.string.state_loaded))
            }
        }
    }

    private fun showStateSlots(save: Boolean) {
        pauseForDialog()
        val slots = (1..SaveStates.SLOTS).toList()
        val labels = slots.map { slot ->
            val f = states.slotFile(slot)
            val what = if (f.exists()) formatDate(f.lastModified()) else getString(R.string.state_empty)
            val quick = if (slot == QUICK_SLOT) " " + getString(R.string.state_quick) else ""
            getString(R.string.state_slot, slot) + quick + " — " + what
        }.toMutableList()
        val auto = states.autoFile
        if (!save && auto.exists()) {
            labels += getString(R.string.state_auto) + " — " + formatDate(auto.lastModified())
        }
        AlertDialog.Builder(this)
            .setTitle(if (save) R.string.menu_save_state else R.string.menu_load_state)
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    save -> saveState(slots[which])
                    which < slots.size -> loadState(states.slotFile(slots[which]))
                    else -> loadState(auto)
                }
            }
            .setOnDismissListener { resumeAfterDialog() }
            .show()
    }

    private fun formatDate(millis: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(millis))

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    // ---- Menu ----

    private fun pauseForDialog() {
        menuOpen = true
        emulation.setPaused(true)
    }

    private fun resumeAfterDialog() {
        menuOpen = false
        if (!isFinishing) emulation.setPaused(false)
    }

    private fun showMenu() {
        if (menuOpen) return
        pauseForDialog()
        val items = listOf<Pair<Int, () -> Unit>>(
            R.string.menu_resume to {},
            R.string.menu_save_state to { showStateSlots(save = true) },
            R.string.menu_load_state to { showStateSlots(save = false) },
            R.string.menu_online to ::showOnline,
            R.string.menu_layout to ::showLayoutChoice,
            R.string.menu_swap to ::swapScreens,
            R.string.menu_settings to { startActivity(Intent(this, SettingsActivity::class.java)) },
            R.string.menu_reset to { emulation.post { it.reset() } },
            R.string.menu_quit to ::finish,
        )
        // Each action runs after the menu is closed (and the game resumed),
        // so a follow-up dialog can pause it again.
        var chosen: (() -> Unit)? = null
        AlertDialog.Builder(this)
            .setItems(items.map { getString(it.first) }.toTypedArray()) { _, which -> chosen = items[which].second }
            .setOnDismissListener {
                resumeAfterDialog()
                chosen?.invoke()
            }
            .show()
    }

    private fun showLayoutChoice() {
        pauseForDialog()
        val portrait = viewHeight >= viewWidth
        val current = if (portrait) settings.layoutPortrait else settings.layoutLandscape
        val modes = LayoutMode.entries
        AlertDialog.Builder(this)
            .setTitle(if (portrait) R.string.layout_title_portrait else R.string.layout_title_landscape)
            .setSingleChoiceItems(modes.map { it.label }.toTypedArray(), modes.indexOf(current)) { d, which ->
                if (portrait) settings.layoutPortrait = modes[which] else settings.layoutLandscape = modes[which]
                applyLayout()
                d.dismiss()
            }
            .setOnDismissListener { resumeAfterDialog() }
            .show()
    }

    // ---- Online play ----

    /** Shows a dialog while the game is paused; [then] runs once it is closed and the game resumed. */
    private fun dialog(build: AlertDialog.Builder.(choose: (() -> Unit) -> Unit) -> Unit) {
        pauseForDialog()
        var next: (() -> Unit)? = null
        AlertDialog.Builder(this)
            .apply { build { next = it } }
            .setOnDismissListener {
                resumeAfterDialog()
                next?.invoke()
            }
            .show()
    }

    private fun showOnline() {
        online?.let { showRoom(it); return }
        if (settings.serverUrl.isBlank()) {
            dialog { choose ->
                setTitle(R.string.online_title)
                setMessage(R.string.online_no_server)
                setPositiveButton(R.string.online_open_settings) { _, _ ->
                    choose { startActivity(Intent(this@EmulatorActivity, SettingsActivity::class.java)) }
                }
                setNegativeButton(R.string.online_close, null)
            }
            return
        }
        dialog { choose ->
            setTitle(R.string.online_title)
            setMessage(R.string.online_intro)
            setPositiveButton(R.string.online_create) { _, _ -> choose { joinRoom(OnlineSession.newRoomCode(), create = true) } }
            setNeutralButton(R.string.online_join) { _, _ -> choose(::askRoomCode) }
            setNegativeButton(R.string.online_close, null)
        }
    }

    private fun askRoomCode() {
        val input = EditText(this).apply {
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            filters = arrayOf(InputFilter.AllCaps(), InputFilter.LengthFilter(10))
            hint = "ABCDE"
        }
        val frame = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        dialog { choose ->
            setTitle(R.string.online_join_title)
            setView(frame)
            setPositiveButton(R.string.online_join_button) { _, _ ->
                val code = OnlineSession.normalizeCode(input.text.toString())
                choose { if (code == null) toast(getString(R.string.online_bad_code)) else joinRoom(code, create = false) }
            }
            setNegativeButton(android.R.string.cancel, null)
        }
    }

    private fun joinRoom(code: String, create: Boolean) {
        leaveOnline()
        var shown = false
        val session = OnlineSession(
            serverUrl = settings.serverUrl,
            code = code,
            create = create,
            nickname = settings.nickname,
            game = gameTitle,
            timeoutMs = settings.netTimeoutMs,
            listener = object : OnlineSession.Listener {
                private var known = emptyList<OnlineSession.Player>()

                override fun onPlayers(session: OnlineSession, players: List<OnlineSession.Player>) {
                    if (session !== online) return
                    if (!shown) {
                        // In the room: show the code to share and who is there.
                        shown = true
                        if (!isFinishing) showRoom(session)
                    } else {
                        players.filter { p -> known.none { it.id == p.id } }
                            .forEach { toast(getString(R.string.online_joined, it.name)) }
                        known.filter { p -> players.none { it.id == p.id } }
                            .forEach { toast(getString(R.string.online_player_left, it.name)) }
                    }
                    known = players
                    updateStatus()
                }

                override fun onClosed(session: OnlineSession, reason: String) {
                    if (session !== online) return
                    leaveOnline()
                    if (!isFinishing) {
                        dialog {
                            setTitle(R.string.online_lost)
                            setMessage(reason)
                            setPositiveButton(android.R.string.ok, null)
                        }
                    }
                }
            },
        )
        online = session
        emulation.post { it.attachRelay(session.relay) }
        toast(getString(R.string.online_connecting, code))
        updateStatus()
    }

    private fun leaveOnline() {
        val session = online ?: return
        online = null
        session.close()
        // Unplug from the emulator before freeing the native side.
        emulation.post { core ->
            core.attachRelay(null)
            session.relay.destroy()
        }
        updateStatus()
    }

    private fun showRoom(session: OnlineSession) {
        val text = StringBuilder()
        val players = session.players
        val wireless = session.relay.connectedMask
        text.append(getString(R.string.online_players)).append('\n')
        for (p in players) {
            text.append("• ").append(p.name)
            if (p.id == session.myId) text.append(' ').append(getString(R.string.online_you))
            if (wireless and (1 shl p.id) != 0) text.append(" — ").append(getString(R.string.online_wireless_on))
            if (p.game.isNotEmpty() && p.game != gameTitle) {
                text.append(" — ").append(getString(R.string.online_other_game, p.game))
            }
            text.append('\n')
        }
        if (players.size < 2) text.append('\n').append(getString(R.string.online_waiting, session.code)).append('\n')
        text.append('\n').append(getString(R.string.online_howto))

        dialog { choose ->
            setTitle(getString(R.string.online_room, session.code))
            setMessage(text)
            setPositiveButton(R.string.online_close, null)
            setNeutralButton(R.string.online_share) { _, _ ->
                choose {
                    val share = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, getString(R.string.online_share_text, session.code))
                    startActivity(Intent.createChooser(share, getString(R.string.online_share)))
                }
            }
            setNegativeButton(R.string.online_leave) { _, _ ->
                choose {
                    leaveOnline()
                    toast(getString(R.string.online_left))
                }
            }
        }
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

    private fun fromExternalDevice(event: KeyEvent): Boolean {
        val device = event.device ?: return false
        return !device.isVirtual && (event.source and (InputDevice.SOURCE_GAMEPAD or
            InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_DPAD or InputDevice.SOURCE_KEYBOARD)) != 0
    }

    private fun onGamepadUsed() {
        if (settings.hideControlsWithGamepad) controlsView.controlsVisible = false
    }

    /** Applies a button press or release. Returns false if the key does nothing. */
    private fun handleKey(keyCode: Int, down: Boolean, repeat: Boolean): Boolean {
        val binding = inputMap[keyCode] ?: return false
        when (binding) {
            is Binding.Ds -> emulation.setHardwareKey(binding.key.bit, down)
            is Binding.Action -> when (binding.hotkey) {
                Hotkey.FAST_FORWARD -> {
                    fastForwardHeld = down
                    updateSpeed()
                }
                else -> if (down && !repeat) runHotkey(binding.hotkey)
            }
        }
        return true
    }

    private fun runHotkey(hotkey: Hotkey) {
        when (hotkey) {
            Hotkey.QUICK_SAVE -> saveState(QUICK_SLOT)
            Hotkey.QUICK_LOAD -> loadState(states.slotFile(QUICK_SLOT))
            Hotkey.SWAP_SCREENS -> swapScreens()
            Hotkey.MENU -> showMenu()
            Hotkey.FAST_FORWARD -> {}
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.repeatCount == 0) showMenu()
            return true
        }
        if (!handleKey(keyCode, true, event.repeatCount > 0)) return super.onKeyDown(keyCode, event)
        if (fromExternalDevice(event)) onGamepadUsed()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) return true
        return handleKey(keyCode, false, false) || super.onKeyUp(keyCode, event)
    }

    /** Analog sticks, D-pads reported as a hat, and analog triggers. */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK ||
            event.action != MotionEvent.ACTION_MOVE
        ) {
            return super.onGenericMotionEvent(event)
        }
        val x = pick(event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_X))
        val y = pick(event.getAxisValue(MotionEvent.AXIS_HAT_Y), event.getAxisValue(MotionEvent.AXIS_Y))
        var mask = 0
        if (x < -0.5f) mask = mask or DsKey.LEFT.mask
        if (x > 0.5f) mask = mask or DsKey.RIGHT.mask
        if (y < -0.5f) mask = mask or DsKey.UP.mask
        if (y > 0.5f) mask = mask or DsKey.DOWN.mask
        emulation.setAxisKeys(mask)

        val lt = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
        val rt = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
        if ((lt > 0.5f) != leftTriggerDown) {
            leftTriggerDown = !leftTriggerDown
            handleKey(KeyEvent.KEYCODE_BUTTON_L2, leftTriggerDown, false)
        }
        if ((rt > 0.5f) != rightTriggerDown) {
            rightTriggerDown = !rightTriggerDown
            handleKey(KeyEvent.KEYCODE_BUTTON_R2, rightTriggerDown, false)
        }
        if (mask != 0 || leftTriggerDown || rightTriggerDown) onGamepadUsed()
        return true
    }

    /** The hat (digital D-pad) wins over the stick when pressed. */
    private fun pick(hat: Float, stick: Float) = if (abs(hat) > 0.5f) hat else stick
}

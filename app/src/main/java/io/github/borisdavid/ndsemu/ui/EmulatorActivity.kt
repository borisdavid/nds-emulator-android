/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.content.pm.ActivityInfo
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import android.text.InputFilter
import android.text.InputType
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import io.github.borisdavid.ndsemu.R
import io.github.borisdavid.ndsemu.core.BackgroundGameService
import io.github.borisdavid.ndsemu.core.CheatFile
import io.github.borisdavid.ndsemu.core.EmulationThread
import io.github.borisdavid.ndsemu.core.NativeCore
import io.github.borisdavid.ndsemu.core.PerformanceBoost
import io.github.borisdavid.ndsemu.core.SaveFiles
import io.github.borisdavid.ndsemu.core.SaveFolder
import io.github.borisdavid.ndsemu.core.SaveStates
import io.github.borisdavid.ndsemu.core.Settings
import io.github.borisdavid.ndsemu.input.Binding
import io.github.borisdavid.ndsemu.input.DsKey
import io.github.borisdavid.ndsemu.input.Hotkey
import io.github.borisdavid.ndsemu.input.InputMap
import io.github.borisdavid.ndsemu.net.DirectCode
import io.github.borisdavid.ndsemu.net.DirectLink
import io.github.borisdavid.ndsemu.net.Lan
import io.github.borisdavid.ndsemu.net.LanHostInfo
import io.github.borisdavid.ndsemu.net.LocalBrowser
import io.github.borisdavid.ndsemu.net.LocalSession
import io.github.borisdavid.ndsemu.net.NetPlayer
import io.github.borisdavid.ndsemu.net.NetSession
import io.github.borisdavid.ndsemu.net.OnlineSession
import java.io.File
import java.net.InetAddress
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs

/** Full-screen game: the two DS screens, on-screen controls and gamepad input. */
class EmulatorActivity : Activity() {

    companion object {
        const val EXTRA_ROM_URI = "rom_uri"
        const val EXTRA_ROM_NAME = "rom_name"
        private const val AUTO_SAVE_TICK_MS = 5000L
        private const val REQUEST_DIRECT = 2
        /** How long the undo button stays after a load. Loads this close together are undone as one. */
        private const val UNDO_MS = 10_000L
    }

    private lateinit var settings: Settings
    private lateinit var screenView: ScreenView
    private lateinit var controlsView: ControlsView
    private lateinit var emulation: EmulationThread
    private lateinit var states: SaveStates
    private lateinit var saveFolder: SaveFolder
    private var romName = "game.nds"
    private lateinit var inputMap: InputMap

    private lateinit var gameTitle: String
    private var net: NetSession? = null
    private val syncHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var lastCmdsIn = -1

    /**
     * Fast sync (EmulationThread.lead): only while host messages (CMDs) keep
     * arriving, i.e. we are a wireless client in a running exchange. Never
     * while connecting: running ahead then made the connection fail (0.6.3).
     */
    private val syncCheck = object : Runnable {
        override fun run() {
            val session = net ?: return
            val cmds = session.relay.stats[2]
            val active = lastCmdsIn >= 0 && cmds - lastCmdsIn >= 10
            lastCmdsIn = cmds
            emulation.lead = if (active && settings.fastSync) 1 else 0
            syncHandler.postDelayed(this, 500)
        }
    }

    /** Play time since the last automatic save state (menus and pauses don't count). */
    private var playedMs = 0L

    /**
     * Saves a state every few minutes of play, in its own file. Not during a
     * game with others: it holds the console long enough to break the link.
     */
    private val autoSaveTick = object : Runnable {
        override fun run() {
            syncHandler.postDelayed(this, AUTO_SAVE_TICK_MS)
            val minutes = settings.autoSaveMinutes
            if (!romLoaded || menuOpen || net != null || minutes == 0) return
            playedMs += AUTO_SAVE_TICK_MS
            if (playedMs < minutes * 60_000L) return
            playedMs = 0
            emulation.post { core ->
                // Written in the background: the game doesn't stop while it is.
                if (core.saveState(states.playFile.absolutePath, background = true) == null) states.markSaved(states.playFile)
            }
        }
    }

    private var viewWidth = 0
    private var viewHeight = 0
    private var romLoaded = false
    private var menuOpen = false
    // The game is hidden (another app, screen off) but keeps running.
    private var inBackground = false
    private var notificationsAsked = false

    // Fast-forward: toggled by the on-screen button, or held on a gamepad.
    private var fastForwardToggled = false
    private var fastForwardHeld = false
    private var lastFps = 0
    // Multiplayer: ms per frame spent computing / waiting for the other console.
    private var lastBusyMs = 0f
    private var lastWaitMs = -1f
    // PowerManager thermal status (0 = cool), -1 when unknown.
    private var lastThermal = -1

    /** How hot the phone is: past "moderate", Android slows the CPU down. */
    private fun thermalStatus(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (getSystemService(POWER_SERVICE) as? android.os.PowerManager)?.currentThermalStatus ?: -1
        } else {
            -1
        }

    private fun thermalLabel(status: Int): String? = when {
        status >= android.os.PowerManager.THERMAL_STATUS_SEVERE -> getString(R.string.thermal_severe)
        status >= android.os.PowerManager.THERMAL_STATUS_MODERATE -> getString(R.string.thermal_moderate)
        else -> null
    }

    // Analog triggers reported as axes, turned into L2/R2 presses.
    private var leftTriggerDown = false
    private var rightTriggerDown = false

    // Layout editor: the layout being changed, for the current orientation.
    private var editLayout: CustomLayout? = null
    private var editPortrait = true
    private lateinit var editBar: LinearLayout

    // Shown for a moment after loading a state, in case it was a mistake.
    private lateinit var undoButton: Button
    private val hideUndo = Runnable { undoButton.visibility = View.GONE }
    /** Emulation thread only: when the last load happened, 0 = none to group with. */
    private var lastLoadAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val romUri: Uri = intent.getParcelableExtra(EXTRA_ROM_URI) ?: run { finish(); return }
        romName = intent.getStringExtra(EXTRA_ROM_NAME) ?: "game.nds"
        saveFolder = SaveFolder(this)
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
            onFps = { fps, calcMs, waitMs -> runOnUiThread { onFps(fps, calcMs, waitMs) } },
            createBoost = { ids, target -> PerformanceBoost.create(this, ids, target) },
        )
        controlsView = ControlsView(
            this,
            onKeys = emulation::setVirtualKeys,
            onTouch = emulation::setTouch,
            onRelease = emulation::releaseTouch,
            onMenu = ::showMenu,
            onFastForward = {
                val session = net
                if (session != null && !session.isHost) toast(getString(R.string.net_ff_host_only))
                else fastForwardToggled = !fastForwardToggled
                updateSpeed()
            },
            onQuickSave = ::quickSave,
            onQuickLoad = ::quickLoad,
            onQuickLoadChoice = ::showQuickSaves,
            onHiddenChanged = { hidden ->
                settings.controlsHidden = hidden
                if (hidden) toast(getString(R.string.controls_hidden_hint))
            },
            onLayoutEdited = ::applyLayout,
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
        editBar = makeEditBar()
        root.addView(editBar, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ))
        undoButton = Button(this).apply {
            setText(R.string.state_undo)
            isAllCaps = false
            alpha = 0.85f
            visibility = View.GONE
            // Otherwise it would take the gamepad's buttons.
            isFocusable = false
            setOnClickListener { undoLoad() }
        }
        root.addView(undoButton, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ))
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
        val savePath = File(SaveFiles.savesDir(this), SaveFiles.baseName(romName) + ".sav").absolutePath
        emulation.post { core ->
            // Bring in a newer copy from the save folder (another phone, a reinstall...).
            saveFolder.syncGame(romName)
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

    // ---- Settings and screen layout ----

    /** (Re)reads everything the settings screen can change. */
    private fun applySettings() {
        inputMap = settings.inputMap
        screenView.smooth = settings.smoothScreens
        controlsView.opacity = settings.controlsOpacity
        controlsView.sizeScale = settings.controlsSize / 100f
        controlsView.haptics = settings.haptics
        controlsView.userHidden = settings.controlsHidden
        emulation.frameSkip = settings.frameSkip
        requestedOrientation = when (settings.orientation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        net?.setTimeoutMs(settings.netTimeoutMs)
        updateSpeed()
        applyLayout()
    }

    private fun applyLayout() {
        if (viewWidth == 0 || viewHeight == 0) return
        val portrait = viewHeight >= viewWidth
        val mode = if (portrait) settings.layoutPortrait else settings.layoutLandscape
        // The phone turned while editing: keep what was done, edit the other orientation.
        if (editLayout != null && portrait != editPortrait) {
            settings.setCustomLayout(editPortrait, editLayout!!)
            editPortrait = portrait
            editLayout = settings.customLayout(portrait)
            controlsView.startEditing(editLayout!!)
        }
        val custom = editLayout ?: settings.customLayout(portrait)
        val layout = ScreenLayout(viewWidth, viewHeight, mode, settings.swapScreens, custom)
        screenView.setScreenLayout(layout)
        controlsView.setScreenLayout(layout)
    }

    // ---- Layout editor ----

    private fun makeEditBar(): LinearLayout {
        val density = resources.displayMetrics.density
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(android.graphics.Color.argb(230, 40, 40, 48))
            val p = (4 * density).toInt()
            setPadding(p, p, p, p)
            visibility = View.GONE
        }
        fun add(res: Int, action: () -> Unit) {
            bar.addView(Button(this).apply {
                text = getString(res)
                isAllCaps = false
                minWidth = 0
                minimumWidth = 0
                val p = (10 * density).toInt()
                setPadding(p, 0, p, 0)
                setOnClickListener { action() }
            })
        }
        add(R.string.edit_smaller) { if (!controlsView.resizeSelected(1 / 1.1f)) toast(getString(R.string.edit_select_first)) }
        add(R.string.edit_bigger) { if (!controlsView.resizeSelected(1.1f)) toast(getString(R.string.edit_select_first)) }
        add(R.string.edit_move_bar) {
            // The bar may hide what you want to move: send it to the other edge.
            val lp = bar.layoutParams as FrameLayout.LayoutParams
            val atTop = lp.gravity and Gravity.VERTICAL_GRAVITY_MASK == Gravity.TOP
            lp.gravity = (if (atTop) Gravity.BOTTOM else Gravity.TOP) or Gravity.CENTER_HORIZONTAL
            bar.layoutParams = lp
        }
        add(R.string.edit_reset, ::askReset)
        add(R.string.edit_cancel) { finishEditing(save = false) }
        add(R.string.edit_done) { finishEditing(save = true) }
        return bar
    }

    private fun startEditing() {
        if (viewWidth == 0 || viewHeight == 0) return
        menuOpen = true
        undoButton.visibility = View.GONE
        emulation.setPaused(true)
        editPortrait = viewHeight >= viewWidth
        val layout = settings.customLayout(editPortrait)
        editLayout = layout
        controlsView.startEditing(layout)
        editBar.visibility = View.VISIBLE
        applyLayout()
        Toast.makeText(this, R.string.edit_help, Toast.LENGTH_LONG).show()
    }

    private fun finishEditing(save: Boolean) {
        val layout = editLayout ?: return
        if (save) {
            settings.setCustomLayout(editPortrait, layout)
            toast(getString(R.string.edit_saved))
        }
        editLayout = null
        controlsView.stopEditing()
        editBar.visibility = View.GONE
        applyLayout()
        resumeAfterDialog()
    }

    private fun askReset() {
        val layout = editLayout ?: return
        AlertDialog.Builder(this)
            .setTitle(R.string.edit_reset_title)
            .setItems(arrayOf(getString(R.string.edit_reset_one), getString(R.string.edit_reset_all))) { _, which ->
                if (which == 0) {
                    if (!controlsView.resetSelected()) toast(getString(R.string.edit_select_first))
                } else {
                    val fresh = CustomLayout()
                    editLayout = fresh
                    controlsView.startEditing(fresh)
                    applyLayout()
                }
            }
            .show()
    }

    private fun swapScreens() {
        settings.swapScreens = !settings.swapScreens
        applyLayout()
    }

    private fun updateSpeed() {
        val session = net
        val wanted = fastForwardToggled || fastForwardHeld
        val speed = when {
            session == null -> if (wanted) settings.fastForwardSpeed else 1
            // Every console of a party must run at the same speed for the DS
            // wireless: the host chooses it (×2 or ×3, never "max", which
            // depends on each phone) and the others follow.
            session.isHost -> (if (wanted) settings.fastForwardSpeed.takeIf { it in 2..3 } ?: 3 else 1)
                .also { if (it != session.speed) session.setSpeed(it) }
            else -> session.speed
        }
        emulation.speed = speed
        controlsView.fastForwardOn = speed != 1
        updateStatus()
    }

    private fun onFps(fps: Int, calcMs: Float, waitMs: Float) {
        lastFps = fps
        lastBusyMs = calcMs
        lastWaitMs = if (net != null) waitMs else -1f
        lastThermal = thermalStatus()
        checkPartySpeed(fps)
        updateStatus()
    }

    // Seconds in a row an accelerated party ran barely faster than normal.
    private var slowFastForwardSeconds = 0

    /**
     * Host of an accelerated party: when the phones can't follow (barely
     * faster, or slower, than normal speed for a few seconds), go back to
     * normal speed rather than play slower than without it.
     */
    private fun checkPartySpeed(fps: Int) {
        val session = net
        if (session == null || !session.isHost || emulation.speed <= 1 || fastForwardHeld) {
            slowFastForwardSeconds = 0
            return
        }
        if (fps < 63) slowFastForwardSeconds++ else slowFastForwardSeconds = 0
        if (slowFastForwardSeconds >= 6) {
            slowFastForwardSeconds = 0
            fastForwardToggled = false
            updateSpeed()
            toast(getString(R.string.net_ff_too_slow))
        }
    }

    private fun updateStatus() {
        val speed = emulation.speed
        val parts = mutableListOf<String>()
        if ((settings.showFps || net != null) && lastFps > 0) parts += "$lastFps i/s"
        // The JIT makes the emulation several times faster: say when it's off.
        if ((settings.showFps || net != null || speed != 1) && lastFps > 0 && !emulation.jitActive) parts += "sans JIT"
        // A hot phone slows its CPU down: the usual cause of a game that
        // gets slower after a long while.
        thermalLabel(lastThermal)?.let { parts += it }
        // In a wireless game: time per image spent emulating (waits included)
        // and waiting for the other console, to see what slows the game down.
        if (net != null && lastFps > 0 && lastWaitMs >= 0) {
            parts += "calc %.0f ms · att. %.0f ms".format(lastBusyMs, lastWaitMs)
        }
        if (speed != 1) {
            // The speed really reached: in a wireless game, waiting for the
            // other phone can keep it well below the one asked for.
            val real = if (lastFps > 0) " (réel ×%.1f)".format(lastFps / 59.8261f) else ""
            parts += if (speed == 0) "» max$real" else "» ×$speed$real"
        }
        net?.let { parts += "${it.label} · ${it.players.size.coerceAtLeast(1)} j." }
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

    /**
     * Whether the game goes on when it is hidden (another app, screen off):
     * always during a game with other players, so that the connection holds
     * (unless turned off in the settings).
     */
    private fun runsInBackground(): Boolean = when (settings.backgroundMode) {
        1 -> true
        2 -> false
        else -> net != null
    }

    /**
     * Starts or stops the service that keeps the app alive in the background.
     * It is started while the game is on screen: Android doesn't allow
     * starting it once the app is hidden.
     */
    private fun updateBackgroundService() {
        if (!::emulation.isInitialized || isFinishing) return
        if (runsInBackground()) {
            BackgroundGameService.start(this, gameTitle, multiplayer = net != null)
        } else {
            BackgroundGameService.stop(this)
            // A party ended while hidden: pause as usual until the game is back.
            if (inBackground) emulation.setPaused(true)
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::emulation.isInitialized) return
        if (inBackground) {
            inBackground = false
            emulation.muted = false
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::emulation.isInitialized) return
        // Coming back from the settings or codes screen. When the game starts,
        // this comes after the task that loads it, so the codes file is synced.
        applySettings()
        applyCheats()
        if (!menuOpen) emulation.setPaused(false)
        updateBackgroundService()
        syncHandler.removeCallbacks(autoSaveTick)
        syncHandler.postDelayed(autoSaveTick, AUTO_SAVE_TICK_MS)
    }

    override fun onPause() {
        syncHandler.removeCallbacks(autoSaveTick)
        if (::emulation.isInitialized) {
            if (runsInBackground()) {
                // Goes on behind the other app: only write the save file.
                emulation.post { it.flushSave() }
            } else {
                // Pausing also writes the save file to disk.
                emulation.setPaused(true)
            }
        }
        super.onPause()
    }

    override fun onStop() {
        if (::emulation.isInitialized && romLoaded) {
            val background = runsInBackground() && !isFinishing
            if (background) {
                inBackground = true
                emulation.muted = true
                // Buttons held when leaving would stay pressed.
                emulation.releaseAllInput()
                controlsView.releaseAll()
            }
            // Leaving the game (home button, quit, phone call...): keep a snapshot
            // to resume exactly here next time. Not during a game with others:
            // saving a snapshot holds the console long enough to break the link.
            val snapshot = !(background && net != null)
            emulation.post {
                if (snapshot && it.saveState(states.autoFile.absolutePath) == null) {
                    states.markSaved(states.autoFile)
                }
                it.flushSave()
                // Copy this game's saves out of the app folder, safe from an uninstall.
                saveFolder.syncGame(romName)
            }
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (::emulation.isInitialized) {
            leaveNet()
            BackgroundGameService.stop(this)
            emulation.stopAndJoin()
            // The save file is written one last time when the emulator stops.
            if (romLoaded) Thread({ saveFolder.syncGame(romName) }, "SaveFolder").start()
        }
        super.onDestroy()
    }

    // ---- Action Replay codes ----

    /**
     * Gives the emulator the codes turned on for this game. During a game with
     * other players there are none unless the user chose so: a console whose
     * memory is changed can stop agreeing with the others.
     */
    private fun applyCheats(announce: Boolean = false) {
        val paused = net != null && !settings.cheatsInMultiplayer
        val file = SaveFiles.cheatsFile(this, romName)
        emulation.post { core ->
            val codes = CheatFile.load(file).filter { it.enabled }.map { it.code }
            core.setCheats(if (paused) emptyList() else codes)
            if (announce && paused && codes.isNotEmpty()) {
                runOnUiThread { toast(getString(R.string.cheats_paused)) }
            }
        }
    }

    private fun openCheats() {
        startActivity(
            Intent(this, CheatsActivity::class.java)
                .putExtra(EXTRA_ROM_URI, intent.getParcelableExtra<Uri>(EXTRA_ROM_URI))
                .putExtra(EXTRA_ROM_NAME, romName),
        )
    }

    // ---- Save states ----

    private fun offerResume() {
        val auto = states.latestAutoFile() ?: return
        // Newer than the one made on leaving: the app was killed while playing.
        val message = if (auto == states.playFile) R.string.resume_message_play else R.string.resume_message
        pauseForDialog()
        AlertDialog.Builder(this)
            .setTitle(R.string.resume_title)
            .setMessage(getString(message, formatDate(states.savedAt(auto))))
            .setPositiveButton(R.string.resume_yes) { _, _ -> loadState(auto, resuming = true) }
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

    /** Replaces the oldest of the quick saves. */
    private fun quickSave() {
        if (!romLoaded) return
        emulation.post { core ->
            val file = states.nextQuickFile()
            val error = core.saveState(file.absolutePath)
            if (error == null) states.markSaved(file)
            runOnUiThread { toast(error ?: getString(R.string.state_quick_saved)) }
        }
    }

    private fun quickLoad() {
        if (!romLoaded) return
        // Chosen on the emulation thread, after a quick save that is still being written.
        emulation.post { core ->
            val file = states.latestQuickFile()
            if (file == null) runOnUiThread { toast(getString(R.string.state_quick_none)) } else load(core, file)
        }
    }

    /** The way back from the last load, then the quick saves, newest first. */
    private fun quickSaveChoices(): List<Pair<String, File>> {
        val names = listOf(R.string.state_quick, R.string.state_quick_previous, R.string.state_quick_oldest)
        return undoChoice() + states.quickSaves().mapIndexed { i, f -> dated(names[i], f) }
    }

    private fun undoChoice() =
        if (states.undoFile.exists()) listOf(dated(R.string.state_before_load, states.undoFile)) else emptyList()

    private fun dated(name: Int, file: File) =
        getString(name) + " — " + formatDate(states.savedAt(file)) to file

    /** To go back to an earlier quick save after a mistake. */
    private fun showQuickSaves() {
        if (!romLoaded || menuOpen) return
        val choices = quickSaveChoices()
        if (choices.isEmpty()) {
            quickLoad()
            return
        }
        pauseForDialog()
        AlertDialog.Builder(this)
            .setTitle(R.string.state_quick_title)
            .setItems(choices.map { it.first }.toTypedArray()) { _, which -> loadState(choices[which].second) }
            .setOnDismissListener { resumeAfterDialog() }
            .show()
    }

    /** Loads a state. [resuming]: the game has just started, there is nothing to go back to. */
    private fun loadState(file: File, resuming: Boolean = false) {
        emulation.post { core ->
            if (resuming) core.loadState(file.absolutePath)?.let { runOnUiThread { toast(it) } }
            else load(core, file)
        }
    }

    private fun undoLoad() {
        undoButton.visibility = View.GONE
        loadState(states.undoFile)
    }

    /**
     * Emulation thread: loads [file], keeping the current game so that the
     * load can be undone. Undoing works the same way, so it can be undone too.
     */
    private fun load(core: NativeCore, file: File) {
        val undoing = file == states.undoFile
        val now = SystemClock.elapsedRealtime()
        // Pressed again right after a load: keep the game from before the first press.
        val keepUndo = !undoing && lastLoadAt != 0L && now - lastLoadAt < UNDO_MS
        val saved = !keepUndo && core.saveState(states.pendingUndoFile.absolutePath) == null
        val error = core.loadState(file.absolutePath)
        if (error != null) {
            states.pendingUndoFile.delete()
            runOnUiThread { toast(error) }
            return
        }
        val canUndo = keepUndo || (saved && states.commitUndo())
        lastLoadAt = if (undoing || !canUndo) 0 else now
        runOnUiThread {
            toast(getString(if (undoing) R.string.state_undone else R.string.state_loaded))
            syncHandler.removeCallbacks(hideUndo)
            undoButton.visibility = if (canUndo && !undoing) View.VISIBLE else View.GONE
            syncHandler.postDelayed(hideUndo, UNDO_MS)
        }
    }

    private fun showStateSlots(save: Boolean) {
        pauseForDialog()
        val slots = (1..SaveStates.SLOTS).map { slot ->
            val f = states.slotFile(slot)
            val what = if (f.exists()) formatDate(f.lastModified()) else getString(R.string.state_empty)
            getString(R.string.state_slot, slot) + " — " + what to f
        }
        val automatic = listOf(R.string.state_play to states.playFile, R.string.state_auto to states.autoFile)
            .filter { it.second.exists() }
            .map { dated(it.first, it.second) }
        val choices = if (save) slots else quickSaveChoices() + automatic + slots
        AlertDialog.Builder(this)
            .setTitle(if (save) R.string.menu_save_state else R.string.menu_load_state)
            .setItems(choices.map { it.first }.toTypedArray()) { _, which ->
                if (save) saveState(which + 1) else loadState(choices[which].second)
            }
            .setOnDismissListener { resumeAfterDialog() }
            .show()
    }

    private fun formatDate(millis: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(millis))

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    // ---- Menu ----

    private fun pauseForDialog() {
        menuOpen = true
        // During a party the game keeps running behind the menu: a paused
        // console stalls the other phone too, and can break the link.
        if (net == null) emulation.setPaused(true)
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
            R.string.menu_local to ::showLocal,
            R.string.menu_direct to ::showDirect,
            R.string.menu_online to ::showOnline,
            R.string.menu_cheats to ::openCheats,
            R.string.menu_layout to ::showLayoutChoice,
            R.string.menu_swap to ::swapScreens,
            R.string.menu_edit_layout to ::startEditing,
            R.string.menu_settings to { startActivity(Intent(this, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_FROM_GAME, true)) },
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
    private fun dialog(
        onDismiss: (() -> Unit)? = null,
        build: AlertDialog.Builder.(choose: (() -> Unit) -> Unit) -> Unit,
    ): AlertDialog {
        pauseForDialog()
        var next: (() -> Unit)? = null
        return AlertDialog.Builder(this)
            .apply { build { next = it } }
            .setOnDismissListener {
                onDismiss?.invoke()
                resumeAfterDialog()
                next?.invoke()
            }
            .show()
    }

    private fun showOnline() {
        net?.let { showRoom(it); return }
        if (settings.serverUrl.isBlank()) {
            dialog { choose ->
                setTitle(R.string.online_title)
                setMessage(R.string.online_no_server)
                setPositiveButton(R.string.online_open_settings) { _, _ ->
                    choose { startActivity(Intent(this@EmulatorActivity, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_FROM_GAME, true)) }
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
        startSession(getString(R.string.online_connecting, code)) { listener ->
            OnlineSession(
                serverUrl = settings.serverUrl,
                code = code,
                create = create,
                nickname = settings.nickname,
                game = gameTitle,
                timeoutMs = settings.netTimeoutMs,
                listener = listener,
            )
        }
    }

    /** Leaves the current party, then starts the one made by [create]. */
    private fun startSession(message: String?, create: (NetSession.Listener) -> NetSession) {
        leaveNet()
        var shown = false
        val listener = object : NetSession.Listener {
            private var known = emptyList<NetPlayer>()

            override fun onPlayers(session: NetSession, players: List<NetPlayer>) {
                if (session !== net) return
                if (!shown) {
                    // In: show who is there (and the code to share).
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

            override fun onSpeed(session: NetSession, speed: Int) {
                if (session !== net) return
                updateSpeed()
                toast(if (speed > 1) getString(R.string.net_host_speed, speed) else getString(R.string.net_host_speed_normal))
            }

            override fun onClosed(session: NetSession, reason: String) {
                if (session !== net) return
                leaveNet()
                if (!isFinishing) {
                    dialog {
                        setTitle(if (session is LocalSession) R.string.local_lost else R.string.online_lost)
                        setMessage(reason)
                        setPositiveButton(android.R.string.ok, null)
                    }
                }
            }
        }
        val session = create(listener)
        net = session
        fastForwardToggled = false
        lastCmdsIn = -1
        syncHandler.removeCallbacks(syncCheck)
        syncHandler.postDelayed(syncCheck, 500)
        emulation.post { it.attachRelay(session.relay) }
        applyCheats(announce = true)
        message?.let { toast(it) }
        updateSpeed()
        updateBackgroundService()
        askNotificationPermission()
    }

    /** The "game in progress" notification needs this permission since Android 13. */
    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || notificationsAsked) return
        if (settings.backgroundMode == 2) return
        if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        notificationsAsked = true
        requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    private fun leaveNet() {
        val session = net ?: return
        net = null
        syncHandler.removeCallbacks(syncCheck)
        emulation.lead = 0
        session.close()
        // Unplug from the emulator before freeing the native side.
        emulation.post { core ->
            core.attachRelay(null)
            session.relay.destroy()
        }
        applyCheats()
        // A party's speed ends with it.
        fastForwardToggled = false
        updateSpeed()
        updateBackgroundService()
    }

    private fun showRoom(session: NetSession) {
        val text = StringBuilder()
        val players = session.players
        val wireless = session.relay.connectedMask
        text.append(getString(R.string.online_players)).append('\n')
        for (p in players) {
            text.append("• ").append(p.name)
            if (p.id == session.myId) text.append(' ').append(getString(R.string.online_you))
            if (wireless and (1 shl p.id) != 0) text.append(" — ").append(getString(R.string.online_wireless_on))
            if (p.game.isNotEmpty() && !sameGame(p.game)) {
                text.append(" — ").append(getString(R.string.online_other_game, p.game))
            }
            text.append('\n')
        }
        val local = session as? LocalSession
        val directCode = local?.directCode
        if (players.size < 2) {
            text.append('\n')
            if (directCode != null) {
                if (local.isHost) text.append(getString(R.string.direct_waiting, directCode))
                else text.append(getString(R.string.direct_connecting, directCode))
            } else if (local == null) {
                text.append(getString(R.string.online_waiting, (session as OnlineSession).code))
            } else {
                val address = Lan.localAddresses().firstOrNull()
                text.append(getString(R.string.local_waiting))
                if (address != null) text.append(' ').append(getString(R.string.local_address, address))
            }
            text.append('\n')
        }
        text.append('\n').append(getString(R.string.online_howto))
        if (players.size >= 2) text.append("\n\n").append(diagnostics(session))

        dialog { choose ->
            setTitle(
                when {
                    local == null -> getString(R.string.online_room, (session as OnlineSession).code)
                    directCode != null -> getString(R.string.direct_room, directCode)
                    local.isHost -> getString(R.string.local_room_host)
                    else -> getString(R.string.local_room)
                },
            )
            setMessage(text)
            setPositiveButton(R.string.online_close, null)
            if (session is OnlineSession) {
                setNeutralButton(R.string.online_share) { _, _ ->
                    choose {
                        val share = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, getString(R.string.online_share_text, session.code))
                        startActivity(Intent.createChooser(share, getString(R.string.online_share)))
                    }
                }
            }
            setNegativeButton(if (local != null) R.string.local_leave else R.string.online_leave) { _, _ ->
                choose {
                    leaveNet()
                    toast(getString(if (local != null) R.string.local_left else R.string.online_left))
                }
            }
        }
    }

    /** The other player's game title, as sent over the network (cut to 60 characters). */
    private fun sameGame(other: String) = other.take(60) == gameTitle.take(60)

    /** A few numbers to understand a party that doesn't work (sent in a screenshot). */
    private fun diagnostics(session: NetSession): String {
        val s = session.relay.stats
        val parts = mutableListOf<String>()
        parts += if (emulation.jitActive) "JIT actif" else "JIT inactif"
        thermalStatus().takeIf { it >= 0 }?.let { parts += "chaleur $it/6" }
        (session as? LocalSession)?.directFrequencies?.let { (direct, box) ->
            parts += "liaison ${if (direct > 0) "$direct MHz" else "?"}" +
                (if (box > 0) " · box $box MHz" + (if (direct > 0 && direct != box) " (canaux différents)" else "") else " · pas de box")
        }
        (session as? LocalSession)?.takeIf { it.latencyMs >= 0 }?.let {
            parts += "ping ${it.latencyMs} ms (max ${it.worstLatencyMs})"
        }
        parts += "envoyés ${s[0]}"
        parts += "reçus ${s[1]} (cmd ${s[2]}, rép ${s[3]})"
        parts += "rép. périmées ${s[4]}"
        parts += "attentes vaines ${s[5]}/${s[6]}"
        parts += "jetés ${s[7]}"
        if (s.size > 8) parts += "attente ${s[8] / 1000} s"
        return getString(R.string.net_diagnostics) + " " + parts.joinToString(" · ")
    }

    // ---- Local play (same Wi-Fi) ----

    private fun showLocal() {
        net?.let { showRoom(it); return }
        dialog { choose ->
            setTitle(R.string.local_title)
            setMessage(R.string.local_intro)
            setPositiveButton(R.string.local_host) { _, _ -> choose(::hostLocal) }
            setNeutralButton(R.string.local_join) { _, _ -> choose(::searchLocal) }
            setNegativeButton(R.string.online_close, null)
        }
    }

    private fun hostLocal() {
        startSession(null) { listener ->
            LocalSession.host(this, settings.nickname, gameTitle, settings.netTimeoutMs, listener)
        }
    }

    private fun joinLocal(address: InetAddress, port: Int) {
        startSession(getString(R.string.local_connecting)) { listener ->
            LocalSession.join(this, address, port, settings.nickname, gameTitle, settings.netTimeoutMs, listener)
        }
    }

    /** Lists the parties found on the local network, as they show up. */
    private fun searchLocal() {
        val density = resources.displayMetrics.density
        val pad = (20 * density).toInt()
        val hosts = mutableListOf<LanHostInfo>()
        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_list_item_1)
        val status = TextView(this).apply {
            setText(R.string.local_searching)
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val list = ListView(this).apply { this.adapter = adapter }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (220 * density).toInt()))
        }

        fun describe(h: LanHostInfo): String {
            val parts = mutableListOf(h.name)
            if (h.game.isNotEmpty()) parts += if (sameGame(h.game)) getString(R.string.local_same_game) else h.game
            if (h.players > 0) parts += resources.getQuantityString(R.plurals.local_players, h.players, h.players)
            return parts.joinToString(" — ")
        }

        val browser = LocalBrowser(this) { found ->
            // The same phone can show up through both ways of searching.
            val i = hosts.indexOfFirst { it.key == found.key || (it.port == found.port && it.name == found.name) }
            if (i >= 0) {
                if (found.players > 0 || hosts[i].players == 0) {
                    hosts[i] = found.copy(address = hosts[i].address)
                    adapter.remove(adapter.getItem(i))
                    adapter.insert(describe(hosts[i]), i)
                }
            } else {
                hosts += found
                adapter.add(describe(found))
            }
            status.setText(R.string.local_found)
        }
        val hint = Runnable { if (hosts.isEmpty()) status.setText(R.string.local_not_found) }
        status.postDelayed(hint, 6000)

        lateinit var shown: AlertDialog
        shown = dialog(onDismiss = {
            status.removeCallbacks(hint)
            browser.close()
        }) { choose ->
            setTitle(R.string.local_join_title)
            setView(content)
            setNeutralButton(R.string.local_by_address) { _, _ -> choose(::askLocalAddress) }
            setNegativeButton(android.R.string.cancel, null)
            list.setOnItemClickListener { _, _, position, _ ->
                val h = hosts[position]
                choose { joinLocal(h.address, h.port) }
                shown.dismiss()
            }
        }
    }

    private fun askLocalAddress() {
        val input = EditText(this).apply {
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_PHONE // digits and dots
            hint = "192.168.1.20"
        }
        val frame = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        dialog { choose ->
            setTitle(R.string.local_address_title)
            setMessage(R.string.local_address_help)
            setView(frame)
            setPositiveButton(R.string.online_join_button) { _, _ ->
                val text = input.text.toString().trim()
                val host = text.substringBefore(':')
                val port = text.substringAfter(':', "").toIntOrNull() ?: Lan.GAME_PORT
                choose {
                    if (host.isEmpty()) return@choose
                    Thread {
                        // A name lookup must not run on the main thread.
                        val address = try {
                            InetAddress.getByName(host)
                        } catch (_: Exception) {
                            null
                        }
                        runOnUiThread {
                            if (address == null) toast(getString(R.string.local_bad_address))
                            else joinLocal(address, port)
                        }
                    }.start()
                }
            }
            setNegativeButton(android.R.string.cancel, null)
        }
    }

    // ---- Without a router (Wi-Fi Direct) ----

    /** What to do once the player has given the permission. */
    private var afterPermission: (() -> Unit)? = null

    private fun showDirect() {
        net?.let { showRoom(it); return }
        if (!DirectLink.isSupported(this)) {
            dialog {
                setTitle(R.string.direct_title)
                setMessage(R.string.direct_unsupported)
                setPositiveButton(android.R.string.ok, null)
            }
            return
        }
        dialog { choose ->
            setTitle(R.string.direct_title)
            setMessage(R.string.direct_intro)
            setPositiveButton(R.string.local_host) { _, _ -> choose { whenDirectReady(::hostDirect) } }
            setNeutralButton(R.string.local_join) { _, _ -> choose { whenDirectReady(::askDirectCode) } }
            setNegativeButton(R.string.online_close, null)
        }
    }

    /** Runs [action] once Wi-Fi Direct can be used: permission given, Wi-Fi on... */
    private fun whenDirectReady(action: () -> Unit) {
        val missing = DirectLink.missingPermissions(this)
        if (missing.isNotEmpty()) {
            afterPermission = { whenDirectReady(action) }
            requestPermissions(missing.toTypedArray(), REQUEST_DIRECT)
            return
        }
        val wifi = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
        if (wifi?.isWifiEnabled != true) {
            askToTurnOn(R.string.direct_wifi_off, AndroidSettings.ACTION_WIFI_SETTINGS)
            return
        }
        // Until Android 12, Wi-Fi Direct doesn't work with location turned off.
        val location = getSystemService(LOCATION_SERVICE) as? LocationManager
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.P..Build.VERSION_CODES.S_V2 && location?.isLocationEnabled == false) {
            askToTurnOn(R.string.direct_location_off, AndroidSettings.ACTION_LOCATION_SOURCE_SETTINGS)
            return
        }
        action()
    }

    private fun askToTurnOn(message: Int, settingsScreen: String) {
        dialog { choose ->
            setTitle(R.string.direct_title)
            setMessage(message)
            setPositiveButton(R.string.direct_open_settings) { _, _ -> choose { startActivity(Intent(settingsScreen)) } }
            setNegativeButton(android.R.string.cancel, null)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_DIRECT) return
        val next = afterPermission
        afterPermission = null
        if (DirectLink.missingPermissions(this).isEmpty()) {
            next?.invoke()
        } else if (!isFinishing) {
            // After two refusals Android no longer asks: only the settings can.
            dialog { choose ->
                setTitle(R.string.direct_title)
                setMessage(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) R.string.direct_refused
                    else R.string.direct_refused_location,
                )
                setPositiveButton(R.string.direct_open_settings) { _, _ ->
                    choose {
                        startActivity(
                            Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                        )
                    }
                }
                setNegativeButton(android.R.string.cancel, null)
            }
        }
    }

    private fun hostDirect() {
        startSession(getString(R.string.direct_opening)) { listener ->
            LocalSession.hostDirect(this, DirectCode.random(), settings.nickname, gameTitle, settings.netTimeoutMs, listener)
        }
    }

    private fun askDirectCode() {
        val input = EditText(this).apply {
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(DirectCode.LENGTH))
            hint = "1234"
        }
        val frame = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        dialog { choose ->
            setTitle(R.string.direct_code_title)
            setMessage(R.string.direct_code_help)
            setView(frame)
            setPositiveButton(R.string.online_join_button) { _, _ ->
                val code = DirectCode.normalize(input.text.toString())
                choose {
                    if (code == null) toast(getString(R.string.direct_bad_code))
                    else startSession(getString(R.string.direct_connecting, code)) { listener ->
                        LocalSession.joinDirect(this@EmulatorActivity, code, settings.nickname, gameTitle, settings.netTimeoutMs, listener)
                    }
                }
            }
            setNegativeButton(android.R.string.cancel, null)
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
            Hotkey.QUICK_SAVE -> quickSave()
            Hotkey.QUICK_LOAD -> quickLoad()
            Hotkey.SWAP_SCREENS -> swapScreens()
            Hotkey.MENU -> showMenu()
            Hotkey.FAST_FORWARD -> {}
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.repeatCount == 0) {
                if (editLayout != null) finishEditing(save = false) else showMenu()
            }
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

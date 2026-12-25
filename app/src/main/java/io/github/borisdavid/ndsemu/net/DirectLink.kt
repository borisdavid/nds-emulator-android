/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

import android.Manifest
import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.net.InetAddress

/**
 * A Wi-Fi link straight between the phones (Wi-Fi Direct), without a router.
 * The host opens a small network whose name and password come from the party's
 * code (see [DirectCode]); the others connect to it. Local play then goes
 * through it as through any Wi-Fi.
 *
 * Main thread only, callbacks included. After [onReady] (with the host's
 * address), [onFailed] tells that the link was lost. Neither is called after
 * [close], and [onFailed] is called at most once.
 */
@TargetApi(Build.VERSION_CODES.Q)
@SuppressLint("MissingPermission") // see missingPermissions, checked by the caller
class DirectLink(
    context: Context,
    private val hosting: Boolean,
    private val code: String,
    private val onReady: (InetAddress) -> Unit,
    private val onFailed: (String) -> Unit,
) {
    companion object {
        private const val TAG = "DirectLink"
        private const val POLL_MS = 500L
        private const val READY_POLL_MS = 1500L
        private const val START_DELAY_MS = 500L
        /** How long a party keeps its link once over, to tell the others. */
        const val CLOSE_DELAY_MS = 200L
        /** Time given to one try; finding the host's network takes a few seconds. */
        private const val TRY_MS = 15_000L
        private const val MAX_TRIES = 3
        /** Checks in a row without the network before calling it lost. */
        private const val LOST_CHECKS = 4

        /** Choosing the network's name and password needs Android 10. */
        fun isSupported(context: Context) = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)

        /** The permissions still to ask the player for. */
        fun missingPermissions(context: Context): List<String> {
            val needed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                // Until Android 12, everything about nearby Wi-Fi counts as
                // location. Android 12 wants both asked together.
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            // The first one is what Wi-Fi Direct needs.
            return if (context.checkSelfPermission(needed[0]) == PackageManager.PERMISSION_GRANTED) emptyList() else needed
        }
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val manager = app.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private val channel: WifiP2pManager.Channel? =
        manager?.initialize(app, Looper.getMainLooper()) { fail("Android a coupé le Wi-Fi Direct.") }
    private val networkName = DirectCode.networkName(code)
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager

    /** Frequency (MHz) of the direct link once up, 0 before. */
    @Volatile var linkFrequency = 0
        private set

    /**
     * Frequency (MHz) of the ordinary Wi-Fi network this phone is connected
     * to at the same time (the box), 0 if none.
     */
    fun stationFrequency(): Int = try {
        @Suppress("DEPRECATION")
        wifi?.connectionInfo?.frequency?.takeIf { it > 0 } ?: 0
    } catch (_: Exception) {
        0
    }

    private var closed = false
    private var ready = false
    private var tries = 0
    private var tryStarted = 0L
    private var missing = 0
    /** Answers to an earlier try are ignored. */
    private var attempt = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = check()
    }

    private val poll = object : Runnable {
        override fun run() {
            if (closed) return
            check()
            if (closed) return
            if (!ready && SystemClock.elapsedRealtime() - tryStarted > TRY_MS) retry("délai dépassé")
            main.postDelayed(this, if (ready) READY_POLL_MS else POLL_MS)
        }
    }

    init {
        if (manager == null || channel == null) {
            main.post { fail("Ce téléphone n'a pas le Wi-Fi Direct.") }
        } else {
            // A system broadcast: no other app can send it.
            app.registerReceiver(receiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION))
            // Let a link that was just closed go away first (see LocalSession.shutdown).
            main.postDelayed({
                if (!closed) {
                    start()
                    main.postDelayed(poll, POLL_MS)
                }
            }, START_DELAY_MS)
        }
    }

    private fun start() {
        tries++
        attempt++
        tryStarted = SystemClock.elapsedRealtime()
        val current = attempt
        // A group left by an earlier party (or another app) makes Android say "busy".
        manager!!.removeGroup(channel, action { if (current == attempt) open(if (hosting) Band.SAME_AS_WIFI else Band.AUTO) })
    }

    private enum class Band { SAME_AS_WIFI, FAST, AUTO }

    /**
     * Host's choice of channel, tried in this order:
     * - [Band.SAME_AS_WIFI]: while the phone also stays on its ordinary Wi-Fi
     *   (the box), the radio can only listen to one channel at a time. On
     *   two different channels it switches back and forth every few dozen ms,
     *   and the other phone's answers wait meanwhile: the game crawled (13
     *   frames a second, answers late, with a good ping). So the link goes on
     *   the box's own channel when there is one.
     * - [Band.FAST]: the 5 GHz band, usually free of the neighbours' Wi-Fi
     *   and of Bluetooth (gamepads, headphones).
     * - [Band.AUTO]: Android chooses.
     * The joining phone looks everywhere.
     */
    private fun open(band: Band) {
        val stationMhz = stationFrequency()
        if (band == Band.SAME_AS_WIFI && stationMhz == 0) {
            open(Band.FAST)
            return
        }
        if (closed) return
        val current = attempt
        val listener = object : WifiP2pManager.ActionListener {
            override fun onSuccess() {} // started: check() sees when it is done
            override fun onFailure(reason: Int) {
                if (closed || current != attempt) return
                Log.w(TAG, "Wi-Fi Direct refused: $reason (band=$band)")
                when {
                    reason == WifiP2pManager.P2P_UNSUPPORTED -> fail("Ce téléphone n'a pas le Wi-Fi Direct.")
                    band == Band.SAME_AS_WIFI -> open(Band.FAST)
                    band == Band.FAST -> open(Band.AUTO)
                    else -> main.postDelayed({ if (current == attempt) retry("erreur $reason") }, 1000)
                }
            }
        }
        try {
            val config = WifiP2pConfig.Builder()
                .setNetworkName(networkName)
                .setPassphrase(DirectCode.passphrase(code))
                .enablePersistentMode(false)
                .apply {
                    when (band) {
                        Band.SAME_AS_WIFI -> setGroupOperatingFrequency(stationMhz)
                        Band.FAST -> setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
                        Band.AUTO -> setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_AUTO)
                    }
                }
                .build()
            if (hosting) {
                manager!!.createGroup(channel!!, config, listener)
            } else {
                manager!!.connect(channel, config, listener)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot start Wi-Fi Direct", e)
            fail("Android refuse le Wi-Fi Direct. Vérifie que l'appli a l'autorisation demandée. ($e)")
        }
    }

    private fun retry(why: String) {
        if (closed || ready) return
        if (tries >= MAX_TRIES) {
            fail(
                if (hosting) {
                    "Impossible d'ouvrir la liaison directe ($why). Vérifie que le Wi-Fi est allumé et que le partage de connexion est coupé, puis réessaie."
                } else {
                    "Téléphone introuvable avec le code $code. Vérifie le code, rapproche les téléphones, et garde la partie ouverte sur l'autre."
                },
            )
            return
        }
        Log.i(TAG, "Wi-Fi Direct: trying again ($why)")
        if (!hosting) manager!!.cancelConnect(channel, null)
        start()
    }

    /** Looks at the current network: ours just came up, or went away. */
    private fun check() {
        if (closed) return
        if (ready) {
            // Not the group's details: up to Android 12, they are hidden from
            // an app in the background, where the game may well be.
            manager!!.requestConnectionInfo(channel) { info ->
                if (closed) return@requestConnectionInfo
                missing = if (info != null && info.groupFormed) 0 else missing + 1
                if (missing >= LOST_CHECKS) fail("La liaison directe entre les téléphones a été coupée.")
            }
            return
        }
        try {
            manager!!.requestGroupInfo(channel) { group ->
                if (closed || ready) return@requestGroupInfo
                if (group != null && group.networkName == networkName && group.isGroupOwner == hosting) {
                    manager.requestConnectionInfo(channel) { info ->
                        val address = info?.groupOwnerAddress
                        if (!closed && !ready && info != null && info.groupFormed && address != null) {
                            ready = true
                            linkFrequency = group.frequency
                            Log.i(TAG, "Wi-Fi Direct ready, host=$hosting, ${frequency(group)}, box ${stationFrequency()} MHz")
                            onReady(address)
                        }
                    }
                }
            }
        } catch (e: SecurityException) {
            fail("Android refuse le Wi-Fi Direct : il manque l'autorisation.")
        }
    }

    private fun frequency(group: WifiP2pGroup) = "${group.frequency} MHz"

    private fun action(done: () -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = done()
        override fun onFailure(reason: Int) = done()
    }

    private fun fail(reason: String) {
        if (closed) return
        close()
        onFailed(reason)
    }

    fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(poll)
        try {
            app.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // never registered
        }
        val m = manager ?: return
        val c = channel ?: return
        if (!hosting && !ready) m.cancelConnect(c, null)
        // The phone goes back to its normal Wi-Fi.
        m.removeGroup(c, action { c.close() })
    }
}

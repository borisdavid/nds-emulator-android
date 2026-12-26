/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.InetAddress

/**
 * Local play on the same Wi-Fi (or on one phone's hotspot), see [LanHost],
 * or without any network, over a link straight between the phones ([DirectLink]).
 * Also keeps the Wi-Fi in its low-latency mode while playing: phones
 * otherwise doze between packets, which adds tens of milliseconds.
 */
class LocalSession private constructor(
    context: Context,
    private val listener: NetSession.Listener,
    @Suppress("UNUSED_PARAMETER") timeoutMs: Int,
) : NetSession {

    companion object {
        /** Accelerated party: how long a console waits for the slower one (see applyWaits). */
        private const val FF_WAIT_MS = 100

        /** How often [exchangeCheck] looks at the counters. */
        private const val EXCHANGE_CHECK_MS = 500L

        /** Messages from the other console per check that mean the game's exchange is running. */
        private const val EXCHANGE_MIN_MESSAGES = 10

        /** Hosts a party; others find it with [LocalBrowser]. */
        fun host(context: Context, name: String, game: String, timeoutMs: Int, listener: NetSession.Listener) =
            LocalSession(context, listener, timeoutMs).apply { startHost(name, game) }

        /** Joins the party of the phone at [address]:[port]. */
        fun join(
            context: Context,
            address: InetAddress,
            port: Int,
            name: String,
            game: String,
            timeoutMs: Int,
            listener: NetSession.Listener,
        ) = LocalSession(context, listener, timeoutMs).apply { startJoin(address, port, name, game) }

        /** Hosts a party on a Wi-Fi Direct link; others join with [joinDirect] and the same [code]. */
        fun hostDirect(context: Context, code: String, name: String, game: String, timeoutMs: Int, listener: NetSession.Listener) =
            LocalSession(context, listener, timeoutMs).apply {
                startDirect(code, hosting = true) { startHost(name, game, announce = false) }
            }

        /** Finds the phone hosting with [code] nearby, and joins its party. */
        fun joinDirect(context: Context, code: String, name: String, game: String, timeoutMs: Int, listener: NetSession.Listener) =
            LocalSession(context, listener, timeoutMs).apply {
                startDirect(code, hosting = false) { host -> startJoin(host, Lan.GAME_PORT, name, game) }
            }
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    @Volatile private var host: LanHost? = null
    @Volatile private var client: LanClient? = null
    private var nsd: NsdManager? = null
    private var nsdRegistration: NsdManager.RegistrationListener? = null
    private val locks = NetLocks(app)

    override val relay = NativeRelay { data ->
        host?.sendLocal(data) ?: client?.sendLocal(data)
    }

    override val isHost get() = host != null

    /** The code of a Wi-Fi Direct party, null on an ordinary network. */
    @Volatile var directCode: String? = null
        private set
    private var link: DirectLink? = null

    /**
     * Wi-Fi Direct only: the link's and the box's frequencies (MHz), for the
     * diagnostics. Different channels slow the link down (see DirectLink).
     */
    val directFrequencies: Pair<Int, Int>?
        get() = link?.let { it.linkFrequency to it.stationFrequency() }

    @Volatile override var speed = 1
        private set

    override fun setSpeed(speed: Int) {
        val h = host ?: return
        this.speed = speed
        h.setSpeed(speed)
        applyWaits()
    }

    private fun onHostSpeed(value: Int) {
        if (value == speed) return
        speed = value
        applyWaits()
        main.post { if (!closed) listener.onSpeed(this, value) }
    }
    /** Where the others can reach the host (shown in case they don't find it by themselves). */
    val hostPort get() = host?.port ?: 0

    override val label: String
        get() {
            val kind = if (directCode != null) "Direct" else "Local"
            if (directCode != null && host == null && myId < 0) return "$kind : connexion…"
            val base = if (isHost) "$kind (hôte)" else kind
            return if (latencyMs >= 0) "$base · $latencyMs ms" else base
        }
    override var players: List<NetPlayer> = emptyList()
        private set
    override var myId = -1
        private set

    /** Typical (median) recent round trip between the phones (ms), -1 until measured. */
    @Volatile var latencyMs = -1
        private set

    /** Worst recent round trip (ms), -1 until measured. */
    @Volatile var worstLatencyMs = -1
        private set

    /**
     * True while the games really exchange: replies keep coming (host) or
     * the host's messages do (guest). Not while someone is joining in the
     * game: then the other console doesn't answer yet, and the long waits of
     * an accelerated party stalled the host at a few frames per second
     * until the join failed.
     */
    @Volatile private var exchanging = false
    private var lastMessagesIn = -1
    private var busyChecks = 0

    private val exchangeCheck = object : Runnable {
        override fun run() {
            if (closed) return
            val stats = relay.stats
            val messages = if (isHost) stats[3] else stats[2]
            val busy = lastMessagesIn >= 0 && messages - lastMessagesIn >= EXCHANGE_MIN_MESSAGES
            lastMessagesIn = messages
            busyChecks = if (busy) busyChecks + 1 else 0
            // Two checks in a row (1 s) to start, one quiet check to stop.
            val now = busyChecks >= 2
            if (now != exchanging) {
                exchanging = now
                applyWaits()
            }
            main.postDelayed(this, EXCHANGE_CHECK_MS)
        }
    }

    init {
        main.postDelayed(exchangeCheck, EXCHANGE_CHECK_MS)
        // melonDS's own LAN mode: frames older than a DS frame are stale, and
        // the wait follows the measured delay (see Lan.timeoutForRtt). The
        // online-play timeout setting does not apply here.
        applyWaits()
    }

    private fun onLatency(typicalMs: Int, worstMs: Int) {
        latencyMs = typicalMs
        worstLatencyMs = worstMs
        applyWaits()
    }

    /**
     * At normal speed both consoles keep up and a message that is late is
     * lost: give up quickly. Accelerated, the slower phone falls behind the
     * faster one, and giving up on its late answers made the whole exchange
     * start over (×3 asked, ×0.3 reached): then wait for it instead, so both
     * run at the slower phone's speed. Only once the exchange runs (see
     * [exchanging]): while someone joins, waiting long stalls the host.
     */
    private fun applyWaits() {
        val rtt = latencyMs
        val normal = if (rtt >= 0) Lan.timeoutForRtt(rtt) else 50
        if (speed > 1 && exchanging) {
            relay.setStaleMs(FF_WAIT_MS)
            relay.setTimeoutMs(maxOf(normal, FF_WAIT_MS))
        } else {
            relay.setStaleMs(16)
            relay.setTimeoutMs(normal)
        }
    }

    private val lanListener = object : LanListener {
        override fun onPlayers(players: List<NetPlayer>) {
            main.post {
                if (!closed) {
                    this@LocalSession.players = players
                    listener.onPlayers(this@LocalSession, players)
                }
            }
        }

        override fun onClosed(reason: String) = fail(reason)
    }

    /** Sets up the Wi-Fi Direct link, then calls [start] with the host's address. */
    private fun startDirect(code: String, hosting: Boolean, start: (InetAddress) -> Unit) {
        directCode = code
        link = DirectLink(app, hosting, code, onReady = { if (!closed) start(it) }, onFailed = ::fail)
    }

    private fun startHost(name: String, game: String, announce: Boolean = true) {
        locks.acquire()
        val h = try {
            LanHost(name, game, deliver = { relay.receive(it) }, listener = lanListener, onLatency = ::onLatency)
        } catch (e: Exception) {
            fail("Impossible d'ouvrir la partie locale : $e")
            return
        }
        host = h
        myId = 0
        relay.setLocalId(0)
        if (announce) register(name, game, h.port)
    }

    private fun startJoin(address: InetAddress, port: Int, name: String, game: String) {
        locks.acquire()
        val c = try {
            LanClient(
                address, port, name, game,
                deliver = { relay.receive(it) },
                connectedMask = { relay.connectedMask },
                onJoined = { id ->
                    myId = id
                    relay.setLocalId(id)
                },
                listener = lanListener,
                onLatency = ::onLatency,
                onSpeed = { onHostSpeed(it.coerceIn(1, 3)) },
            )
        } catch (e: Exception) {
            fail("Impossible de rejoindre la partie : $e")
            return
        }
        client = c
        c.start()
    }

    /** Announces the party with Android's network service discovery (mDNS). */
    private fun register(name: String, game: String, port: Int) {
        val manager = app.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = "DS $name".take(60)
            serviceType = Lan.NSD_TYPE
            setPort(port)
            setAttribute("v", Lan.PROTOCOL.toString())
            setAttribute("name", name.take(20))
            setAttribute("game", game.take(60))
        }
        val registration = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {}
            override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {}
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
        }
        try {
            manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration)
            nsd = manager
            nsdRegistration = registration
        } catch (_: Exception) {
            // The broadcast discovery still works.
        }
    }

    /** Not used: the wait follows the measured delay. */
    override fun setTimeoutMs(ms: Int) {}

    override fun close() {
        if (closed) return
        closed = true
        main.removeCallbacks(exchangeCheck)
        relay.setLocalId(-1)
        shutdown()
    }

    private fun shutdown() {
        nsdRegistration?.let { r -> try { nsd?.unregisterService(r) } catch (_: Exception) {} }
        nsdRegistration = null
        host?.close()
        client?.close()
        locks.release()
        // Last, so that the others hear that we leave.
        link?.let { l -> main.postDelayed({ l.close() }, DirectLink.CLOSE_DELAY_MS) }
        link = null
    }

    private fun fail(reason: String) {
        relay.setLocalId(-1)
        main.post {
            if (!closed) {
                closed = true
                shutdown()
                listener.onClosed(this, reason)
            }
        }
    }
}

/**
 * Finds the parties hosted on the local networks, with both broadcasts and
 * Android's service discovery (some routers let only one of them through).
 * [onFound] is called on the main thread, possibly several times per host.
 */
class LocalBrowser(context: Context, private val onFound: (LanHostInfo) -> Unit) {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private val locks = NetLocks(app)
    private val broadcast: LanDiscovery?
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var nsdListener: NsdManager.DiscoveryListener? = null
    // Before Android 14, NsdManager resolves one service at a time.
    private val toResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    init {
        locks.acquire()
        broadcast = try {
            LanDiscovery { info -> found(info) }
        } catch (_: Exception) {
            null
        }
        startNsd()
    }

    private fun found(info: LanHostInfo) {
        main.post { if (!closed) onFound(info) }
    }

    private fun startNsd() {
        val manager = nsd ?: return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, error: Int) {}
            override fun onStopDiscoveryFailed(type: String, error: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post {
                    if (closed) return@post
                    toResolve.addLast(info)
                    resolveNext()
                }
            }
        }
        try {
            manager.discoverServices(Lan.NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
            nsdListener = l
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION") // the replacement needs Android 14
    private fun resolveNext() {
        val manager = nsd ?: return
        if (resolving || closed) return
        val next = toResolve.removeFirstOrNull() ?: return
        resolving = true
        try {
            manager.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, error: Int) = done()
                override fun onServiceResolved(info: NsdServiceInfo) {
                    val attrs = info.attributes
                    fun attr(k: String) = attrs[k]?.toString(Charsets.UTF_8) ?: ""
                    val address = info.host
                    if (address != null && attr("v") == Lan.PROTOCOL.toString()) {
                        found(LanHostInfo(address, info.port, attr("name").ifEmpty { info.serviceName }, attr("game"), 0))
                    }
                    done()
                }

                fun done() {
                    main.post {
                        resolving = false
                        resolveNext()
                    }
                }
            })
        } catch (_: Exception) {
            resolving = false
        }
    }

    fun close() {
        if (closed) return
        closed = true
        broadcast?.close()
        nsdListener?.let { l -> try { nsd?.stopServiceDiscovery(l) } catch (_: Exception) {} }
        locks.release()
    }
}

/**
 * Wi-Fi in low-latency mode (no doze between packets) and reception of
 * broadcasts/mDNS, which many phones filter out to save battery.
 */
private class NetLocks(context: Context) {
    private val wifi = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    @Suppress("DEPRECATION")
    fun acquire() {
        val w = wifi ?: return
        try {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            else WifiManager.WIFI_MODE_FULL_HIGH_PERF
            wifiLock = w.createWifiLock(mode, "ndsemu:local-play").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {
        }
        try {
            multicastLock = w.createMulticastLock("ndsemu:local-play").apply { setReferenceCounted(false); acquire() }
        } catch (_: Exception) {
        }
    }

    fun release() {
        try { wifiLock?.release() } catch (_: Exception) {}
        try { multicastLock?.release() } catch (_: Exception) {}
        wifiLock = null
        multicastLock = null
    }
}

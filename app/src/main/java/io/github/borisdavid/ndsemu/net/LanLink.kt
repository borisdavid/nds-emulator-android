/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom

/**
 * Local play over the same Wi-Fi network (or a phone's hotspot): no server,
 * no internet. One phone hosts, the others join it; everything goes in UDP
 * datagrams straight between the phones, which keeps the delay to a few
 * milliseconds.
 *
 * The emulated DS wireless messages are exactly those of online play (see
 * RelayBackend.h and server/src/index.js): the host phone plays the part of
 * the relay server, for its own console (player 0) and for the others. On
 * top of them, a few control messages (types 0x10 and up) handle joining,
 * leaving and lost phones; they are repeated regularly, so a lost datagram
 * is never a problem.
 *
 * Plain Java networking only (no Android classes), so that it can be tested
 * on a PC (see app/src/test).
 */
object Lan {
    /** Bumped when the messages change; other versions are refused. */
    const val PROTOCOL = 2
    /** The host's game port (another one is taken if it is busy). */
    const val GAME_PORT = 47820
    /** Where hosts answer "who is there?" broadcasts. */
    const val DISCOVERY_PORT = 47821
    /** For Android's network service discovery (mDNS). */
    const val NSD_TYPE = "_ndsemu._udp."

    const val MAX_PLAYERS = 16

    // DS wireless messages (same as online play).
    internal const val MSG_FRAME = 1
    internal const val MSG_BEGIN = 2
    internal const val MSG_END = 3
    internal const val MSG_LEFT = 4
    internal const val BROADCAST = 0xFF

    // Control messages. All start with [type][MAGIC], to ignore stray traffic.
    internal const val HELLO = 0x10    // joiner -> host: [proto][token: 4][name][game]
    internal const val WELCOME = 0x11  // host -> joiner: [id][roster]
    internal const val ROSTER = 0x12   // host -> all, every second: [roster]
    internal const val PING = 0x13     // joiner -> host, every second: [wireless 0/1]
    internal const val BYE = 0x14      // either way: leaving
    internal const val REFUSED = 0x15  // host -> joiner: [reason]
    internal const val PROBE = 0x16    // either way: [time: 4], answered at once with
    internal const val ECHO = 0x17     //   [time: 4] (the same), to measure the delay
    internal const val AWAKE = 0x18    // either way, every few ms: keeps the Wi-Fi awake (see KeepAwake)
    internal const val SPEED = 0x19    // host -> all, on change and every second: [speed]
    internal const val DISCOVER = 0x20 // anyone -> broadcast: [proto]
    internal const val ANNOUNCE = 0x21 // host -> asker: [proto][port: 2][players][name][game]
    internal const val MAGIC = 0x5A

    internal const val REFUSED_VERSION = 1
    internal const val REFUSED_FULL = 2

    internal const val TICK_MS = 250L
    internal const val ROSTER_EVERY_MS = 1000L
    /** A phone not heard from for this long has left (out of range, app killed...). */
    internal const val LOST_AFTER_MS = 6000L
    internal const val JOIN_GIVE_UP_MS = 5000L

    private val random = SecureRandom()
    internal fun newToken() = random.nextInt()

    internal fun nowMs() = (System.nanoTime() / 1_000_000).toInt()

    /**
     * How long the emulator should wait for the other phones, from the
     * typical (median) round trip: like melonDS's own LAN mode (25 ms) on a
     * good network, longer when the Wi-Fi is slow. Not from the worst one: a
     * single Wi-Fi hiccup used to make every lost message cost 150 ms for
     * several seconds.
     */
    fun timeoutForRtt(rttMs: Int) = (rttMs + 15).coerceIn(25, 150)

    /** The phone's addresses on local networks (Wi-Fi, hotspot), best first. */
    fun localAddresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("ap") || it.name.startsWith("swlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .map { it.hostAddress ?: "" }
            .filter { it.isNotEmpty() }
    } catch (_: Exception) {
        emptyList()
    }

    /** Where to send a "who is there?": every local network, plus the generic broadcast address. */
    internal fun broadcastAddresses(): List<InetAddress> {
        val list = mutableListOf<InetAddress>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (a in nif.interfaceAddresses) a.broadcast?.let { list += it }
            }
        } catch (_: Exception) {
        }
        list += InetAddress.getByName("255.255.255.255")
        return list.distinct()
    }
}

/** What a host announces about itself. */
data class LanHostInfo(
    val address: InetAddress,
    val port: Int,
    val name: String,
    val game: String,
    val players: Int,
) {
    val key get() = "${address.hostAddress}:$port"
}

/** Events of a [LanHost] or [LanClient], on their network thread. */
interface LanListener {
    /** Who is in the party (also on every change of the list). */
    fun onPlayers(players: List<NetPlayer>)
    /** The party ended without us asking (host gone, refused...). */
    fun onClosed(reason: String)
}

/** Round-trip times of the last few probes. */
internal class RttTracker {
    private val samples = IntArray(8) { -1 }
    private var next = 0

    fun add(ms: Int) = synchronized(this) {
        samples[next] = ms.coerceAtLeast(0)
        next = (next + 1) % samples.size
    }

    fun worst(): Int = synchronized(this) { samples.max() }

    /** Median of the measured samples, -1 before the first one. */
    fun typical(): Int = synchronized(this) {
        val measured = samples.filter { it >= 0 }.sorted()
        if (measured.isEmpty()) -1 else measured[measured.size / 2]
    }
}

// ---- Small binary helpers ----

private class Writer {
    val out = ByteArrayOutputStream()
    fun byte(v: Int) = apply { out.write(v and 0xFF) }
    fun short(v: Int) = apply { byte(v); byte(v shr 8) }
    fun int(v: Int) = apply { short(v); short(v shr 16) }
    fun text(s: String) = apply {
        var bytes = s.toByteArray(Charsets.UTF_8)
        if (bytes.size > 255) bytes = bytes.copyOf(255)
        byte(bytes.size)
        out.write(bytes)
    }
    fun bytes(): ByteArray = out.toByteArray()
}

private class Reader(val data: ByteArray, val length: Int, var pos: Int = 0) {
    fun byte(): Int {
        if (pos >= length) throw IndexOutOfBoundsException()
        return data[pos++].toInt() and 0xFF
    }
    fun short() = byte() or (byte() shl 8)
    fun int() = short() or (short() shl 16)
    fun text(): String {
        val n = byte()
        if (pos + n > length) throw IndexOutOfBoundsException()
        val s = String(data, pos, n, Charsets.UTF_8)
        pos += n
        return s
    }
}

private fun Writer.roster(players: List<NetPlayer>, wireless: Int) = apply {
    short(wireless)
    byte(players.size)
    for (p in players) {
        byte(p.id)
        text(p.name)
        text(p.game)
    }
}

private fun Reader.roster(): Pair<List<NetPlayer>, Int> {
    val wireless = short()
    val n = byte()
    val list = (0 until n).map { NetPlayer(byte(), text(), text()) }
    return list to wireless
}

private fun control(type: Int) = Writer().byte(type).byte(Lan.MAGIC)

private fun isControl(data: ByteArray, len: Int) = len >= 2 && (data[0].toInt() and 0xFF) >= 0x10 &&
    (data[1].toInt() and 0xFF) == Lan.MAGIC

private fun offMainThread(block: () -> Unit) = Thread(block, "lan-close").apply { isDaemon = true }.start()

private fun openSocket(port: Int): DatagramSocket {
    val s = DatagramSocket(null)
    s.reuseAddress = true
    s.broadcast = true
    s.bind(InetSocketAddress(port))
    return s.lowLatency()
}

/**
 * Marks our datagrams as "voice" traffic (DSCP EF): Wi-Fi routers and phones
 * (WMM) send them first and with shorter waits, which cuts the delay and its
 * spikes when the network is busy.
 */
private fun DatagramSocket.lowLatency() = apply {
    try {
        trafficClass = 0xB8
    } catch (_: Exception) {
    }
}

/**
 * Phones put their Wi-Fi to sleep between packets (power saving): the router
 * then keeps what arrives for them until the next wake-up, every ~100 ms.
 * That turned each DS exchange into a 60-100 ms round trip, far too slow for
 * the wireless timing, and the other console's replies came too late. A
 * phone that sends something every few milliseconds stays awake, so we do.
 */
private class KeepAwake(private val send: () -> Unit) {
    @Volatile private var running = true

    init {
        Thread({
            while (running) {
                send()
                try {
                    Thread.sleep(KEEP_AWAKE_MS)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }, "lan-awake").urgent().start()
    }

    fun stop() {
        running = false
    }

    companion object {
        const val KEEP_AWAKE_MS = 8L
    }
}

/** Network threads answer the other console right away, even when the phone is busy. */
private fun Thread.urgent() = apply {
    isDaemon = true
    priority = Thread.MAX_PRIORITY
}

// ---- Host ----

/**
 * Hosts a local party: player 0, and the hub between the other phones.
 *
 * [deliver] hands a DS wireless message to our own emulator (NativeRelay.receive).
 */
class LanHost(
    private val name: String,
    private val game: String,
    private val deliver: (ByteArray) -> Unit,
    private val listener: LanListener,
    port: Int = Lan.GAME_PORT,
    /** The worst recent round trip to any phone of the party, in ms. */
    private val onLatency: (typicalMs: Int, worstMs: Int) -> Unit = { _, _ -> },
) {
    private class Peer(
        val id: Int,
        val address: SocketAddress,
        val token: Int,
        val name: String,
        val game: String,
        var lastSeen: Long,
        var wireless: Boolean = false,
        val rtt: RttTracker = RttTracker(),
    )

    private val socket: DatagramSocket = try {
        openSocket(port)
    } catch (_: Exception) {
        openSocket(0)
    }
    private val discovery: DatagramSocket? = try {
        openSocket(Lan.DISCOVERY_PORT)
    } catch (_: Exception) {
        null // another app has it: Android's service discovery still works
    }

    val port: Int get() = socket.localPort

    private val lock = Object()
    private val peers = HashMap<Int, Peer>()
    private var hostWireless = false
    private var speed = 1
    @Volatile private var running = true

    private val threads = listOfNotNull(
        Thread(::gameLoop, "lan-host"),
        discovery?.let { Thread(::discoveryLoop, "lan-discovery") },
    )

    private val awakeMessage = control(Lan.AWAKE).bytes()
    private val keepAwake: KeepAwake

    init {
        socket.soTimeout = Lan.TICK_MS.toInt()
        threads.forEach { it.urgent().start() }
        keepAwake = KeepAwake { if (running) synchronized(lock) { sendToPeers(awakeMessage, except = -1) } }
        listener.onPlayers(players())
    }

    fun players(): List<NetPlayer> = synchronized(lock) {
        listOf(NetPlayer(0, name, game)) + peers.values.sortedBy { it.id }.map { NetPlayer(it.id, it.name, it.game) }
    }

    /** A message from our own emulator (emulation thread). */
    fun sendLocal(data: ByteArray) {
        if (data.size < 2) return
        val type = data[0].toInt() and 0xFF
        synchronized(lock) {
            when (type) {
                Lan.MSG_FRAME -> route(0, data.copyOf())
                Lan.MSG_BEGIN, Lan.MSG_END -> {
                    hostWireless = type == Lan.MSG_BEGIN
                    sendToPeers(byteArrayOf(type.toByte(), 0), except = -1)
                }
            }
        }
    }

    /**
     * Makes every console of the party run at [value] times the normal
     * speed. Repeated every second, so a lost datagram is soon repaired.
     */
    fun setSpeed(value: Int) {
        synchronized(lock) { speed = value }
        // Android forbids network calls on the main thread.
        offMainThread {
            synchronized(lock) {
                if (!running) return@synchronized
                val msg = speedMessage()
                repeat(2) { sendToPeers(msg, except = -1) }
            }
        }
    }

    // Must hold lock.
    private fun speedMessage() = control(Lan.SPEED).byte(speed).bytes()

    fun close() {
        if (!running) return
        running = false
        keepAwake.stop()
        // Android forbids network calls on the main thread.
        offMainThread {
            synchronized(lock) {
                val bye = control(Lan.BYE).bytes()
                repeat(2) { sendToPeers(bye, except = -1) }
                peers.clear()
            }
            socket.close()
            discovery?.close()
        }
    }

    // Must hold lock. [msg] is a frame whose byte 1 is the target; it becomes the sender.
    private fun route(sender: Int, msg: ByteArray) {
        val target = msg[1].toInt() and 0xFF
        msg[1] = sender.toByte()
        when {
            target == Lan.BROADCAST -> {
                if (sender != 0) deliver(msg)
                sendToPeers(msg, except = sender)
            }
            target == sender -> {}
            target == 0 -> deliver(msg)
            else -> peers[target]?.let { send(msg, it.address) }
        }
    }

    private fun sendToPeers(msg: ByteArray, except: Int) {
        for (p in peers.values) if (p.id != except) send(msg, p.address)
    }

    private fun send(msg: ByteArray, to: SocketAddress) {
        try {
            socket.send(DatagramPacket(msg, msg.size, to))
        } catch (_: Exception) {
            // closed, or the network went away: the timeouts handle it
        }
    }

    private fun wirelessMask(): Int {
        var mask = if (hostWireless) 1 else 0
        for (p in peers.values) if (p.wireless) mask = mask or (1 shl p.id)
        return mask
    }

    private fun rosterMessage(type: Int, id: Int = -1): ByteArray {
        val w = control(type)
        if (id >= 0) w.byte(id)
        return w.roster(players(), wirelessMask()).bytes()
    }

    private fun gameLoop() {
        val buf = ByteArray(4096)
        var lastRoster = 0L
        while (running) {
            val packet = DatagramPacket(buf, buf.size)
            try {
                socket.receive(packet)
                handle(packet)
            } catch (_: SocketTimeoutException) {
            } catch (_: Exception) {
                if (!running) break
            }
            val now = System.currentTimeMillis()
            if (now - lastRoster >= Lan.ROSTER_EVERY_MS) {
                lastRoster = now
                tick(now)
            }
        }
    }

    private fun tick(now: Long) {
        var changed = false
        synchronized(lock) {
            val lost = peers.values.filter { now - it.lastSeen > Lan.LOST_AFTER_MS }
            for (p in lost) {
                removePeer(p)
                changed = true
            }
            sendToPeers(rosterMessage(Lan.ROSTER), except = -1)
            sendToPeers(speedMessage(), except = -1)
            sendToPeers(control(Lan.PROBE).int(Lan.nowMs()).bytes(), except = -1)
        }
        if (changed) listener.onPlayers(players())
    }

    // Must hold lock.
    private fun removePeer(p: Peer) {
        peers.remove(p.id)
        val left = byteArrayOf(Lan.MSG_LEFT.toByte(), p.id.toByte())
        deliver(left)
        sendToPeers(left, except = -1)
    }

    private fun handle(packet: DatagramPacket) {
        val data = packet.data
        val len = packet.length
        if (len < 2) return
        val from = packet.socketAddress
        val now = System.currentTimeMillis()

        if (isControl(data, len)) {
            val r = Reader(data, len, 2)
            try {
                when (data[0].toInt() and 0xFF) {
                    Lan.HELLO -> hello(r, from, now)
                    Lan.PROBE -> send(control(Lan.ECHO).int(r.int()).bytes(), from)
                    Lan.AWAKE -> {}
                    Lan.ECHO -> {
                        val rtt = Lan.nowMs() - r.int()
                        val (typical, worst) = synchronized(lock) {
                            val p = peers.values.find { it.address == from } ?: return
                            p.lastSeen = now
                            p.rtt.add(rtt)
                            peers.values.maxOf { it.rtt.typical() } to peers.values.maxOf { it.rtt.worst() }
                        }
                        onLatency(typical, worst)
                    }
                    Lan.PING -> {
                        val wireless = r.byte() != 0
                        synchronized(lock) {
                            val p = peers.values.find { it.address == from } ?: return
                            p.lastSeen = now
                            // Repairs a lost "wireless on/off" message.
                            if (p.wireless != wireless) {
                                p.wireless = wireless
                                val msg = byteArrayOf((if (wireless) Lan.MSG_BEGIN else Lan.MSG_END).toByte(), p.id.toByte())
                                deliver(msg)
                                sendToPeers(msg, except = p.id)
                            }
                        }
                    }
                    Lan.BYE -> {
                        val gone = synchronized(lock) {
                            peers.values.find { it.address == from }?.also { removePeer(it) }
                        }
                        if (gone != null) {
                            listener.onPlayers(players())
                            synchronized(lock) { sendToPeers(rosterMessage(Lan.ROSTER), except = -1) }
                        }
                    }
                }
            } catch (_: IndexOutOfBoundsException) {
            }
            return
        }

        // DS wireless message from a phone of the party.
        val type = data[0].toInt() and 0xFF
        synchronized(lock) {
            val p = peers.values.find { it.address == from } ?: return
            p.lastSeen = now
            when (type) {
                Lan.MSG_FRAME -> route(p.id, data.copyOf(len))
                Lan.MSG_BEGIN, Lan.MSG_END -> {
                    p.wireless = type == Lan.MSG_BEGIN
                    val msg = byteArrayOf(type.toByte(), p.id.toByte())
                    deliver(msg)
                    sendToPeers(msg, except = p.id)
                }
            }
        }
    }

    private fun hello(r: Reader, from: SocketAddress, now: Long) {
        val proto = r.byte()
        val token = r.int()
        val name = r.text().take(20).ifBlank { "Joueur" }
        val game = r.text().take(60)
        if (proto != Lan.PROTOCOL) {
            send(control(Lan.REFUSED).byte(Lan.REFUSED_VERSION).bytes(), from)
            return
        }
        val joined: Boolean
        synchronized(lock) {
            val known = peers.values.find { it.address == from }
            if (known != null && known.token == token) {
                // Our welcome was lost: say it again.
                known.lastSeen = now
                send(rosterMessage(Lan.WELCOME, known.id), from)
                return
            }
            // Same address, new token: the app restarted. Start afresh.
            known?.let { removePeer(it) }
            val id = (1 until Lan.MAX_PLAYERS).firstOrNull { it !in peers }
            if (id == null) {
                send(control(Lan.REFUSED).byte(Lan.REFUSED_FULL).bytes(), from)
                return
            }
            peers[id] = Peer(id, from, token, name, game, now)
            send(rosterMessage(Lan.WELCOME, id), from)
            if (speed != 1) send(speedMessage(), from)
            // Who already has the DS wireless on.
            if (hostWireless) send(byteArrayOf(Lan.MSG_BEGIN.toByte(), 0), from)
            for (o in peers.values) if (o.id != id && o.wireless) send(byteArrayOf(Lan.MSG_BEGIN.toByte(), o.id.toByte()), from)
            sendToPeers(rosterMessage(Lan.ROSTER), except = id)
            joined = true
        }
        if (joined) listener.onPlayers(players())
    }

    private fun discoveryLoop() {
        val sock = discovery ?: return
        val buf = ByteArray(512)
        while (running) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                sock.receive(packet)
                if (!isControl(buf, packet.length) || (buf[0].toInt() and 0xFF) != Lan.DISCOVER) continue
                val count = synchronized(lock) { peers.size + 1 }
                val answer = control(Lan.ANNOUNCE).byte(Lan.PROTOCOL).short(port).byte(count).text(name).text(game).bytes()
                // From the game socket, so that the asker sees the right port and address.
                send(answer, packet.socketAddress)
            } catch (_: Exception) {
                if (!running) break
            }
        }
    }
}

// ---- Joining ----

/**
 * Joins a party hosted by another phone at [host]:[port].
 *
 * [onJoined] gets our player number, before any DS message is delivered.
 * [connectedMask] reads which players our emulator believes have their
 * wireless on (NativeRelay.connectedMask), to repair lost messages.
 */
class LanClient(
    host: InetAddress,
    port: Int,
    name: String,
    game: String,
    private val deliver: (ByteArray) -> Unit,
    private val connectedMask: () -> Int,
    private val onJoined: (Int) -> Unit,
    private val listener: LanListener,
    /** The worst recent round trip to the host, in ms. */
    private val onLatency: (typicalMs: Int, worstMs: Int) -> Unit = { _, _ -> },
    /** The host changed the game speed (network thread, possibly repeated). */
    private val onSpeed: (Int) -> Unit = {},
) {
    private val rtt = RttTracker()
    private val hostAddress = InetSocketAddress(host, port)
    private val socket = DatagramSocket().lowLatency()
    private val token = Lan.newToken()
    private val hello = control(Lan.HELLO).byte(Lan.PROTOCOL).int(token).text(name).text(game).bytes()

    @Volatile private var running = true
    @Volatile var myId = -1
        private set
    @Volatile private var wireless = false
    private var players: List<NetPlayer> = emptyList()
    // Wireless differences seen in the previous roster, fixed if they last.
    private var suspect = 0

    init {
        socket.soTimeout = Lan.TICK_MS.toInt()
    }

    private var keepAwake: KeepAwake? = null

    fun start() {
        Thread(::loop, "lan-client").urgent().start()
        val awake = control(Lan.AWAKE).bytes()
        keepAwake = KeepAwake { if (running && myId >= 0) send(awake) }
    }

    /** A message from our own emulator (emulation thread). */
    fun sendLocal(data: ByteArray) {
        if (data.isEmpty()) return
        when (data[0].toInt() and 0xFF) {
            Lan.MSG_BEGIN -> wireless = true
            Lan.MSG_END -> wireless = false
        }
        if (myId >= 0) send(data)
    }

    fun close() {
        if (!running) return
        running = false
        keepAwake?.stop()
        // Android forbids network calls on the main thread.
        offMainThread {
            val bye = control(Lan.BYE).bytes()
            repeat(2) { send(bye) }
            socket.close()
        }
    }

    private fun send(msg: ByteArray) {
        try {
            socket.send(DatagramPacket(msg, msg.size, hostAddress))
        } catch (_: Exception) {
        }
    }

    private fun fail(reason: String) {
        if (!running) return
        running = false
        keepAwake?.stop()
        socket.close()
        listener.onClosed(reason)
    }

    private fun loop() {
        try {
            socket.connect(hostAddress) // only the host's datagrams get in
        } catch (e: Exception) {
            fail("Impossible de joindre l'autre téléphone ($e).")
            return
        }
        val buf = ByteArray(4096)
        val start = System.currentTimeMillis()
        var lastHeard = start
        var lastSent = 0L
        while (running) {
            val now = System.currentTimeMillis()
            if (myId < 0) {
                if (now - start > Lan.JOIN_GIVE_UP_MS) {
                    fail("L'autre téléphone ne répond pas. Vérifie que vous êtes sur le même réseau Wi-Fi et qu'il héberge toujours la partie.")
                    return
                }
                if (now - lastSent >= 300) {
                    lastSent = now
                    send(hello)
                }
            } else {
                if (now - lastHeard > Lan.LOST_AFTER_MS) {
                    fail("La connexion avec le téléphone hôte a été perdue.")
                    return
                }
                if (now - lastSent >= Lan.ROSTER_EVERY_MS / 2) {
                    lastSent = now
                    send(control(Lan.PING).byte(if (wireless) 1 else 0).bytes())
                    send(control(Lan.PROBE).int(Lan.nowMs()).bytes())
                }
            }

            val packet = DatagramPacket(buf, buf.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: Exception) {
                if (running) fail("La connexion avec le téléphone hôte a été perdue.")
                return
            }
            val len = packet.length
            if (len < 2) continue
            lastHeard = System.currentTimeMillis()

            if (!isControl(buf, len)) {
                if (myId >= 0) deliver(buf.copyOf(len))
                continue
            }
            val r = Reader(buf, len, 2)
            try {
                when (buf[0].toInt() and 0xFF) {
                    Lan.WELCOME -> {
                        val id = r.byte()
                        val (list, mask) = r.roster()
                        if (myId < 0) {
                            myId = id
                            onJoined(id)
                            // The game may already have its wireless on.
                            if (wireless) send(byteArrayOf(Lan.MSG_BEGIN.toByte(), Lan.BROADCAST.toByte()))
                        }
                        roster(list, mask)
                    }
                    Lan.PROBE -> send(control(Lan.ECHO).int(r.int()).bytes())
                    Lan.ECHO -> {
                        rtt.add(Lan.nowMs() - r.int())
                        onLatency(rtt.typical(), rtt.worst())
                    }
                    Lan.SPEED -> if (myId >= 0) onSpeed(r.byte())
                    Lan.ROSTER -> if (myId >= 0) {
                        val (list, mask) = r.roster()
                        roster(list, mask)
                    }
                    Lan.REFUSED -> {
                        fail(
                            when (r.byte()) {
                                Lan.REFUSED_VERSION -> "L'autre téléphone n'a pas la même version de l'application. Installez tous les deux la dernière version."
                                Lan.REFUSED_FULL -> "Cette partie est complète."
                                else -> "L'autre téléphone a refusé la connexion."
                            },
                        )
                        return
                    }
                    Lan.BYE -> {
                        fail("Le téléphone hôte a arrêté la partie.")
                        return
                    }
                }
            } catch (_: IndexOutOfBoundsException) {
            }
        }
    }

    private fun roster(list: List<NetPlayer>, mask: Int) {
        // Repair lost "wireless on/off" and "left" messages, once the
        // difference shows in two rosters in a row (a message may simply
        // still be on its way).
        val ours = connectedMask() and (1 shl myId).inv()
        val theirs = mask and (1 shl myId).inv()
        val diff = ours xor theirs
        val fix = diff and suspect
        suspect = diff
        for (id in 0 until Lan.MAX_PLAYERS) {
            if (fix and (1 shl id) == 0) continue
            val on = theirs and (1 shl id) != 0
            val type = when {
                on -> Lan.MSG_BEGIN
                list.any { it.id == id } -> Lan.MSG_END
                else -> Lan.MSG_LEFT
            }
            deliver(byteArrayOf(type.toByte(), id.toByte()))
        }
        if (list != players) {
            players = list
            listener.onPlayers(list)
        }
    }
}

// ---- Finding hosts ----

/** Looks for hosts on the local networks with broadcasts, until [close]. */
class LanDiscovery(private val onFound: (LanHostInfo) -> Unit) {
    private val socket = DatagramSocket().apply {
        broadcast = true
        soTimeout = Lan.TICK_MS.toInt()
    }
    @Volatile private var running = true

    init {
        Thread(::loop, "lan-search").apply { isDaemon = true }.start()
    }

    fun close() {
        running = false
        socket.close()
    }

    private fun loop() {
        val ask = control(Lan.DISCOVER).byte(Lan.PROTOCOL).bytes()
        val buf = ByteArray(512)
        var lastAsk = 0L
        while (running) {
            val now = System.currentTimeMillis()
            if (now - lastAsk >= 1000) {
                lastAsk = now
                for (a in Lan.broadcastAddresses()) {
                    try {
                        socket.send(DatagramPacket(ask, ask.size, a, Lan.DISCOVERY_PORT))
                    } catch (_: Exception) {
                    }
                }
            }
            try {
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                if (!isControl(buf, packet.length) || (buf[0].toInt() and 0xFF) != Lan.ANNOUNCE) continue
                val r = Reader(buf, packet.length, 2)
                if (r.byte() != Lan.PROTOCOL) continue
                val port = r.short()
                val players = r.byte()
                val name = r.text()
                val game = r.text()
                onFound(LanHostInfo(packet.address, port, name, game, players))
            } catch (_: SocketTimeoutException) {
            } catch (_: IndexOutOfBoundsException) {
            } catch (_: Exception) {
                if (!running) break
            }
        }
    }
}

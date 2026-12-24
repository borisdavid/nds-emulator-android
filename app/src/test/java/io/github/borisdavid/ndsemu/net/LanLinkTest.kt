/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Local play between three "phones" on this computer (loopback): one host,
 * two joiners. The emulator side is faked: it records what it receives and
 * keeps the "wireless on" mask like RelayBackend does.
 */
class LanLinkTest {

    private class FakeRelay {
        val received = CopyOnWriteArrayList<ByteArray>()
        @Volatile var mask = 0
        @Volatile var players: List<NetPlayer> = emptyList()
        @Volatile var closed: String? = null

        fun deliver(msg: ByteArray) {
            received += msg
            val id = msg[1].toInt() and 0xFF
            when (msg[0].toInt()) {
                Lan.MSG_BEGIN -> mask = mask or (1 shl id)
                Lan.MSG_END, Lan.MSG_LEFT -> mask = mask and (1 shl id).inv()
            }
        }

        fun frames() = received.filter { it[0].toInt() == Lan.MSG_FRAME }

        val listener = object : LanListener {
            override fun onPlayers(players: List<NetPlayer>) {
                this@FakeRelay.players = players
            }

            override fun onClosed(reason: String) {
                closed = reason
            }
        }
    }

    private val toClose = mutableListOf<() -> Unit>()

    @After
    fun tearDown() = toClose.reversed().forEach { it() }

    private fun waitFor(what: String, timeoutMs: Long = 5000, check: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (!check()) {
            if (System.currentTimeMillis() > end) throw AssertionError("Timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun frame(target: Int, payload: String): ByteArray {
        val body = payload.toByteArray()
        val msg = ByteArray(13 + body.size)
        msg[0] = Lan.MSG_FRAME.toByte()
        msg[1] = target.toByte()
        System.arraycopy(body, 0, msg, 13, body.size)
        return msg
    }

    private fun payload(msg: ByteArray) = String(msg, 13, msg.size - 13)

    private fun startHost(relay: FakeRelay) =
        LanHost("Hôte", "Jeu", relay::deliver, relay.listener, port = 0).also { h -> toClose += { h.close() } }

    private fun join(
        host: LanHost,
        relay: FakeRelay,
        name: String,
        onSpeed: (Int) -> Unit = {},
    ): Pair<LanClient, () -> Int> {
        var id = -1
        val c = LanClient(
            InetAddress.getLoopbackAddress(), host.port, name, "Jeu",
            deliver = relay::deliver,
            connectedMask = { relay.mask },
            onJoined = { id = it },
            listener = relay.listener,
            onSpeed = onSpeed,
        )
        toClose += { c.close() }
        c.start()
        waitFor("$name joins") { id >= 0 }
        return c to { id }
    }

    @Test
    fun joinersFollowTheHostSpeed() {
        val host = startHost(FakeRelay())
        val aSpeed = AtomicInteger(1)
        join(host, FakeRelay(), "A", onSpeed = aSpeed::set)
        host.setSpeed(3)
        waitFor("A runs at x3") { aSpeed.get() == 3 }
        // Someone joining an accelerated party gets the speed at once.
        val bSpeed = AtomicInteger(1)
        join(host, FakeRelay(), "B", onSpeed = bSpeed::set)
        waitFor("B runs at x3", timeoutMs = 500) { bSpeed.get() == 3 }
        host.setSpeed(1)
        waitFor("back to normal") { aSpeed.get() == 1 && bSpeed.get() == 1 }
    }

    @Test
    fun framesGoBetweenAllPhones() {
        val hr = FakeRelay()
        val host = startHost(hr)
        val ar = FakeRelay()
        val br = FakeRelay()
        val (a, aId) = join(host, ar, "A")
        val (b, bId) = join(host, br, "B")
        assertEquals(1, aId())
        assertEquals(2, bId())
        waitFor("everybody sees 3 players") { hr.players.size == 3 && ar.players.size == 3 && br.players.size == 3 }
        assertEquals(listOf("Hôte", "A", "B"), ar.players.map { it.name })

        // Wireless on everywhere.
        host.sendLocal(byteArrayOf(Lan.MSG_BEGIN.toByte(), Lan.BROADCAST.toByte()))
        a.sendLocal(byteArrayOf(Lan.MSG_BEGIN.toByte(), Lan.BROADCAST.toByte()))
        b.sendLocal(byteArrayOf(Lan.MSG_BEGIN.toByte(), Lan.BROADCAST.toByte()))
        waitFor("wireless masks") { hr.mask == 0b110 && ar.mask == 0b101 && br.mask == 0b011 }

        // Host broadcasts (a CMD), each joiner answers to the host only.
        host.sendLocal(frame(Lan.BROADCAST, "cmd"))
        waitFor("joiners get the CMD") { ar.frames().size == 1 && br.frames().size == 1 }
        assertEquals("cmd", payload(ar.frames()[0]))
        assertEquals(0, ar.frames()[0][1].toInt()) // sender = host
        a.sendLocal(frame(0, "reply A"))
        b.sendLocal(frame(0, "reply B"))
        waitFor("host gets both replies") { hr.frames().size == 2 }
        assertEquals(setOf("reply A", "reply B"), hr.frames().map(::payload).toSet())
        assertEquals(setOf(1, 2), hr.frames().map { it[1].toInt() }.toSet())
        Thread.sleep(100)
        assertEquals("replies only go to the host", 1, ar.frames().size)

        // A joiner's broadcast reaches the host and the other joiner, not itself.
        a.sendLocal(frame(Lan.BROADCAST, "beacon"))
        waitFor("beacon") { br.frames().size == 2 && hr.frames().size == 3 }
        assertEquals(1, br.frames()[1][1].toInt())
        assertEquals(1, ar.frames().size)

        // Joiner to joiner.
        b.sendLocal(frame(1, "to A"))
        waitFor("direct") { ar.frames().size == 2 }
        assertEquals(2, ar.frames()[1][1].toInt())
    }

    @Test
    fun leavingIsSeenByEveryone() {
        val hr = FakeRelay()
        val host = startHost(hr)
        val ar = FakeRelay()
        val br = FakeRelay()
        val (a, _) = join(host, ar, "A")
        val (b, _) = join(host, br, "B")
        a.sendLocal(byteArrayOf(Lan.MSG_BEGIN.toByte(), Lan.BROADCAST.toByte()))
        waitFor("A's wireless seen") { hr.mask == 0b10 && br.mask == 0b10 }

        a.close()
        waitFor("A left") { hr.players.size == 2 && br.players.size == 2 && hr.mask == 0 && br.mask == 0 }

        host.close()
        waitFor("B sees the host stop") { br.closed != null }
        assertTrue(br.closed!!.contains("arrêté"))
        b.close()
    }

    @Test
    fun lostWirelessMessageIsRepaired() {
        val hr = FakeRelay()
        val host = startHost(hr)
        val ar = FakeRelay()
        val (a, _) = join(host, ar, "A")
        // The host's "wireless on" never reached A (simulated: A's emulator
        // has its mask cleared after the fact). The rosters fix it.
        host.sendLocal(byteArrayOf(Lan.MSG_BEGIN.toByte(), Lan.BROADCAST.toByte()))
        waitFor("begin") { ar.mask == 0b1 }
        ar.mask = 0
        waitFor("repaired within a few rosters", timeoutMs = 4000) { ar.mask == 0b1 }
        a.close()
    }

    @Test
    fun delayIsMeasuredBothWays() {
        val hr = FakeRelay()
        var hostRtt = -1
        val host = LanHost("Hôte", "Jeu", hr::deliver, hr.listener, port = 0, onLatency = { t, _ -> hostRtt = t })
        toClose += { host.close() }
        val ar = FakeRelay()
        var clientRtt = -1
        val c = LanClient(
            InetAddress.getLoopbackAddress(), host.port, "A", "Jeu",
            deliver = ar::deliver, connectedMask = { ar.mask }, onJoined = {}, listener = ar.listener,
            onLatency = { t, _ -> clientRtt = t },
        )
        toClose += { c.close() }
        c.start()
        waitFor("both measure the delay", timeoutMs = 4000) { hostRtt >= 0 && clientRtt >= 0 }
        assertTrue(clientRtt < 100)
        assertEquals(25, Lan.timeoutForRtt(clientRtt.coerceAtMost(10)))
        assertEquals(150, Lan.timeoutForRtt(1000))
    }

    @Test
    fun oneSlowProbeDoesNotSetTheTimeout() {
        val rtt = RttTracker()
        repeat(7) { rtt.add(4) }
        rtt.add(207)
        assertEquals(4, rtt.typical())
        assertEquals(207, rtt.worst())
    }

    @Test
    fun joiningNobodyFails() {
        val relay = FakeRelay()
        val c = LanClient(
            InetAddress.getLoopbackAddress(), 1, "A", "Jeu",
            deliver = relay::deliver, connectedMask = { 0 }, onJoined = {}, listener = relay.listener,
        )
        c.start()
        waitFor("gives up", timeoutMs = 8000) { relay.closed != null }
    }

    @Test
    fun hostIsFoundByBroadcast() {
        val hr = FakeRelay()
        val host = startHost(hr)
        val found = CopyOnWriteArrayList<LanHostInfo>()
        val d = LanDiscovery { found += it }
        toClose += { d.close() }
        try {
            waitFor("discovery", timeoutMs = 4000) { found.any { it.port == host.port } }
        } catch (e: AssertionError) {
            // Some test machines have no broadcast-capable network at all.
            if (Lan.broadcastAddresses().size > 1) throw e
            return
        }
        val info = found.first { it.port == host.port }
        assertEquals("Hôte", info.name)
        assertEquals("Jeu", info.game)
        assertEquals(1, info.players)
    }
}

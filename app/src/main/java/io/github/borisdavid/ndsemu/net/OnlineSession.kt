/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 */
package io.github.borisdavid.ndsemu.net

import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * One online room on the relay server (see server/ in the repository): a
 * WebSocket that carries the emulated DS wireless between the players of the
 * room. Every player joins with the same room code.
 *
 * The listener is called on the main thread.
 */
class OnlineSession(
    serverUrl: String,
    val code: String,
    create: Boolean,
    nickname: String,
    game: String,
    timeoutMs: Int,
    private val listener: NetSession.Listener,
) : NetSession {

    companion object {
        /** Bumped when the messages change; the server refuses other versions. */
        const val PROTOCOL = 1
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // no 0/O, 1/I
        private val random = SecureRandom()

        private val client: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                // Keeps mobile networks and the server from dropping a quiet connection.
                .pingInterval(15, TimeUnit.SECONDS)
                .build()
        }

        fun newRoomCode(): String = (1..5).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")

        /** Accepts what people type: "abc12", " ABC-12 "... Returns null if it can't be a code. */
        fun normalizeCode(text: String): String? =
            text.uppercase().filter { it.isLetterOrDigit() }.takeIf { it.length in 4..8 && it.all { c -> c in 'A'..'Z' || c in '0'..'9' } }

        /** "my-relay.example.workers.dev" -> "wss://my-relay.example.workers.dev". */
        fun webSocketBase(serverUrl: String): String? {
            var url = serverUrl.trim().trimEnd('/')
            if (url.isEmpty()) return null
            url = when {
                url.startsWith("https://") -> "wss://" + url.removePrefix("https://")
                url.startsWith("http://") -> "ws://" + url.removePrefix("http://")
                url.startsWith("wss://") || url.startsWith("ws://") -> url
                else -> "wss://$url"
            }
            return url
        }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var socket: WebSocket? = null
    @Volatile private var closed = false

    override val label get() = "En ligne $code"

    /** Plug this into the emulator with NativeCore.attachRelay. */
    override val relay = NativeRelay { data -> socket?.send(data.toByteString()) }

    override var players: List<NetPlayer> = emptyList()
        private set
    override var myId = -1
        private set

    /** The room's creator (player 0) hosts it. */
    override val isHost get() = myId == 0

    @Volatile override var speed = 1
        private set

    override fun setSpeed(speed: Int) {
        if (!isHost) return
        this.speed = speed
        socket?.send(JSONObject().put("type", "speed").put("speed", speed).toString())
    }

    // Reader thread.
    private fun onHostSpeed(value: Int) {
        val v = value.coerceIn(1, 3)
        if (isHost || v == speed) return
        speed = v
        main.post { if (!closed) listener.onSpeed(this, v) }
    }

    init {
        relay.setTimeoutMs(timeoutMs)
        val base = webSocketBase(serverUrl)
        if (base == null) {
            fail("Aucun serveur de jeu en ligne n'est réglé.")
        } else {
            val url = "$base/room/$code?v=$PROTOCOL" +
                (if (create) "&create=1" else "") +
                "&name=" + URLEncoder.encode(nickname, "UTF-8") +
                "&game=" + URLEncoder.encode(game.take(60), "UTF-8")
            val request = try {
                Request.Builder().url(url).build()
            } catch (e: IllegalArgumentException) {
                null
            }
            if (request == null) fail("L'adresse du serveur n'est pas valide : $serverUrl")
            else socket = client.newWebSocket(request, SocketListener())
        }
    }

    override fun setTimeoutMs(ms: Int) = relay.setTimeoutMs(ms)

    /** Leaves the room (see [NetSession.close]). */
    override fun close() {
        closed = true
        relay.setLocalId(-1)
        socket?.close(1000, null)
        socket = null
    }

    private fun fail(reason: String) {
        relay.setLocalId(-1)
        main.post {
            if (!closed) {
                closed = true
                listener.onClosed(this, reason)
            }
        }
    }

    private inner class SocketListener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!closed) relay.receive(bytes.toByteArray())
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (closed) return
            val msg = try {
                JSONObject(text)
            } catch (_: Exception) {
                return
            }
            when (msg.optString("type")) {
                "welcome", "players" -> {
                    val arr = msg.optJSONArray("players")
                    val list = (0 until (arr?.length() ?: 0)).map {
                        val p = arr!!.getJSONObject(it)
                        NetPlayer(p.optInt("id"), p.optString("name"), p.optString("game"))
                    }
                    if (msg.optString("type") == "welcome") {
                        myId = msg.optInt("id", -1)
                        // Before any game message from the others (same reader thread).
                        relay.setLocalId(myId)
                        onHostSpeed(msg.optInt("speed", 1))
                    }
                    main.post {
                        if (!closed) {
                            players = list
                            listener.onPlayers(this@OnlineSession, list)
                        }
                    }
                }
                "speed" -> onHostSpeed(msg.optInt("speed", 1))
                "error" -> {
                    fail(msg.optString("message", "Erreur du serveur."))
                    webSocket.close(1000, null)
                }
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            fail(
                when (response?.code) {
                    404 -> "Aucun salon avec le code $code. Vérifie le code, ou crée le salon."
                    409 -> "Ce code de salon est déjà pris. Réessaie."
                    403 -> "Ce salon est complet."
                    426 -> "Ton ami et toi n'avez pas la même version de l'application, ou le serveur doit être mis à jour."
                    null -> if (myId >= 0) "La connexion au serveur a été perdue." else
                        "Impossible de joindre le serveur de jeu en ligne. Vérifie la connexion internet et l'adresse du serveur dans les réglages."
                    else -> "Le serveur a refusé la connexion (erreur ${response.code})."
                },
            )
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            fail(reason.ifEmpty { "Le serveur a fermé le salon." })
        }
    }
}

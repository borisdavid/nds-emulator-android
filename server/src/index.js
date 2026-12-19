/*
 * Copyright 2026 nds-emulator-android contributors
 * Licensed under the GNU General Public License v3 or later; see LICENSE.
 *
 * Relay server for online play, as a Cloudflare Worker (free plan is enough).
 *
 * Each room is a Durable Object named after its code. Phones connect with a
 * WebSocket to /room/<CODE>; the server gives each one a player number and
 * passes the emulated DS wireless messages between them. It never looks
 * inside the game data.
 *
 * Messages (binary), phone -> server:
 *   [1][target][...]  a wireless frame for player <target>, 0xFF = everybody
 *   [2][0xFF]         my game turned its wireless on
 *   [3][0xFF]         my game turned its wireless off
 * server -> phone: the same, with byte 1 replaced by the sender's number, and
 *   [4][id]           player <id> left
 * Text (JSON), phone -> server:
 *   {"type":"speed","speed":N}  only from player 0 (the room's creator, its
 *                               host): every console runs N times faster
 * Text (JSON), server -> phone:
 *   {"type":"welcome","id":N,"room":"CODE","players":[{id,name,game}],"speed":N}
 *   {"type":"players","players":[...]}   someone joined or left
 *   {"type":"speed","speed":N}           the host changed the game speed
 */

import { DurableObject } from "cloudflare:workers";

const PROTOCOL = 1;
const MAX_PLAYERS = 16;
const CODE_RE = /^[A-Z0-9]{4,8}$/;

const MSG_FRAME = 1;
const MSG_BEGIN = 2;
const MSG_END = 3;
const MSG_LEFT = 4;
const BROADCAST = 0xff;

function text(status, body) {
  return new Response(body, { status, headers: { "content-type": "text/plain; charset=utf-8" } });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (url.pathname === "/" || url.pathname === "/health") {
      return text(200, `Serveur de jeu en ligne DS Émulateur : OK (protocole ${PROTOCOL})\n`);
    }
    const match = url.pathname.match(/^\/room\/([^/]+)$/);
    if (!match) return text(404, "Introuvable\n");

    const code = decodeURIComponent(match[1]).toUpperCase();
    if (!CODE_RE.test(code)) return text(400, "Code de salon invalide\n");
    if (request.headers.get("Upgrade")?.toLowerCase() !== "websocket") {
      return text(426, "WebSocket attendu\n");
    }
    if (url.searchParams.get("v") !== String(PROTOCOL)) {
      return text(426, "Version de l'application différente de celle du serveur\n");
    }

    const room = env.ROOMS.get(env.ROOMS.idFromName(code));
    return room.fetch(request);
  },
};

export class Room extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    // Keep-alive pings answered without waking the room up (and for free).
    ctx.setWebSocketAutoResponse(new WebSocketRequestResponsePair("ping", "pong"));
    // id -> WebSocket, rebuilt after the object wakes up from hibernation.
    this.sockets = null;
  }

  players() {
    if (!this.sockets) {
      this.sockets = new Map();
      for (const ws of this.ctx.getWebSockets()) {
        const info = ws.deserializeAttachment();
        if (info) this.sockets.set(info.id, ws);
      }
    }
    return this.sockets;
  }

  playerList() {
    return [...this.players().values()]
      .map((ws) => ws.deserializeAttachment())
      .map(({ id, name, game }) => ({ id, name, game }))
      .sort((a, b) => a.id - b.id);
  }

  sendAll(data, except) {
    for (const [id, ws] of this.players()) {
      if (id === except) continue;
      try {
        ws.send(data);
      } catch {
        // closing: its close event will clean up
      }
    }
  }

  // The game speed chosen by the host (player 0), kept with its socket.
  hostSpeed() {
    return this.players().get(0)?.deserializeAttachment()?.speed || 1;
  }

  async fetch(request) {
    const url = new URL(request.url);
    const code = decodeURIComponent(url.pathname.split("/").pop()).toUpperCase();
    const players = this.players();
    const create = url.searchParams.get("create") === "1";

    if (create && players.size > 0) return text(409, "Ce code de salon est déjà utilisé\n");
    if (!create && players.size === 0) return text(404, "Aucun salon avec ce code\n");
    if (players.size >= MAX_PLAYERS) return text(403, "Salon complet\n");

    let id = 0;
    while (players.has(id)) id++;
    const name = (url.searchParams.get("name") || `Joueur ${id + 1}`).slice(0, 20);
    const game = (url.searchParams.get("game") || "").slice(0, 60);

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    this.ctx.acceptWebSocket(server);
    server.serializeAttachment({ id, name, game, wireless: false });
    players.set(id, server);

    const list = this.playerList();
    server.send(JSON.stringify({ type: "welcome", id, room: code, players: list, speed: this.hostSpeed() }));
    // Whose game already has its wireless on.
    for (const [otherId, ws] of players) {
      if (otherId !== id && ws.deserializeAttachment().wireless) {
        server.send(new Uint8Array([MSG_BEGIN, otherId]));
      }
    }
    this.sendAll(JSON.stringify({ type: "players", players: list }), id);

    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    const info = ws.deserializeAttachment();
    if (!info) return;
    if (typeof message === "string") {
      let msg;
      try {
        msg = JSON.parse(message);
      } catch {
        return;
      }
      if (msg?.type === "speed" && info.id === 0) {
        const speed = Math.min(3, Math.max(1, Math.floor(Number(msg.speed)) || 1));
        ws.serializeAttachment({ ...info, speed });
        this.sendAll(JSON.stringify({ type: "speed", speed }), 0);
      }
      return;
    }
    const data = new Uint8Array(message);
    if (data.length < 2) return;

    switch (data[0]) {
      case MSG_FRAME: {
        const target = data[1];
        data[1] = info.id;
        if (target === BROADCAST) {
          this.sendAll(data, info.id);
        } else if (target !== info.id) {
          try {
            this.players().get(target)?.send(data);
          } catch {}
        }
        break;
      }
      case MSG_BEGIN:
      case MSG_END: {
        const wireless = data[0] === MSG_BEGIN;
        if (info.wireless !== wireless) ws.serializeAttachment({ ...info, wireless });
        this.sendAll(new Uint8Array([data[0], info.id]), info.id);
        break;
      }
    }
  }

  leave(ws) {
    const info = ws.deserializeAttachment();
    if (!info || this.players().get(info.id) !== ws) return;
    this.players().delete(info.id);
    this.sendAll(new Uint8Array([MSG_LEFT, info.id]));
    // Without its host, the party goes back to normal speed.
    if (info.id === 0 && info.speed > 1) this.sendAll(JSON.stringify({ type: "speed", speed: 1 }));
    this.sendAll(JSON.stringify({ type: "players", players: this.playerList() }));
  }

  async webSocketClose(ws, code, reason) {
    this.leave(ws);
    try {
      ws.close(1000, "bye");
    } catch {}
  }

  async webSocketError(ws) {
    this.leave(ws);
  }
}

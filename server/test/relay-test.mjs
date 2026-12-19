// End-to-end test of the relay: run `npx wrangler dev` first (or pass the
// server address: node test/relay-test.mjs http://127.0.0.1:8787).
import WebSocket from "ws";
import assert from "node:assert/strict";

const base = (process.argv[2] || "http://127.0.0.1:8787").replace(/^http/, "ws");
const code = "T" + Math.random().toString(36).slice(2, 6).toUpperCase().replace(/[^A-Z0-9]/g, "X");

function connect(query) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`${base}/room/${code}?v=1&${query}`);
    ws.binaryType = "nodebuffer";
    const inbox = [];
    const waiters = [];
    ws.on("message", (data, isBinary) => {
      const msg = isBinary ? [...data] : JSON.parse(data.toString());
      const w = waiters.shift();
      if (w) w(msg);
      else inbox.push(msg);
    });
    ws.next = () =>
      new Promise((res, rej) => {
        if (inbox.length) return res(inbox.shift());
        const t = setTimeout(() => rej(new Error("timeout")), 3000);
        waiters.push((m) => {
          clearTimeout(t);
          res(m);
        });
      });
    ws.on("open", () => resolve(ws));
    ws.on("unexpected-response", (req, res) => reject(new Error(`HTTP ${res.statusCode}`)));
    ws.on("error", reject);
  });
}

const health = await fetch(base.replace(/^ws/, "http") + "/");
assert.equal(health.status, 200);

await assert.rejects(connect("name=X"), /HTTP 404/, "joining a room that does not exist");

const a = await connect("create=1&name=Alice&game=Pokemon");
const welcomeA = await a.next();
assert.equal(welcomeA.type, "welcome");
assert.equal(welcomeA.id, 0);

await assert.rejects(connect("create=1&name=Eve"), /HTTP 409/, "creating a room twice");

// Alice turns her wireless on before Bob arrives.
a.send(Buffer.from([2, 0xff]));
await new Promise((r) => setTimeout(r, 100));

const b = await connect("name=Bob&game=Pokemon");
const welcomeB = await b.next();
assert.equal(welcomeB.id, 1);
assert.deepEqual(welcomeB.players.map((p) => p.name), ["Alice", "Bob"]);
assert.deepEqual(await b.next(), [2, 0], "Bob learns that Alice's wireless is on");
assert.equal((await a.next()).type, "players");

// Broadcast frame from Alice, reply to Alice only from Bob.
a.send(Buffer.from([1, 0xff, 1, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 0xc0]));
assert.deepEqual(await b.next(), [1, 0, 1, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 0xc0]);
b.send(Buffer.from([1, 0, 2, 1, 0, 1, 2, 3, 4, 5, 6, 7, 8, 0xee]));
assert.deepEqual(await a.next(), [1, 1, 2, 1, 0, 1, 2, 3, 4, 5, 6, 7, 8, 0xee]);

// Round trip time through the relay.
const t0 = performance.now();
for (let i = 0; i < 200; i++) {
  a.send(Buffer.from([1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, i]));
  await b.next();
  b.send(Buffer.from([1, 0, 2, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, i]));
  await a.next();
}
console.log(`average round trip through the relay: ${((performance.now() - t0) / 200).toFixed(2)} ms`);

// Game speed: only the host (player 0) sets it, everyone follows.
b.send(JSON.stringify({ type: "speed", speed: 3 }));
a.send(JSON.stringify({ type: "speed", speed: 2 }));
assert.deepEqual(await b.next(), { type: "speed", speed: 2 }, "Bob follows the host's speed");
const c = await connect("name=Carol&game=Pokemon");
const welcomeC = await c.next();
assert.equal(welcomeC.speed, 2, "a newcomer gets the current speed");
assert.equal((await a.next()).type, "players");
assert.equal((await b.next()).type, "players");
c.close();
assert.deepEqual(await a.next(), [4, 2]);
assert.equal((await a.next()).type, "players");
assert.deepEqual(await b.next(), [4, 2]);
assert.equal((await b.next()).type, "players");

b.close();
assert.deepEqual(await a.next(), [4, 1], "Alice learns that Bob left");
assert.equal((await a.next()).players.length, 1);
a.close();
console.log("relay server test: all passed");
process.exit(0);

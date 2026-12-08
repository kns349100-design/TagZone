'use strict';
/**
 * TAG ZONE relay.
 *
 *   host   : wss://HOST/host?code=1234           (the phone that runs the game rules)
 *   player : wss://HOST/join?code=1234
 *
 * The relay knows NOTHING about the game; it only forwards text frames:
 *   player -> host : {"from":"<connId>","d":"<payload>"}   (+ {"from":..,"ev":"open"|"close"})
 *   host -> player : {"to":"<connId>"|"*","d":"<payload>"}  -> the player receives just <payload>
 * If the host leaves, every player is closed with code 4001 ("host left").
 */
const http = require('http');
const { WebSocketServer } = require('ws');

const PORT = process.env.PORT || 8080;
const MAX_PLAYERS_PER_ROOM = 12;
const MAX_ROOMS = 500;
const MAX_FRAME = 64 * 1024;
const ROOM_CODE = /^[0-9]{4,6}$/;

/** code -> { host: WebSocket, clients: Map<connId, WebSocket> } */
const rooms = new Map();
let nextId = 1;

const server = http.createServer((req, res) => {
  if (req.url === '/health' || req.url === '/') {
    res.writeHead(200, { 'content-type': 'application/json' });
    res.end(JSON.stringify({ ok: true, rooms: rooms.size }));
    return;
  }
  res.writeHead(404); res.end();
});

const wss = new WebSocketServer({ server, maxPayload: MAX_FRAME });

function send(ws, text) {
  if (ws.readyState === ws.OPEN) ws.send(text);
}

wss.on('connection', (ws, req) => {
  const url = new URL(req.url, 'http://x');
  const code = url.searchParams.get('code') || '';
  const role = url.pathname;
  ws.isAlive = true;
  ws.on('pong', () => { ws.isAlive = true; });

  if (!ROOM_CODE.test(code)) return ws.close(4000, 'bad code');

  if (role === '/host') {
    if (rooms.has(code)) return ws.close(4009, 'code in use');
    if (rooms.size >= MAX_ROOMS) return ws.close(4013, 'server full');
    const room = { host: ws, clients: new Map() };
    rooms.set(code, room);
    send(ws, JSON.stringify({ ev: 'ready' }));

    ws.on('message', (raw) => {
      let m; try { m = JSON.parse(raw.toString()); } catch { return; }
      if (typeof m.d !== 'string') return;
      if (m.to === '*') { for (const c of room.clients.values()) send(c, m.d); }
      else { const c = room.clients.get(m.to); if (c) send(c, m.d); }
    });
    ws.on('close', () => {
      for (const c of room.clients.values()) c.close(4001, 'host left');
      if (rooms.get(code) === room) rooms.delete(code);
    });
    return;
  }

  if (role === '/join') {
    const room = rooms.get(code);
    if (!room) return ws.close(4004, 'no such room');
    if (room.clients.size >= MAX_PLAYERS_PER_ROOM) return ws.close(4013, 'room full');
    const id = 'c' + (nextId++);
    room.clients.set(id, ws);
    send(room.host, JSON.stringify({ from: id, ev: 'open' }));
    ws.on('message', (raw) => send(room.host, JSON.stringify({ from: id, d: raw.toString() })));
    ws.on('close', () => {
      room.clients.delete(id);
      send(room.host, JSON.stringify({ from: id, ev: 'close' }));
    });
    return;
  }

  ws.close(4000, 'bad path');
});

// drop dead sockets (phones that lost signal) every 20 s
setInterval(() => {
  for (const ws of wss.clients) {
    if (!ws.isAlive) { ws.terminate(); continue; }
    ws.isAlive = false; ws.ping();
  }
}, 20000).unref();

if (require.main === module) {
  server.listen(PORT, () => console.log(`tagzone-relay listening on :${PORT}`));
}
module.exports = { server, rooms };

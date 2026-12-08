'use strict';
const assert = require('assert');
const WebSocket = require('ws');
const { server, rooms } = require('./server');

const open = (url) => new Promise((res, rej) => { const w = new WebSocket(url); w.on('open', () => res(w)); w.on('error', rej); });
const next = (w) => new Promise((res) => w.once('message', (m) => res(m.toString())));
const closed = (w) => new Promise((res) => w.on('close', (c, r) => res([c, r.toString()])));
const tryOpen = (url) => new Promise((res) => { const w = new WebSocket(url); w.on('close', (c) => res(c)); w.on('open', () => {}); w.on('error', () => {}); });

server.listen(0, async () => {
  const base = `ws://127.0.0.1:${server.address().port}`;
  try {
    const hostMsgs = [];
    const hostWs = new WebSocket(`${base}/host?code=1234`);
    hostWs.on('message', (m) => hostMsgs.push(JSON.parse(m.toString())));
    await new Promise((r) => hostWs.on('open', r));
    const host = hostWs;
    assert.strictEqual(await tryOpen(`${base}/host?code=1234`), 4009, 'duplicate code rejected');
    assert.strictEqual(await tryOpen(`${base}/join?code=9999`), 4004, 'unknown room rejected');
    assert.strictEqual(await tryOpen(`${base}/join?code=abc`), 4000, 'bad code rejected');

    await new Promise((r) => setTimeout(r, 50));
    assert.ok(hostMsgs.some((m) => m.ev === 'ready'), 'host gets ready ack');
    const p1 = await open(`${base}/join?code=1234`);
    const p2 = await open(`${base}/join?code=1234`);
    await new Promise((r) => setTimeout(r, 100));
    const ids = hostMsgs.filter((m) => m.ev === 'open').map((m) => m.from);
    assert.strictEqual(ids.length, 2, 'host sees both players');

    p1.send('hello-from-p1');
    await new Promise((r) => setTimeout(r, 100));
    assert.ok(hostMsgs.some((m) => m.from === ids[0] && m.d === 'hello-from-p1'), 'player -> host');

    const to1 = next(p1);
    host.send(JSON.stringify({ to: ids[0], d: 'only-p1' }));
    assert.strictEqual(await to1, 'only-p1', 'host -> one player');

    const a = next(p1), b = next(p2);
    host.send(JSON.stringify({ to: '*', d: 'everyone' }));
    assert.deepStrictEqual([await a, await b], ['everyone', 'everyone'], 'host -> broadcast');

    p2.close();
    await new Promise((r) => setTimeout(r, 100));
    assert.ok(hostMsgs.some((m) => m.from === ids[1] && m.ev === 'close'), 'host sees leave');

    const c1 = closed(p1);
    host.close();
    assert.deepStrictEqual(await c1, [4001, 'host left'], 'players closed when host leaves');
    await new Promise((r) => setTimeout(r, 50));
    assert.strictEqual(rooms.size, 0, 'room removed');
    console.log('relay tests passed');
    process.exit(0);
  } catch (e) { console.error('FAIL', e); process.exit(1); }
});

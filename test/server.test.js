'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const { WebSocket } = require('ws');
const { createAppServer } = require('../server');

function startTestServer() {
  return new Promise((resolve) => {
    const ctx = createAppServer();
    ctx.server.listen(0, '127.0.0.1', () => {
      const addr = ctx.server.address();
      resolve({
        ...ctx,
        port: addr.port,
        baseUrl: `http://127.0.0.1:${addr.port}`,
        wsUrl: `ws://127.0.0.1:${addr.port}`
      });
    });
  });
}

function connectWs(wsUrl) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsUrl);
    const queue = [];
    const waiters = [];

    ws.on('message', (data, isBinary) => {
      const item = isBinary
        ? { isBinary: true, data: Buffer.from(data) }
        : { isBinary: false, data: JSON.parse(data.toString('utf8')) };
      if (waiters.length > 0) {
        const w = waiters.shift();
        w(item);
      } else {
        queue.push(item);
      }
    });

    ws.nextMsg = (timeoutMs = 3000) => {
      if (queue.length > 0) return Promise.resolve(queue.shift());
      return new Promise((res, rej) => {
        const timer = setTimeout(() => rej(new Error('WS message timeout')), timeoutMs);
        waiters.push((val) => {
          clearTimeout(timer);
          res(val);
        });
      });
    };

    ws.sendJson = (obj) => ws.send(JSON.stringify(obj));

    ws.once('open', () => resolve(ws));
    ws.once('error', reject);
  });
}

test('HTTP endpoints and static assets serve properly', async () => {
  const srv = await startTestServer();
  try {
    const healthRes = await fetch(`${srv.baseUrl}/api/health`);
    assert.equal(healthRes.status, 200);
    const health = await healthRes.json();
    assert.equal(health.ok, true);
    assert.equal(health.app, 'FILE TRANSFER');
    assert.equal(health.relayFallbackEnabled, true);

    const iceRes = await fetch(`${srv.baseUrl}/api/ice-config`);
    assert.equal(iceRes.status, 200);
    const ice = await iceRes.json();
    assert.ok(Array.isArray(ice.iceServers) && ice.iceServers.length >= 2);

    const htmlRes = await fetch(`${srv.baseUrl}/`);
    assert.equal(htmlRes.status, 200);
    const html = await htmlRes.text();
    assert.ok(html.includes('FILE TRANSFER'));

    const swRes = await fetch(`${srv.baseUrl}/sw.js`);
    assert.equal(swRes.status, 200);
    assert.equal(swRes.headers.get('service-worker-allowed'), '/');

    const qrRes = await fetch(`${srv.baseUrl}/vendor/qrcode.js`);
    assert.equal(qrRes.status, 200);
  } finally {
    srv.server.close();
  }
});

test('Room creation, 6-digit pairing, WebRTC signaling, and binary streaming relay', async () => {
  const srv = await startTestServer();
  const host = await connectWs(srv.wsUrl);
  const guest = await connectWs(srv.wsUrl);
  const intruder = await connectWs(srv.wsUrl);

  try {
    // 1. Host creates room
    host.sendJson({ type: 'create-room', device: { name: 'MacBook Chrome', os: 'macOS', browser: 'Chrome' } });
    const created = (await host.nextMsg()).data;
    assert.equal(created.type, 'room-created');
    assert.match(created.code, /^[0-9]{6}$/);

    // 2. Guest joins with code
    guest.sendJson({ type: 'join-room', code: created.code, device: { name: 'Android Chrome', os: 'Android', browser: 'Chrome' } });
    const guestJoined = (await guest.nextMsg()).data;
    const hostPeerJoined = (await host.nextMsg()).data;

    assert.equal(guestJoined.type, 'room-joined');
    assert.equal(guestJoined.isInitiator, false);
    assert.equal(guestJoined.peerDevice.name, 'MacBook Chrome');

    assert.equal(hostPeerJoined.type, 'peer-joined');
    assert.equal(hostPeerJoined.isInitiator, true);
    assert.equal(hostPeerJoined.peerDevice.name, 'Android Chrome');

    // 3. Third peer cannot join full room
    intruder.sendJson({ type: 'join-room', code: created.code, device: { name: 'Other', os: 'Windows', browser: 'Edge' } });
    const fullErr = (await intruder.nextMsg()).data;
    assert.equal(fullErr.type, 'room-error');
    assert.equal(fullErr.code, 'ROOM_FULL');

    // 4. Signaling forwarding
    host.sendJson({ type: 'rtc-offer', sdp: { type: 'offer', sdp: 'fake-sdp' } });
    const relayedOffer = (await guest.nextMsg()).data;
    assert.equal(relayedOffer.type, 'rtc-offer');
    assert.equal(relayedOffer.sdp.sdp, 'fake-sdp');

    // 5. High-volume binary streaming relay preserves exact bytes & order
    const chunks = [];
    const totalChunks = 24;
    for (let i = 0; i < totalChunks; i += 1) {
      const buf = crypto.randomBytes(65536); // 64 KB x 24 = 1.5 MB burst
      chunks.push(buf);
      host.send(buf, { binary: true });
    }

    const received = [];
    for (let i = 0; i < totalChunks; i += 1) {
      const msg = await guest.nextMsg(5000);
      assert.equal(msg.isBinary, true);
      received.push(msg.data);
    }

    assert.equal(
      Buffer.compare(Buffer.concat(chunks), Buffer.concat(received)),
      0,
      'Binary relay stream must match byte-for-byte'
    );

    // 6. Leave notifies partner and cleans room
    host.sendJson({ type: 'leave-room' });
    const leftMsg = (await guest.nextMsg()).data;
    assert.equal(leftMsg.type, 'peer-left');
    assert.equal(srv.rooms.size, 0);
  } finally {
    host.close();
    guest.close();
    intruder.close();
    srv.server.close();
  }
});

test('Invalid codes and brute-force rate limiting', async () => {
  const srv = await startTestServer();
  const client = await connectWs(srv.wsUrl);
  try {
    client.sendJson({ type: 'join-room', code: '12ab' });
    const invalidMsg = (await client.nextMsg()).data;
    assert.equal(invalidMsg.type, 'room-error');
    assert.equal(invalidMsg.code, 'INVALID_CODE');

    for (let i = 0; i < 20; i += 1) {
      client.sendJson({ type: 'join-room', code: '999999' });
      const err = (await client.nextMsg()).data;
      assert.equal(err.code, 'ROOM_NOT_FOUND');
    }

    client.sendJson({ type: 'join-room', code: '999999' });
    const rateErr = (await client.nextMsg()).data;
    assert.equal(rateErr.type, 'room-error');
    assert.equal(rateErr.code, 'RATE_LIMITED');
  } finally {
    client.close();
    srv.server.close();
  }
});

test('Bubble Share signaling forwarding and 48KB drag-hover payload cap', async () => {
  const srv = await startTestServer();
  const host = await connectWs(srv.wsUrl);
  const guest = await connectWs(srv.wsUrl);

  try {
    host.sendJson({ type: 'create-room', device: { name: 'Laptop', os: 'Windows', browser: 'Chrome' } });
    const created = (await host.nextMsg()).data;
    guest.sendJson({ type: 'join-room', code: created.code, device: { name: 'Phone', os: 'Android', browser: 'Chrome' } });
    await guest.nextMsg();
    await host.nextMsg();

    // 1. Valid bubble:drag-hover forwards
    host.sendJson({
      type: 'bubble:drag-hover',
      fileName: 'photo.jpg',
      fileSize: 12345,
      fileType: 'image/jpeg',
      tinyPreviewBase64: 'data:image/jpeg;base64,/9j/4AAQ'
    });
    const hoverMsg = (await guest.nextMsg()).data;
    assert.equal(hoverMsg.type, 'bubble:drag-hover');
    assert.equal(hoverMsg.fileName, 'photo.jpg');

    // 2. Oversized > 15KB bubble:drag-hover is dropped and replies SIGNAL_TOO_LARGE
    host.sendJson({
      type: 'bubble:drag-hover',
      fileName: 'huge.jpg',
      tinyPreviewBase64: 'A'.repeat(16 * 1024)
    });
    const errMsg = (await host.nextMsg()).data;
    assert.equal(errMsg.type, 'bubble:error');
    assert.equal(errMsg.reason, 'SIGNAL_TOO_LARGE');

    // 3. Subsequent bubble:drag-cancel forwards without the oversized hover arriving
    host.sendJson({ type: 'bubble:drag-cancel' });
    const cancelMsg = (await guest.nextMsg()).data;
    assert.equal(cancelMsg.type, 'bubble:drag-cancel');

    // 4. bubble:drop-commit forwards
    host.sendJson({ type: 'bubble:drop-commit', fileName: 'photo.jpg', fileSize: 12345, edge: 'right', batchId: 'b1' });
    const commitMsg = (await guest.nextMsg()).data;
    assert.equal(commitMsg.type, 'bubble:drop-commit');
    assert.equal(commitMsg.batchId, 'b1');
  } finally {
    host.close();
    guest.close();
    srv.server.close();
  }
});

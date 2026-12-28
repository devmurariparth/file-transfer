'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { WebSocket } = require('ws');

const stateUrl = pathToFileURL(path.join(__dirname, '..', 'public', 'js', 'bubble-state.js')).href;
const shaUrl = pathToFileURL(path.join(__dirname, '..', 'public', 'js', 'sha256.js')).href;
const overlayUrl = pathToFileURL(path.join(__dirname, '..', 'public', 'js', 'bubble-overlay.js')).href;
const shareUrl = pathToFileURL(path.join(__dirname, '..', 'public', 'js', 'bubble-share.js')).href;
const { createAppServer: createDesktopServer } = require('../../file-transfer-desktop/server-core');

function createMockStorage() {
  const map = new Map();
  return {
    getItem: (k) => (map.has(k) ? map.get(k) : null),
    setItem: (k, v) => { map.set(k, String(v)); }
  };
}

function connectWs(wsUrl) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsUrl);
    const queue = [];
    const waiters = [];
    ws.on('message', (data, isBinary) => {
      const item = isBinary ? { isBinary: true, data } : { isBinary: false, data: JSON.parse(data.toString('utf8')) };
      if (waiters.length > 0) waiters.shift()(item);
      else queue.push(item);
    });
    ws.nextMsg = (timeoutMs = 3000) => {
      if (queue.length > 0) return Promise.resolve(queue.shift());
      return new Promise((res, rej) => {
        const timer = setTimeout(() => rej(new Error('WS timeout')), timeoutMs);
        waiters.push((val) => { clearTimeout(timer); res(val); });
      });
    };
    ws.sendJson = (obj) => ws.send(JSON.stringify(obj));
    ws.once('open', () => resolve(ws));
    ws.once('error', reject);
  });
}

test('5-stage BubbleStateMachine enforces transitions and 3s hover watchdog auto-reset', async () => {
  const { BubbleStateMachine, BUBBLE_STATES } = await import(stateUrl);
  const events = [];
  const sm = new BubbleStateMachine({
    watchdogMs: 90,
    cancelResetMs: 50,
    onStateChange: (next, prev, meta) => events.push({ next, prev, reason: meta.reason || '' })
  });

  // Valid lift -> hover -> heartbeat kick -> watchdog timeout -> CANCELLED -> IDLE
  assert.equal(sm.transition(BUBBLE_STATES.LIFTED, { transferId: 't1' }), true);
  assert.equal(sm.transition(BUBBLE_STATES.EDGE_HOVER, { transferId: 't1', armWatchdog: true }), true);
  // Invalid jump directly from EDGE_HOVER -> COMPLETED blocked
  assert.equal(sm.transition(BUBBLE_STATES.COMPLETED), false);

  await new Promise((r) => setTimeout(r, 55));
  assert.equal(sm.kickWatchdog('t1'), true);
  await new Promise((r) => setTimeout(r, 55));
  assert.equal(sm.state, BUBBLE_STATES.EDGE_HOVER); // still alive because heartbeat kicked it

  // Stop heartbeat -> watchdog auto-cancels and resets to IDLE
  await new Promise((r) => setTimeout(r, 140));
  assert.equal(sm.state, BUBBLE_STATES.IDLE);
  assert.ok(events.some((e) => e.next === BUBBLE_STATES.CANCELLED && e.reason === 'hover-watchdog-timeout'));

  // Full transfer flow
  assert.equal(sm.transition(BUBBLE_STATES.EDGE_HOVER, { transferId: 't2', armWatchdog: false }), true);
  assert.equal(sm.transition(BUBBLE_STATES.TRANSFERRING, { transferId: 't2' }), true);
  assert.equal(sm.transition(BUBBLE_STATES.COMPLETED, { transferId: 't2' }), true);
  assert.equal(sm.state, BUBBLE_STATES.COMPLETED);
  sm.destroy();
});

test('Bubble Share edge detection (16% enter / 22% hysteresis cancel)', async () => {
  const { detectEdgeZone, HOVER_EDGE_RATIO, CANCEL_EDGE_RATIO } = await import(stateUrl);
  assert.equal(HOVER_EDGE_RATIO, 0.16);
  assert.equal(CANCEL_EDGE_RATIO, 0.22);

  assert.equal(detectEdgeZone(0, 1000, null), 'left');
  assert.equal(detectEdgeZone(160, 1000, null), 'left');
  assert.equal(detectEdgeZone(161, 1000, null), null);
  // Hysteresis: while hovering left, stays armed until > 220px
  assert.equal(detectEdgeZone(210, 1000, 'left'), 'left');
  assert.equal(detectEdgeZone(221, 1000, 'left'), null);

  assert.equal(detectEdgeZone(840, 1000, null), 'right');
  assert.equal(detectEdgeZone(839, 1000, null), null);
  assert.equal(detectEdgeZone(790, 1000, 'right'), 'right');
  assert.equal(detectEdgeZone(779, 1000, 'right'), null);
});

test('StreamingSha256 matches Node crypto SHA-256 across empty, small, and chunked buffers', async () => {
  const { StreamingSha256 } = await import(shaUrl);

  assert.equal(
    new StreamingSha256().digestHex(),
    crypto.createHash('sha256').update(Buffer.alloc(0)).digest('hex')
  );

  const sample = crypto.randomBytes(130000);
  const s = new StreamingSha256();
  s.update(sample.subarray(0, 17));
  s.update(sample.subarray(17, 65536));
  s.update(sample.subarray(65536));
  assert.equal(
    s.digestHex(),
    crypto.createHash('sha256').update(sample).digest('hex')
  );
});

test('Bubble Share thumbnail safety filter (<16KB) and compact byte formatting', async () => {
  const { isSafeThumbnail, formatBytesCompact } = await import(overlayUrl);

  assert.equal(isSafeThumbnail('data:image/webp;base64,UklGRg=='), true);
  assert.equal(isSafeThumbnail('data:image/jpeg;base64,/9j/4AAQ'), true);
  assert.equal(isSafeThumbnail('data:image/png;base64,iVBORw0KGgo='), true);
  assert.equal(isSafeThumbnail('javascript:alert(1)'), false);
  assert.equal(isSafeThumbnail('data:image/svg+xml;base64,PHN2Zz4='), false);
  assert.equal(isSafeThumbnail(`data:image/webp;base64,${'A'.repeat(17000)}`), false);
  assert.equal(isSafeThumbnail(''), false);

  assert.equal(formatBytesCompact(0), '0 B');
  assert.equal(formatBytesCompact(512), '512 B');
  assert.equal(formatBytesCompact(2048), '2.00 KB');
  assert.equal(formatBytesCompact(15 * 1024 * 1024), '15.0 MB');
});

test('Saved My Devices registry deduplicates, sanitizes codes, and caps at 10', async () => {
  const { savePairedDevice, loadSavedDevices } = await import(shareUrl);
  const storage = createMockStorage();

  savePairedDevice({ name: 'MacBook Pro', os: 'macOS' }, '12-34-56', storage);
  savePairedDevice({ name: 'MacBook Pro', os: 'macOS' }, '654321', storage);
  let list = loadSavedDevices(storage);
  assert.equal(list.length, 1);
  assert.equal(list[0].lastCode, '654321');

  for (let i = 0; i < 12; i += 1) {
    savePairedDevice({ name: `Device ${i}`, os: 'Windows' }, String(100000 + i), storage);
  }
  list = loadSavedDevices(storage);
  assert.equal(list.length, 10);
  assert.equal(list[0].name, 'Device 11');
});

test('Desktop server-core.js forwards canonical bubble:* events and rejects >15KB hover', async () => {
  const ctx = createDesktopServer();
  await new Promise((res) => ctx.server.listen(0, '127.0.0.1', res));
  const wsUrl = `ws://127.0.0.1:${ctx.server.address().port}`;
  const host = await connectWs(wsUrl);
  const guest = await connectWs(wsUrl);

  try {
    host.sendJson({ type: 'create-room', device: { name: 'Win PC', os: 'Windows' } });
    const created = (await host.nextMsg()).data;
    guest.sendJson({ type: 'join-room', code: created.code, device: { name: 'Pixel', os: 'Android' } });
    await guest.nextMsg();
    await host.nextMsg();

    host.sendJson({ type: 'bubble:hover', transferId: 't1', fileName: 'clip.mp4', fileSize: 4096, edge: 'right' });
    const hover = (await guest.nextMsg()).data;
    assert.equal(hover.type, 'bubble:hover');
    assert.equal(hover.transferId, 't1');

    host.sendJson({ type: 'bubble:heartbeat', transferId: 't1' });
    const hb = (await guest.nextMsg()).data;
    assert.equal(hb.type, 'bubble:heartbeat');

    // >15KB hover is rejected with SIGNAL_TOO_LARGE back to sender
    host.sendJson({ type: 'bubble:hover', transferId: 't2', fileName: 'huge.png', previewDataUrl: 'B'.repeat(16 * 1024) });
    const err = (await host.nextMsg()).data;
    assert.equal(err.type, 'bubble:error');
    assert.equal(err.reason, 'SIGNAL_TOO_LARGE');

    host.sendJson({ type: 'bubble:cancel', transferId: 't1' });
    const cancel = (await guest.nextMsg()).data;
    assert.equal(cancel.type, 'bubble:cancel');

    host.sendJson({ type: 'bubble:commit', transferId: 't1', fileName: 'clip.mp4', edge: 'left', batchId: 'desk1' });
    const commit = (await guest.nextMsg()).data;
    assert.equal(commit.type, 'bubble:commit');
    assert.equal(commit.batchId, 'desk1');
  } finally {
    host.close();
    guest.close();
    ctx.server.close();
  }
});

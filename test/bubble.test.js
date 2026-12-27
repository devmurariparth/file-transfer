'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { WebSocket } = require('ws');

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

test('Bubble Share edge detection thresholds (18% left/right)', async () => {
  const { detectBubbleEdge, EDGE_THRESHOLD_RATIO } = await import(shareUrl);
  assert.equal(EDGE_THRESHOLD_RATIO, 0.18);
  assert.equal(detectBubbleEdge(0, 1000), 'left');
  assert.equal(detectBubbleEdge(180, 1000), 'left');
  assert.equal(detectBubbleEdge(181, 1000), null);
  assert.equal(detectBubbleEdge(500, 1000), null);
  assert.equal(detectBubbleEdge(819, 1000), null);
  assert.equal(detectBubbleEdge(820, 1000), 'right');
  assert.equal(detectBubbleEdge(1000, 1000), 'right');
  assert.equal(detectBubbleEdge(50, 0), null);
});

test('Bubble Share thumbnail safety filter and compact byte formatting', async () => {
  const { isSafeThumbnail, formatBytesCompact } = await import(overlayUrl);

  assert.equal(isSafeThumbnail('data:image/jpeg;base64,/9j/4AAQ'), true);
  assert.equal(isSafeThumbnail('data:image/png;base64,iVBORw0KGgo='), true);
  assert.equal(isSafeThumbnail('data:image/webp;base64,UklGRg=='), true);
  assert.equal(isSafeThumbnail('javascript:alert(1)'), false);
  assert.equal(isSafeThumbnail('data:image/svg+xml;base64,PHN2Zz4='), false);
  assert.equal(isSafeThumbnail(`data:image/jpeg;base64,${'A'.repeat(25000)}`), false);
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

test('Desktop server-core.js forwards bubble:* events and drops oversized >48KB hover', async () => {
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

    host.sendJson({ type: 'bubble:drag-hover', fileName: 'clip.mp4', fileSize: 4096 });
    const hover = (await guest.nextMsg()).data;
    assert.equal(hover.type, 'bubble:drag-hover');
    assert.equal(hover.fileName, 'clip.mp4');

    host.sendJson({ type: 'bubble:drag-hover', fileName: 'too-big.png', tinyPreviewBase64: 'B'.repeat(50 * 1024) });
    host.sendJson({ type: 'bubble:drag-cancel' });
    const cancel = (await guest.nextMsg()).data;
    assert.equal(cancel.type, 'bubble:drag-cancel');

    host.sendJson({ type: 'bubble:drop-commit', fileName: 'clip.mp4', edge: 'left', batchId: 'desk1' });
    const commit = (await guest.nextMsg()).data;
    assert.equal(commit.type, 'bubble:drop-commit');
    assert.equal(commit.batchId, 'desk1');
  } finally {
    host.close();
    guest.close();
    ctx.server.close();
  }
});

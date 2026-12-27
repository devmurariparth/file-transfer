/* Service Worker for zero-RAM streaming downloads of multi-GB files */
'use strict';

const streams = new Map();
const SW_HIGH_WATER = 8 * 1024 * 1024; // 8 MB buffer ceiling inside SW stream
const SW_LOW_WATER = 2 * 1024 * 1024;  // 2 MB resume mark

self.addEventListener('install', (event) => {
  event.waitUntil(self.skipWaiting());
});

self.addEventListener('activate', (event) => {
  event.waitUntil(self.clients.claim());
});

self.addEventListener('message', (event) => {
  const data = event.data;
  if (!data || typeof data !== 'object') return;

  if (data.type === 'PING_SW') {
    if (event.ports && event.ports[0]) {
      event.ports[0].postMessage({ ok: true, version: 1 });
    }
    return;
  }

  if (data.type === 'REGISTER_DOWNLOAD') {
    const port = event.ports && event.ports[0];
    if (!port) return;

    const entry = {
      downloadId: data.downloadId,
      filename: data.filename || 'download.bin',
      size: Number(data.size) || 0,
      mimeType: data.mimeType || 'application/octet-stream',
      port,
      controller: null,
      bufferedBytes: 0,
      pendingChunks: [],
      pausedUpstream: false,
      closed: false,
      errored: false
    };

    streams.set(data.downloadId, entry);

    port.onmessage = (portEvent) => {
      const msg = portEvent.data;
      if (!msg) return;

      if (msg.type === 'CHUNK' && msg.buffer) {
        if (entry.closed || entry.errored) return;
        const chunk = new Uint8Array(msg.buffer);
        if (entry.controller) {
          try {
            entry.controller.enqueue(chunk);
          } catch {
            entry.errored = true;
            return;
          }
          // desiredSize is negative when browser download consumer is backpressured
          const desired = entry.controller.desiredSize;
          if (desired !== null && desired <= -SW_HIGH_WATER && !entry.pausedUpstream) {
            entry.pausedUpstream = true;
            port.postMessage({ type: 'SW_BACKPRESSURE', pause: true });
          }
        } else {
          entry.pendingChunks.push(chunk);
          entry.bufferedBytes += chunk.byteLength;
          if (entry.bufferedBytes >= SW_HIGH_WATER && !entry.pausedUpstream) {
            entry.pausedUpstream = true;
            port.postMessage({ type: 'SW_BACKPRESSURE', pause: true });
          }
        }
      } else if (msg.type === 'END') {
        entry.closed = true;
        if (entry.controller) {
          try {
            entry.controller.close();
          } catch {
            // ignore already closed
          }
          streams.delete(entry.downloadId);
        }
      } else if (msg.type === 'ABORT') {
        entry.errored = true;
        if (entry.controller) {
          try {
            entry.controller.error(new Error(msg.reason || 'Transfer aborted'));
          } catch {
            // ignore
          }
        }
        streams.delete(entry.downloadId);
      }
    };

    port.postMessage({ type: 'REGISTERED', downloadId: data.downloadId });
  }
});

function buildContentDisposition(filename) {
  const cleanName = String(filename || 'file').replace(/[\r\n"/\\]/g, '_');
  const asciiFallback = cleanName.replace(/[^\x20-\x7E]/g, '_') || 'download';
  const encoded = encodeURIComponent(cleanName)
    .replace(/['()*]/g, (c) => '%' + c.charCodeAt(0).toString(16).toUpperCase());
  return `attachment; filename="${asciiFallback}"; filename*=UTF-8''${encoded}`;
}

self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);

  if (url.pathname === '/_sw-keepalive') {
    event.respondWith(new Response(null, { status: 204, headers: { 'Cache-Control': 'no-store' } }));
    return;
  }

  if (!url.pathname.startsWith('/_stream-download/')) return;

  const downloadId = decodeURIComponent(url.pathname.slice('/_stream-download/'.length));
  const entry = streams.get(downloadId);
  if (!entry) {
    event.respondWith(new Response('Download session not found or expired.', { status: 404 }));
    return;
  }

  const stream = new ReadableStream({
    start(controller) {
      entry.controller = controller;
      entry.port.postMessage({ type: 'SW_FETCH_STARTED', downloadId });
      while (entry.pendingChunks.length > 0) {
        controller.enqueue(entry.pendingChunks.shift());
      }
      entry.bufferedBytes = 0;
      if (entry.pausedUpstream) {
        entry.pausedUpstream = false;
        entry.port.postMessage({ type: 'SW_BACKPRESSURE', pause: false });
      }
      if (entry.closed) {
        try {
          controller.close();
        } catch {
          // ignore
        }
        streams.delete(downloadId);
      }
    },
    pull(controller) {
      if (entry.pausedUpstream && (controller.desiredSize === null || controller.desiredSize > -SW_LOW_WATER)) {
        entry.pausedUpstream = false;
        entry.port.postMessage({ type: 'SW_BACKPRESSURE', pause: false });
      }
    },
    cancel() {
      entry.errored = true;
      entry.port.postMessage({ type: 'SW_CANCELLED' });
      streams.delete(downloadId);
    }
  });

  const headers = new Headers({
    'Content-Type': entry.mimeType || 'application/octet-stream',
    'Content-Disposition': buildContentDisposition(entry.filename),
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff'
  });
  if (entry.size > 0) {
    headers.set('Content-Length', String(entry.size));
  }

  event.respondWith(new Response(stream, { status: 200, headers }));
});

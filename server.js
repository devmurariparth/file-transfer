'use strict';

const http = require('http');
const path = require('path');
const fs = require('fs');
const os = require('os');
const crypto = require('crypto');
const express = require('express');
const { WebSocketServer, WebSocket } = require('ws');

const PORT = Number(process.env.PORT || 3000);
const HOST = process.env.HOST || '0.0.0.0';
const PUBLIC_DIR = path.join(__dirname, 'public');

const ROOM_IDLE_TTL_MS = 30 * 60 * 1000; // 30 minutes idle expiry
const HEARTBEAT_INTERVAL_MS = 25 * 1000;
const RELAY_HIGH_WATER_BYTES = 4 * 1024 * 1024; // 4 MB server buffer cap per room
const RELAY_LOW_WATER_BYTES = 1 * 1024 * 1024;  // 1 MB resume threshold

function createAppServer(options = {}) {
  const app = express();

  // Basic security headers without breaking WebRTC / ServiceWorker / OPFS
  app.use((req, res, next) => {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('Referrer-Policy', 'no-referrer');
    next();
  });

  // Ensure Service Worker is never cached stale and has root scope
  app.get('/sw.js', (req, res) => {
    res.setHeader('Cache-Control', 'no-cache, no-store, must-revalidate');
    res.setHeader('Service-Worker-Allowed', '/');
    res.sendFile(path.join(PUBLIC_DIR, 'sw.js'));
  });

  app.get('/vendor/qrcode.js', (req, res) => {
    res.sendFile(require.resolve('qrcode-generator'));
  });

  app.use(express.static(PUBLIC_DIR, {
    etag: true,
    maxAge: '1h',
    setHeaders(res, filePath) {
      if (filePath.endsWith('.html') || filePath.endsWith('.js') || filePath.endsWith('.css')) {
        res.setHeader('Cache-Control', 'no-cache');
      }
    }
  }));

  // Room store & brute-force protection state
  const rooms = new Map();
  const failedJoinAttempts = new Map();

  function resolveAndroidApkPath() {
    const releaseApk = path.resolve(__dirname, '..', 'file-transfer-android', 'app', 'build', 'outputs', 'apk', 'release', 'app-release.apk');
    if (fs.existsSync(releaseApk)) return releaseApk;
    return path.resolve(__dirname, '..', 'file-transfer-android', 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk');
  }

  app.get('/api/config', (req, res) => {
    const rawRepo = String(process.env.GITHUB_REPO || process.env.VITE_GITHUB_REPO || '').trim();
    const validRepo = rawRepo && rawRepo !== 'owner/repo' && /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(rawRepo)
      ? rawRepo
      : '';
    const apkPath = resolveAndroidApkPath();
    const winExePath = path.resolve(__dirname, '..', 'file-transfer-desktop', 'dist', 'FILE-TRANSFER-1.0.0-x64-Setup.exe');
    res.json({
      githubRepo: validRepo,
      releasesUrl: validRepo ? `https://github.com/${validRepo}/releases` : '',
      androidApkAvailable: fs.existsSync(apkPath),
      winExeAvailable: fs.existsSync(winExePath)
    });
  });

  app.get(['/download', '/download/'], (req, res) => {
    res.sendFile(path.join(PUBLIC_DIR, 'download', 'index.html'));
  });

  app.get('/api/health', (req, res) => {
    const apkPath = resolveAndroidApkPath();
    const winExePath = path.resolve(__dirname, '..', 'file-transfer-desktop', 'dist', 'FILE-TRANSFER-1.0.0-x64-Setup.exe');
    res.json({
      ok: true,
      app: 'FILE TRANSFER',
      activeRooms: rooms.size,
      uptimeSeconds: Math.floor(process.uptime()),
      relayFallbackEnabled: true,
      androidApkAvailable: fs.existsSync(apkPath),
      winExeAvailable: fs.existsSync(winExePath)
    });
  });

  app.get('/downloads/file-transfer.apk', (req, res) => {
    const apkPath = resolveAndroidApkPath();
    if (!fs.existsSync(apkPath)) {
      res.status(404).json({ error: 'Android APK not built yet.' });
      return;
    }
    res.download(apkPath, 'FILE-TRANSFER.apk');
  });

  app.get('/downloads/file-transfer-win.exe', (req, res) => {
    const winExePath = path.resolve(__dirname, '..', 'file-transfer-desktop', 'dist', 'FILE-TRANSFER-1.0.0-x64-Setup.exe');
    if (!fs.existsSync(winExePath)) {
      res.status(404).json({ error: 'Windows installer not built yet.' });
      return;
    }
    res.download(winExePath, 'FILE-TRANSFER-Setup.exe');
  });

  app.get('/api/ice-config', async (req, res) => {
    const iceServers = [
      { urls: 'stun:stun.l.google.com:19302' },
      { urls: 'stun:stun1.l.google.com:19302' },
      { urls: 'stun:stun2.l.google.com:19302' },
      { urls: 'stun:stun.cloudflare.com:3478' }
    ];

    if (process.env.TURN_URLS) {
      const urls = process.env.TURN_URLS.split(',').map((u) => u.trim()).filter(Boolean);
      if (urls.length > 0) {
        const turnEntry = { urls };
        if (process.env.TURN_USERNAME) turnEntry.username = process.env.TURN_USERNAME;
        if (process.env.TURN_CREDENTIAL) turnEntry.credential = process.env.TURN_CREDENTIAL;
        iceServers.push(turnEntry);
      }
    }

    if (process.env.METERED_DOMAIN && process.env.METERED_API_KEY) {
      try {
        const controller = new AbortController();
        const timer = setTimeout(() => controller.abort(), 3000);
        const resp = await fetch(
          `https://${process.env.METERED_DOMAIN}/api/v1/turn/credentials?apiKey=${encodeURIComponent(process.env.METERED_API_KEY)}`,
          { signal: controller.signal }
        );
        clearTimeout(timer);
        if (resp.ok) {
          const dynamicServers = await resp.json();
          if (Array.isArray(dynamicServers)) {
            iceServers.push(...dynamicServers);
          }
        }
      } catch {
        // Silently fall back to STUN + WebSocket streaming relay
      }
    }

    res.json({
      iceServers,
      relayFallbackAvailable: true
    });
  });

  // Fallback to index.html for deep links like /?code=123456
  app.get('*', (req, res) => {
    res.sendFile(path.join(PUBLIC_DIR, 'index.html'));
  });

  const server = http.createServer(app);
  const wss = new WebSocketServer({
    server,
    maxPayload: 2 * 1024 * 1024 // 2 MB max per WS frame
  });

  function generateRoomCode() {
    for (let i = 0; i < 30; i += 1) {
      const code = String(crypto.randomInt(100000, 1000000));
      if (!rooms.has(code)) return code;
    }
    throw new Error('Failed to allocate unique room code');
  }

  function sanitizeCode(raw) {
    return String(raw || '').replace(/[^0-9]/g, '').slice(0, 6);
  }

  function sanitizeDeviceMeta(meta) {
    if (!meta || typeof meta !== 'object') {
      return { name: 'Unknown Device', os: 'Unknown', browser: 'Browser' };
    }
    return {
      name: String(meta.name || 'Device').slice(0, 64),
      os: String(meta.os || 'Unknown').slice(0, 32),
      browser: String(meta.browser || 'Browser').slice(0, 32)
    };
  }

  function sendJson(ws, payload) {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify(payload));
    }
  }

  function getClientIp(req) {
    const fwd = req.headers['x-forwarded-for'];
    if (typeof fwd === 'string' && fwd.length > 0) {
      return fwd.split(',')[0].trim();
    }
    return req.socket?.remoteAddress || 'unknown';
  }

  function checkJoinRateLimit(ip) {
    const now = Date.now();
    const record = failedJoinAttempts.get(ip);
    if (!record || now > record.resetAt) {
      return true;
    }
    return record.count < 20;
  }

  function recordFailedJoin(ip) {
    const now = Date.now();
    const record = failedJoinAttempts.get(ip);
    if (!record || now > record.resetAt) {
      failedJoinAttempts.set(ip, { count: 1, resetAt: now + 60 * 1000 });
    } else {
      record.count += 1;
    }
  }

  function getPartner(ws) {
    if (!ws.roomCode) return null;
    const room = rooms.get(ws.roomCode);
    if (!room) return null;
    if (room.hostWs === ws) return room.guestWs || null;
    if (room.guestWs === ws) return room.hostWs || null;
    return null;
  }

  function detachClientFromRoom(ws, reason = 'peer-left') {
    const code = ws.roomCode;
    if (!code) return;
    const room = rooms.get(code);
    ws.roomCode = null;
    ws.role = null;
    if (!room) return;

    const isHost = room.hostWs === ws;
    const isGuest = room.guestWs === ws;
    if (!isHost && !isGuest) return;

    const partner = isHost ? room.guestWs : room.hostWs;
    if (isHost) room.hostWs = null;
    if (isGuest) room.guestWs = null;

    if (partner && partner.readyState === WebSocket.OPEN) {
      sendJson(partner, { type: 'peer-left', reason });
      // Promote remaining participant or keep room open so peer can reconnect
      if (isHost) {
        // Wait briefly or promote guest? Better: keep room code alive for 5 min if host disconnected transiently,
        // or clear partner's partner link cleanly. Actually if host leaves deliberately, close room cleanly.
        if (reason === 'manual-leave') {
          partner.roomCode = null;
          partner.role = null;
          rooms.delete(code);
        }
      }
    }

    if (!room.hostWs && !room.guestWs) {
      rooms.delete(code);
    }
  }

  wss.on('connection', (ws, req) => {
    ws.id = crypto.randomUUID();
    ws.isAlive = true;
    ws.clientIp = getClientIp(req);
    ws.roomCode = null;
    ws.role = null;
    ws.relayPausedByServer = false;

    ws.on('pong', () => {
      ws.isAlive = true;
    });

    ws.on('message', (data, isBinary) => {
      // Binary path: streaming WebSocket fallback relay
      if (isBinary) {
        const room = ws.roomCode ? rooms.get(ws.roomCode) : null;
        if (!room) return;
        room.lastActivity = Date.now();
        const partner = getPartner(ws);
        if (!partner || partner.readyState !== WebSocket.OPEN) return;

        partner.send(data, { binary: true });

        // Enforce server-side backpressure so Node never buffers GBs in RAM
        if (partner.bufferedAmount > RELAY_HIGH_WATER_BYTES && !ws.relayPausedByServer) {
          ws.relayPausedByServer = true;
          sendJson(ws, { type: 'relay-backpressure', pause: true });

          const checkDrain = setInterval(() => {
            if (ws.readyState !== WebSocket.OPEN || partner.readyState !== WebSocket.OPEN) {
              clearInterval(checkDrain);
              ws.relayPausedByServer = false;
              return;
            }
            if (partner.bufferedAmount <= RELAY_LOW_WATER_BYTES) {
              clearInterval(checkDrain);
              ws.relayPausedByServer = false;
              sendJson(ws, { type: 'relay-backpressure', pause: false });
            }
          }, 25);
          checkDrain.unref();
        }
        return;
      }

      // JSON signaling & control path
      let msg;
      try {
        msg = JSON.parse(data.toString('utf8'));
      } catch {
        return;
      }
      if (!msg || typeof msg.type !== 'string') return;

      if (msg.type === 'ping') {
        sendJson(ws, { type: 'pong', ts: msg.ts || Date.now() });
        const room = ws.roomCode ? rooms.get(ws.roomCode) : null;
        if (room) room.lastActivity = Date.now();
        return;
      }

      if (msg.type === 'create-room') {
        detachClientFromRoom(ws, 'manual-leave');
        const code = generateRoomCode();
        const hostMeta = sanitizeDeviceMeta(msg.device);
        rooms.set(code, {
          code,
          hostWs: ws,
          guestWs: null,
          hostMeta,
          guestMeta: null,
          createdAt: Date.now(),
          lastActivity: Date.now()
        });
        ws.roomCode = code;
        ws.role = 'host';
        sendJson(ws, { type: 'room-created', code, clientId: ws.id });
        return;
      }

      if (msg.type === 'join-room') {
        if (!checkJoinRateLimit(ws.clientIp)) {
          sendJson(ws, { type: 'room-error', code: 'RATE_LIMITED', message: 'Too many invalid attempts. Please wait a minute.' });
          return;
        }

        const code = sanitizeCode(msg.code);
        if (code.length !== 6) {
          sendJson(ws, { type: 'room-error', code: 'INVALID_CODE', message: 'Enter a valid 6-digit code.' });
          return;
        }

        const room = rooms.get(code);
        if (!room) {
          recordFailedJoin(ws.clientIp);
          sendJson(ws, { type: 'room-error', code: 'ROOM_NOT_FOUND', message: 'No active transfer session found for this code.' });
          return;
        }

        if (room.hostWs === ws) {
          sendJson(ws, { type: 'room-error', code: 'SELF_JOIN', message: 'Cannot join your own session from the same tab.' });
          return;
        }

        if (room.guestWs && room.guestWs.readyState === WebSocket.OPEN && room.guestWs !== ws) {
          sendJson(ws, { type: 'room-error', code: 'ROOM_FULL', message: 'This code is already connected to another device.' });
          return;
        }

        if (!room.hostWs || room.hostWs.readyState !== WebSocket.OPEN) {
          rooms.delete(code);
          sendJson(ws, { type: 'room-error', code: 'ROOM_NOT_FOUND', message: 'Sender disconnected before connection.' });
          return;
        }

        detachClientFromRoom(ws, 'manual-leave');
        const guestMeta = sanitizeDeviceMeta(msg.device);
        room.guestWs = ws;
        room.guestMeta = guestMeta;
        room.lastActivity = Date.now();
        ws.roomCode = code;
        ws.role = 'guest';

        sendJson(ws, {
          type: 'room-joined',
          code,
          clientId: ws.id,
          peerDevice: room.hostMeta,
          isInitiator: false
        });

        sendJson(room.hostWs, {
          type: 'peer-joined',
          code,
          peerDevice: guestMeta,
          isInitiator: true
        });
        return;
      }

      if (msg.type === 'leave-room') {
        detachClientFromRoom(ws, 'manual-leave');
        return;
      }

      // Forward peer-to-peer signaling & relay control messages
      const allowedRelayTypes = new Set([
        'rtc-offer',
        'rtc-answer',
        'ice-candidate',
        'rtc-restart',
        'transport-mode',
        'relay-control',
        'bubble:hover',
        'bubble:heartbeat',
        'bubble:cancel',
        'bubble:commit',
        'bubble:complete',
        'bubble:error',
        'bubble:drag-hover',
        'bubble:drag-cancel',
        'bubble:drop-commit'
      ]);

      if (allowedRelayTypes.has(msg.type)) {
        if ((msg.type === 'bubble:hover' || msg.type === 'bubble:drag-hover') && data.length > 15 * 1024) {
          sendJson(ws, { type: 'bubble:error', transferId: msg.transferId || null, reason: 'SIGNAL_TOO_LARGE' });
          return;
        }
        const room = ws.roomCode ? rooms.get(ws.roomCode) : null;
        if (!room) return;
        room.lastActivity = Date.now();
        const partner = getPartner(ws);
        if (partner && partner.readyState === WebSocket.OPEN) {
          sendJson(partner, msg);
        }
      }
    });

    ws.on('close', () => {
      detachClientFromRoom(ws, 'disconnect');
    });

    ws.on('error', () => {
      detachClientFromRoom(ws, 'error');
    });
  });

  // Periodic WebSocket heartbeat + idle room cleanup
  const cleanupTimer = setInterval(() => {
    const now = Date.now();
    for (const client of wss.clients) {
      if (client.isAlive === false) {
        client.terminate();
        continue;
      }
      client.isAlive = false;
      client.ping();
    }

    for (const [code, room] of rooms.entries()) {
      if (now - room.lastActivity > ROOM_IDLE_TTL_MS) {
        if (room.hostWs) sendJson(room.hostWs, { type: 'room-error', code: 'ROOM_EXPIRED', message: 'Session expired due to inactivity.' });
        if (room.guestWs) sendJson(room.guestWs, { type: 'room-error', code: 'ROOM_EXPIRED', message: 'Session expired due to inactivity.' });
        if (room.hostWs) {
          room.hostWs.roomCode = null;
          room.hostWs.role = null;
        }
        if (room.guestWs) {
          room.guestWs.roomCode = null;
          room.guestWs.role = null;
        }
        rooms.delete(code);
      }
    }

    for (const [ip, record] of failedJoinAttempts.entries()) {
      if (now > record.resetAt) failedJoinAttempts.delete(ip);
    }
  }, HEARTBEAT_INTERVAL_MS);
  cleanupTimer.unref();

  server.on('close', () => {
    clearInterval(cleanupTimer);
    wss.close();
  });

  return { app, server, wss, rooms };
}

function getLanUrls(port) {
  const urls = [];
  const interfaces = os.networkInterfaces();
  for (const name of Object.keys(interfaces)) {
    for (const iface of interfaces[name] || []) {
      if (iface.family === 'IPv4' && !iface.internal) {
        urls.push(`http://${iface.address}:${port}`);
      }
    }
  }
  return urls;
}

if (require.main === module) {
  const { server } = createAppServer();
  server.listen(PORT, HOST, () => {
    console.log('\n  ફાઇલ ટ્રાન્સફર (File Transfer) Server Running');
    console.log(`  Local:   http://localhost:${PORT}`);
    for (const lanUrl of getLanUrls(PORT)) {
      console.log(`  Network: ${lanUrl}`);
    }
    console.log('');
  });
}

module.exports = { createAppServer };

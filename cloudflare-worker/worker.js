import { DurableObject } from "cloudflare:workers";

const ROOM_IDLE_TTL_MS = 60 * 60 * 1000;
const MAX_SIGNAL_BYTES = 15 * 1024; // Strict <15KB signaling-only limit (no file payloads through Workers)
const RELAY_ALLOWED_TYPES = new Set([
  "rtc-offer",
  "rtc-answer",
  "ice-candidate",
  "rtc-restart",
  "transport-mode",
  "relay-control",
  "bubble:hover",
  "bubble:heartbeat",
  "bubble:cancel",
  "bubble:commit",
  "bubble:complete",
  "bubble:error",
  "bubble:drag-hover",
  "bubble:drag-cancel",
  "bubble:drop-commit"
]);

function generateSixDigitCode() {
  const buf = new Uint32Array(1);
  crypto.getRandomValues(buf);
  const num = 100000 + (buf[0] % 900000);
  return String(num);
}

function sanitizeCode(raw) {
  return String(raw || "").replace(/[^0-9]/g, "").slice(0, 6);
}

function sanitizeDeviceMeta(meta) {
  if (!meta || typeof meta !== "object") {
    return { name: "Connected Device", os: "Unknown", browser: "App" };
  }
  return {
    name: String(meta.name || "Connected Device").slice(0, 64),
    os: String(meta.os || "Unknown").slice(0, 32),
    browser: String(meta.browser || "App").slice(0, 32)
  };
}

function safeJson(obj) {
  return JSON.stringify(obj);
}

export class TransferSignalHub extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.partnerCache = new Map();
    this.failedJoinAttempts = new Map();
    this.lastRoomTouchAt = new Map();

    // Auto-reply exact heartbeat pings at the edge without waking Durable Object from hibernation
    this.ctx.setWebSocketAutoResponse(
      new WebSocketRequestResponsePair('{"type":"ping"}', '{"type":"pong"}')
    );

    this.ctx.blockConcurrencyWhile(async () => {
      this.ctx.storage.sql.exec(
        "CREATE TABLE IF NOT EXISTS rooms (" +
          "code TEXT PRIMARY KEY," +
          "host_id TEXT NOT NULL," +
          "guest_id TEXT," +
          "host_meta TEXT NOT NULL," +
          "guest_meta TEXT," +
          "updated_at INTEGER NOT NULL" +
        ")"
      );
    });
  }

  getSocketById(connId) {
    if (!connId) return null;
    const list = this.ctx.getWebSockets(connId);
    return list && list.length > 0 ? list[0] : null;
  }

  getAttachment(ws) {
    try {
      return ws.deserializeAttachment() || { connId: null, clientIp: "unknown", roomCode: null, role: null };
    } catch {
      return { connId: null, clientIp: "unknown", roomCode: null, role: null };
    }
  }

  setAttachment(ws, att) {
    try {
      ws.serializeAttachment(att);
    } catch {
      // ignore if socket closed mid-operation
    }
  }

  getPartnerSocket(ws) {
    const att = this.getAttachment(ws);
    if (!att.roomCode || !att.connId) return null;

    let partnerId = this.partnerCache.get(att.connId) || null;
    if (!partnerId) {
      const row = this.ctx.storage.sql
        .exec("SELECT host_id, guest_id FROM rooms WHERE code = ?", att.roomCode)
        .toArray()[0];
      if (!row) return null;
      partnerId = row.host_id === att.connId ? row.guest_id : (row.guest_id === att.connId ? row.host_id : null);
      if (partnerId) {
        this.partnerCache.set(att.connId, partnerId);
        this.partnerCache.set(partnerId, att.connId);
      }
    }
    return this.getSocketById(partnerId);
  }

  touchRoom(code, force = false) {
    if (!code) return;
    const now = Date.now();
    const prev = this.lastRoomTouchAt.get(code) || 0;
    if (!force && now - prev < 15_000) return;
    this.lastRoomTouchAt.set(code, now);
    this.ctx.storage.sql.exec("UPDATE rooms SET updated_at = ? WHERE code = ?", now, code);
  }

  checkJoinRateLimit(ip) {
    const now = Date.now();
    const rec = this.failedJoinAttempts.get(ip);
    if (!rec || now > rec.resetAt) return true;
    return rec.count < 20;
  }

  recordFailedJoin(ip) {
    const now = Date.now();
    const rec = this.failedJoinAttempts.get(ip);
    if (!rec || now > rec.resetAt) {
      this.failedJoinAttempts.set(ip, { count: 1, resetAt: now + 60_000 });
    } else {
      rec.count += 1;
    }
  }

  detachClient(ws, reason = "peer-left") {
    const att = this.getAttachment(ws);
    const code = att.roomCode;
    const connId = att.connId;
    if (!code || !connId) return;

    this.setAttachment(ws, { ...att, roomCode: null, role: null });
    this.partnerCache.delete(connId);

    const row = this.ctx.storage.sql
      .exec("SELECT host_id, guest_id FROM rooms WHERE code = ?", code)
      .toArray()[0];
    if (!row) return;

    const isHost = row.host_id === connId;
    const isGuest = row.guest_id === connId;
    if (!isHost && !isGuest) return;

    const partnerId = isHost ? row.guest_id : row.host_id;
    const partnerWs = this.getSocketById(partnerId);
    if (partnerId) {
      this.partnerCache.delete(partnerId);
    }

    if (isHost) {
      this.ctx.storage.sql.exec("DELETE FROM rooms WHERE code = ?", code);
    } else {
      this.ctx.storage.sql.exec("UPDATE rooms SET guest_id = NULL, guest_meta = NULL, updated_at = ? WHERE code = ?", Date.now(), code);
    }

    if (partnerWs) {
      try {
        partnerWs.send(safeJson({ type: "peer-left", reason }));
        if (isHost) {
          const pAtt = this.getAttachment(partnerWs);
          this.setAttachment(partnerWs, { ...pAtt, roomCode: null, role: null });
        }
      } catch {
        // partner socket may already be closed
      }
    }
  }

  async ensureCleanupAlarm() {
    const existing = await this.ctx.storage.getAlarm();
    if (!existing) {
      await this.ctx.storage.setAlarm(Date.now() + 5 * 60_000);
    }
  }

  async alarm() {
    const cutoff = Date.now() - ROOM_IDLE_TTL_MS;
    const expired = this.ctx.storage.sql
      .exec("SELECT code, host_id, guest_id, updated_at FROM rooms WHERE updated_at < ?", cutoff)
      .toArray();

    for (const row of expired) {
      const hostWs = this.getSocketById(row.host_id);
      const guestWs = this.getSocketById(row.guest_id);
      // Keep room alive if both host and guest are still actively connected (e.g. long P2P transfer)
      if (hostWs && hostWs.readyState === WebSocket.OPEN && guestWs && guestWs.readyState === WebSocket.OPEN) {
        this.touchRoom(row.code);
        continue;
      }
      for (const sock of [hostWs, guestWs]) {
        if (sock) {
          try {
            sock.send(safeJson({ type: "room-error", code: "ROOM_EXPIRED", message: "Session expired due to inactivity." }));
            const att = this.getAttachment(sock);
            this.setAttachment(sock, { ...att, roomCode: null, role: null });
          } catch {
            // ignore
          }
        }
      }
      if (row.host_id) this.partnerCache.delete(row.host_id);
      if (row.guest_id) this.partnerCache.delete(row.guest_id);
      this.lastRoomTouchAt.delete(row.code);
      this.ctx.storage.sql.exec("DELETE FROM rooms WHERE code = ?", row.code);
    }

    const now = Date.now();
    for (const [ip, rec] of this.failedJoinAttempts.entries()) {
      if (now > rec.resetAt) this.failedJoinAttempts.delete(ip);
    }

    const remaining = this.ctx.storage.sql.exec("SELECT COUNT(*) AS cnt FROM rooms").toArray()[0];
    if (remaining && remaining.cnt > 0) {
      await this.ctx.storage.setAlarm(Date.now() + 5 * 60_000);
    }
  }

  async fetch(request) {
    if (request.headers.get("Upgrade") !== "websocket") {
      return new Response("Expected WebSocket Upgrade", { status: 426 });
    }

    const clientIp =
      request.headers.get("CF-Connecting-IP") ||
      request.headers.get("X-Forwarded-For")?.split(",")[0]?.trim() ||
      "unknown";

    const pair = new WebSocketPair();
    const [client, server] = Object.values(pair);
    const connId = crypto.randomUUID();

    this.ctx.acceptWebSocket(server, [connId]);
    this.setAttachment(server, {
      connId,
      clientIp,
      roomCode: null,
      role: null
    });

    return new Response(null, { status: 101, webSocket: client });
  }

  async webSocketMessage(ws, message) {
    // Strictly signaling-only: NEVER proxy binary file payloads through Cloudflare Workers
    if (typeof message !== "string") {
      try {
        ws.send(safeJson({
          type: "relay-disabled",
          reason: "Cloudflare Worker is signaling-only (<15KB). Stream files over WebRTC RTCDataChannel."
        }));
      } catch {
        // ignore if socket closed
      }
      return;
    }

    let msg;
    try {
      msg = JSON.parse(message);
    } catch {
      return;
    }
    if (!msg || typeof msg.type !== "string") return;

    const att = this.getAttachment(ws);

    if (msg.type === "ping") {
      ws.send(safeJson({ type: "pong", ts: msg.ts || Date.now() }));
      this.touchRoom(att.roomCode);
      return;
    }

    if (msg.type === "create-room") {
      this.detachClient(ws, "manual-leave");
      let allocated = null;
      for (let i = 0; i < 30; i += 1) {
        const candidate = generateSixDigitCode();
        const exists = this.ctx.storage.sql
          .exec("SELECT 1 FROM rooms WHERE code = ?", candidate)
          .toArray();
        if (exists.length === 0) {
          allocated = candidate;
          break;
        }
      }
      if (!allocated) {
        ws.send(safeJson({ type: "room-error", code: "ALLOC_FAILED", message: "Unable to create room right now." }));
        return;
      }

      const hostMeta = sanitizeDeviceMeta(msg.device);
      const now = Date.now();
      this.ctx.storage.sql.exec(
        "INSERT INTO rooms (code, host_id, guest_id, host_meta, guest_meta, updated_at) VALUES (?, ?, NULL, ?, NULL, ?)",
        allocated,
        att.connId,
        safeJson(hostMeta),
        now
      );
      this.setAttachment(ws, { ...att, roomCode: allocated, role: "host" });
      await this.ensureCleanupAlarm();
      ws.send(safeJson({ type: "room-created", code: allocated, clientId: att.connId }));
      return;
    }

    if (msg.type === "join-room") {
      if (!this.checkJoinRateLimit(att.clientIp)) {
        ws.send(safeJson({ type: "room-error", code: "RATE_LIMITED", message: "Too many invalid attempts. Please wait a minute." }));
        return;
      }

      const code = sanitizeCode(msg.code);
      if (code.length !== 6) {
        ws.send(safeJson({ type: "room-error", code: "INVALID_CODE", message: "Enter a valid 6-digit code." }));
        return;
      }

      const room = this.ctx.storage.sql
        .exec("SELECT code, host_id, guest_id, host_meta FROM rooms WHERE code = ?", code)
        .toArray()[0];
      if (!room) {
        this.recordFailedJoin(att.clientIp);
        ws.send(safeJson({ type: "room-error", code: "ROOM_NOT_FOUND", message: "No active transfer session found for this code." }));
        return;
      }

      if (room.host_id === att.connId) {
        ws.send(safeJson({ type: "room-error", code: "SELF_JOIN", message: "Cannot join your own session." }));
        return;
      }

      const hostWs = this.getSocketById(room.host_id);
      if (!hostWs || hostWs.readyState !== WebSocket.OPEN) {
        this.ctx.storage.sql.exec("DELETE FROM rooms WHERE code = ?", code);
        ws.send(safeJson({ type: "room-error", code: "ROOM_NOT_FOUND", message: "Sender disconnected before connection." }));
        return;
      }

      if (room.guest_id && room.guest_id !== att.connId) {
        const existingGuest = this.getSocketById(room.guest_id);
        if (existingGuest && existingGuest.readyState === WebSocket.OPEN) {
          ws.send(safeJson({ type: "room-error", code: "ROOM_FULL", message: "This code is already connected to another device." }));
          return;
        }
      }

      this.detachClient(ws, "manual-leave");
      const guestMeta = sanitizeDeviceMeta(msg.device);
      this.ctx.storage.sql.exec(
        "UPDATE rooms SET guest_id = ?, guest_meta = ?, updated_at = ? WHERE code = ?",
        att.connId,
        safeJson(guestMeta),
        Date.now(),
        code
      );
      this.setAttachment(ws, { ...att, roomCode: code, role: "guest" });
      this.partnerCache.set(att.connId, room.host_id);
      this.partnerCache.set(room.host_id, att.connId);

      let hostMetaObj;
      try {
        hostMetaObj = JSON.parse(room.host_meta);
      } catch {
        hostMetaObj = { name: "Sender Device", os: "Android", browser: "App" };
      }

      ws.send(safeJson({
        type: "room-joined",
        code,
        clientId: att.connId,
        peerDevice: hostMetaObj,
        isInitiator: false
      }));

      hostWs.send(safeJson({
        type: "peer-joined",
        code,
        peerDevice: guestMeta,
        isInitiator: true
      }));
      return;
    }

    if (msg.type === "leave-room") {
      this.detachClient(ws, "manual-leave");
      return;
    }

    if (RELAY_ALLOWED_TYPES.has(msg.type)) {
      if (msg.type.startsWith("bubble:") && message.length > MAX_SIGNAL_BYTES) {
        ws.send(safeJson({ type: "bubble:error", transferId: msg.transferId || null, reason: "SIGNAL_TOO_LARGE" }));
        return;
      }
      if (message.length > 64 * 1024) {
        return;
      }
      const partner = this.getPartnerSocket(ws);
      if (partner && partner.readyState === WebSocket.OPEN) {
        this.touchRoom(att.roomCode);
        partner.send(message);
      }
    }
  }

  async webSocketClose(ws) {
    this.detachClient(ws, "disconnect");
  }

  async webSocketError(ws) {
    this.detachClient(ws, "error");
  }
}

function corsHeaders() {
  return {
    "Access-Control-Allow-Origin": "*",
    "Access-Control-Allow-Methods": "GET, OPTIONS",
    "Access-Control-Allow-Headers": "Content-Type"
  };
}

async function buildIceConfig(env) {
  const fallbackStun = [
    { urls: "stun:stun.l.google.com:19302" },
    { urls: "stun:stun1.l.google.com:19302" },
    { urls: "stun:stun.cloudflare.com:3478" }
  ];

  const iceServers = [];
  let turnEnabled = false;

  if (env?.CF_TURN_KEY_ID && env?.CF_TURN_API_TOKEN) {
    try {
      const turnResp = await fetch(
        "https://rtc.live.cloudflare.com/v1/turn/keys/" + env.CF_TURN_KEY_ID + "/credentials/generate-ice-servers",
        {
          method: "POST",
          headers: {
            "Authorization": "Bearer " + env.CF_TURN_API_TOKEN,
            "Content-Type": "application/json"
          },
          body: JSON.stringify({ ttl: 43200 })
        }
      );
      if (turnResp.ok) {
        const data = await turnResp.json();
        if (Array.isArray(data?.iceServers)) {
          for (const srv of data.iceServers) {
            const rawUrls = Array.isArray(srv.urls) ? srv.urls : (srv.urls ? [srv.urls] : []);
            const cleanUrls = rawUrls.filter((u) => typeof u === "string" && !u.includes(":53?"));
            if (cleanUrls.length > 0) {
              const entry = { urls: cleanUrls };
              if (srv.username) entry.username = srv.username;
              if (srv.credential) entry.credential = srv.credential;
              iceServers.push(entry);
              if (cleanUrls.some((u) => u.startsWith("turn:") || u.startsWith("turns:"))) {
                turnEnabled = true;
              }
            }
          }
        }
      }
    } catch {
      // fall through cleanly to static TURN / STUN
    }
  }

  for (const stun of fallbackStun) {
    iceServers.push(stun);
  }

  if (env?.TURN_URLS) {
    const urls = String(env.TURN_URLS).split(",").map((s) => s.trim()).filter(Boolean);
    if (urls.length > 0) {
      const entry = { urls };
      if (env.TURN_USERNAME) entry.username = String(env.TURN_USERNAME);
      if (env.TURN_CREDENTIAL) entry.credential = String(env.TURN_CREDENTIAL);
      iceServers.push(entry);
      turnEnabled = true;
    }
  }

  return { iceServers, turnEnabled, relayFallbackAvailable: true };
}

function escapeHtml(str) {
  return String(str)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders() });
    }

    if (request.headers.get("Upgrade") === "websocket") {
      const hubId = env.SIGNAL_HUB.idFromName("apac-v2");
      const hub = env.SIGNAL_HUB.get(hubId, { locationHint: "apac" });
      return hub.fetch(request);
    }

    if (url.pathname === "/api/health") {
      const hasTurn = Boolean(env?.CF_TURN_KEY_ID && env?.CF_TURN_API_TOKEN) || Boolean(env?.TURN_URLS);
      return Response.json(
        {
          ok: true,
          app: "FILE TRANSFER",
          engine: "cloudflare-workers-apac",
          webrtcSignaling: true,
          signalingOnly: true,
          maxSignalBytes: MAX_SIGNAL_BYTES,
          turnEnabled: hasTurn,
          relayFallbackEnabled: false
        },
        { headers: corsHeaders() }
      );
    }

    if (url.pathname === "/api/ice-config") {
      const cfg = await buildIceConfig(env);
      return Response.json(cfg, { headers: corsHeaders() });
    }

    const codeParam = sanitizeCode(url.searchParams.get("code"));
    const deepLink = codeParam.length === 6
      ? "filetransfer://pair?code=" + codeParam + "&srv=" + encodeURIComponent(url.origin)
      : null;

    const actionHtml = deepLink
      ? "<p>Room Code: <strong>" + escapeHtml(codeParam) + '</strong></p><a class="btn" href="' + escapeHtml(deepLink) + '">Open FILE TRANSFER App</a>'
      : "<p>Paste this URL in <strong>FILE TRANSFER &rarr; Remote Server</strong> (or use default 6-digit Remote WebRTC P2P mode in the app).</p>";

    const html = [
      "<!doctype html>",
      '<html lang="en">',
      "<head>",
      '  <meta charset="utf-8" />',
      '  <meta name="viewport" content="width=device-width,initial-scale=1" />',
      "  <title>FILE TRANSFER &mdash; WebRTC P2P Server</title>",
      "  <style>",
      "    body{font-family:system-ui,-apple-system,sans-serif;background:#0f172a;color:#f8fafc;margin:0;padding:24px;display:flex;min-height:100vh;align-items:center;justify-content:center}",
      "    .card{max-width:480px;width:100%;background:#1e293b;border:1px solid #334155;border-radius:20px;padding:24px;box-shadow:0 20px 45px rgba(0,0,0,.35)}",
      "    .badge{display:inline-block;padding:6px 12px;border-radius:999px;background:#065f46;color:#6ee7b7;font-weight:700;font-size:12px}",
      "    h1{margin:12px 0 8px;font-size:22px}",
      "    code{display:block;background:#0f172a;padding:12px;border-radius:10px;border:1px solid #334155;word-break:break-all;font-size:13px;color:#38bdf8}",
      "    .btn{display:inline-block;margin-top:16px;padding:12px 20px;background:#2563eb;color:#fff;text-decoration:none;border-radius:12px;font-weight:700}",
      "    p{color:#cbd5e1;font-size:14px;line-height:1.5}",
      "  </style>",
      "</head>",
      "<body>",
      '  <div class="card">',
      '    <span class="badge">ONLINE &bull; HTTPS + WSS WebRTC P2P</span>',
      "    <h1>FILE TRANSFER Signaling Ready</h1>",
      "    <p>Secure 500+ km WebRTC P2P signaling &amp; E2EE relay fallback server running on Cloudflare Workers + Durable Objects.</p>",
      "    <code>" + escapeHtml(url.origin) + "</code>",
      "    " + actionHtml,
      "  </div>",
      "</body>",
      "</html>"
    ].join("\n");

    return new Response(html, {
      headers: {
        "Content-Type": "text/html; charset=utf-8",
        "X-Content-Type-Options": "nosniff",
        "Referrer-Policy": "no-referrer"
      }
    });
  }
};

/* Dual-Transport High-Speed Transfer Engine:
 * Primary: WebRTC DataChannel (Direct P2P over Internet / LAN)
 * Fallback: WebSocket Binary Streaming Relay (Automatic NAT traversal guarantee)
 */
'use strict';

import { PeerE2eeSession } from './e2ee-helper.js';
import { StreamingSha256 } from './sha256.js';
import { MAX_SIGNAL_BYTES } from './bubble-state.js';

const RTC_HIGH_WATER = 6 * 1024 * 1024;   // 6 MB in-flight window to saturate high-BDP 600km links
const RTC_LOW_WATER = 2 * 1024 * 1024;    // 2 MB drain resume mark
const WS_HIGH_WATER = 2 * 1024 * 1024;    // 2 MB WS relay buffer ceiling
const DEFAULT_CHUNK_SIZE = 65536;         // 64 KB universally safe SCTP frame size
const MID_CHUNK_SIZE = 131072;            // 128 KB when SCTP maxMessageSize >= 128 KB + overhead
const MAX_CHUNK_SIZE = 262144;            // 256 KB when SCTP maxMessageSize >= 256 KB + overhead
const E2EE_FRAME_OVERHEAD = 64;           // 28B FTE1 AES-GCM header+tag + safety margin
const P2P_CONNECT_TIMEOUT_MS = 10000;     // Auto-switch to relay if P2P blocked > 10s

export function detectDeviceInfo() {
  const ua = navigator.userAgent || '';
  let os = 'Desktop';
  if (/iPhone|iPad|iPod/i.test(ua)) os = 'iOS';
  else if (/Android/i.test(ua)) os = 'Android';
  else if (/Macintosh|Mac OS X/i.test(ua)) os = 'macOS';
  else if (/Windows/i.test(ua)) os = 'Windows';
  else if (/Linux/i.test(ua)) os = 'Linux';

  let browser = 'Browser';
  if (/Edg\//i.test(ua)) browser = 'Edge';
  else if (/OPR\//i.test(ua)) browser = 'Opera';
  else if (/Chrome\//i.test(ua) && !/Edg/i.test(ua)) browser = 'Chrome';
  else if (/Safari\//i.test(ua) && !/Chrome/i.test(ua)) browser = 'Safari';
  else if (/Firefox\//i.test(ua)) browser = 'Firefox';

  return {
    name: `${os} ${browser}`,
    os,
    browser
  };
}

export class TransferEngine extends EventTarget {
  constructor({ streamSaver }) {
    super();
    this.streamSaver = streamSaver;
    this.ws = null;
    this.roomCode = null;
    this.role = null;
    this.isInitiator = false;
    this.peerDevice = null;

    this.pc = null;
    this.controlDc = null;
    this.dataDc = null;
    this.iceServers = [];
    this.pendingIceCandidates = [];
    this.makingOffer = false;

    this.transportMode = 'connecting'; // 'connecting' | 'p2p' | 'relay'
    this.chunkSize = DEFAULT_CHUNK_SIZE;
    this.p2pFallbackTimer = null;
    this.e2ee = null;
    this._e2eeCtrlQueue = Promise.resolve();

    // Transfer state
    this.sendQueue = [];
    this.isSendingLoopRunning = false;
    this.sendPaused = false;
    this.remoteFlowPaused = false;
    this.relayBackpressurePaused = false;
    this._resumeWaiters = [];

    // Receiver state
    this.incomingOffers = new Map(); // batchId -> { files, totalSize }
    this.activeReceive = null;       // { meta, sink, receivedBytes, pausedBySw, startedAt }
    this.autoAccept = false;
    this.recvMap = new Map();        // fileId -> record

    // Bubble Share state
    this._seenBubbleEvents = new Set();
    this._pendingBubbleBatches = new Set();
    this.signalingOnly = false;
    this._iceRestartAttempts = 0;

    // Telemetry
    this.pingRttMs = null;
    this._pingInterval = null;
    this._statsInterval = null;
    this.wakeLock = null;
    this.iceCandidateType = '-';
  }

  emit(type, detail = {}) {
    this.dispatchEvent(new CustomEvent(type, { detail }));
  }

  _resolveSignalingBase() {
    const configured = String(
      (typeof window !== 'undefined' && window.__FT_CONFIG__ && window.__FT_CONFIG__.signalingUrl) || ''
    ).trim().replace(/\/+$/, '');
    const host = typeof window !== 'undefined' ? window.location.hostname : '';
    const proto = typeof window !== 'undefined' ? window.location.protocol : '';
    const isTauri = Boolean(typeof window !== 'undefined' && window.desktopApi?.runtime === 'tauri')
      || host === 'tauri.localhost'
      || proto === 'tauri:';
    const isStaticCloud = host.endsWith('.pages.dev') || proto === 'file:';
    if (configured && (isTauri || isStaticCloud)) {
      return configured;
    }
    return '';
  }

  async connectSignaling() {
    if (this.ws && (this.ws.readyState === WebSocket.OPEN || this.ws.readyState === WebSocket.CONNECTING)) {
      return;
    }

    let remoteBase = this._resolveSignalingBase();
    const configured = String(
      (typeof window !== 'undefined' && window.__FT_CONFIG__ && window.__FT_CONFIG__.signalingUrl) || ''
    ).trim().replace(/\/+$/, '');

    let iceFetched = false;
    try {
      const resp = await fetch(`${remoteBase}/api/ice-config`, { cache: 'no-store' });
      if (resp.ok) {
        const cfg = await resp.json();
        this.iceServers = cfg.iceServers || [];
        iceFetched = true;
      }
    } catch {
      // ignore and fall back below
    }

    // If same-origin /api/ice-config is unavailable on a non-local static host, fall back to Cloudflare Worker
    const host = typeof window !== 'undefined' ? window.location.hostname : '';
    if (!iceFetched && !remoteBase && configured && host !== 'localhost' && host !== '127.0.0.1') {
      remoteBase = configured;
      try {
        const resp = await fetch(`${remoteBase}/api/ice-config`, { cache: 'no-store' });
        if (resp.ok) {
          const cfg = await resp.json();
          this.iceServers = cfg.iceServers || [];
        }
      } catch {
        this.iceServers = [{ urls: 'stun:stun.l.google.com:19302' }];
      }
    }
    if (!Array.isArray(this.iceServers) || this.iceServers.length === 0) {
      this.iceServers = [{ urls: 'stun:stun.l.google.com:19302' }];
    }

    let wsUrl;
    if (remoteBase) {
      wsUrl = remoteBase.replace(/^https:\/\//i, 'wss://').replace(/^http:\/\//i, 'ws://');
    } else {
      const proto = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
      wsUrl = `${proto}//${window.location.host}`;
    }

    return new Promise((resolve, reject) => {
      const ws = new WebSocket(wsUrl);
      ws.binaryType = 'arraybuffer';
      this.ws = ws;

      ws.onopen = () => {
        this.emit('signaling-status', { status: 'online' });
        this._startHeartbeat();
        resolve();
      };

      ws.onclose = () => {
        this.emit('signaling-status', { status: 'offline' });
        this._stopHeartbeat();
        if (this.roomCode) {
          this.emit('signaling-lost');
        }
      };

      ws.onerror = (err) => {
        this.emit('signaling-status', { status: 'offline' });
        reject(err);
      };

      ws.onmessage = (event) => {
        if (typeof event.data === 'string') {
          this._handleSignalingJson(event.data);
        } else if (event.data instanceof ArrayBuffer) {
          this._handleIncomingBinaryChunk(event.data);
        }
      };
    });
  }

  _sendWs(payload) {
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify(payload));
    }
  }

  _startHeartbeat() {
    this._stopHeartbeat();
    this._pingInterval = setInterval(() => {
      this._sendWs({ type: 'ping', ts: Date.now() });
    }, 10000);
  }

  _stopHeartbeat() {
    if (this._pingInterval) {
      clearInterval(this._pingInterval);
      this._pingInterval = null;
    }
  }

  async createRoom() {
    await this.connectSignaling();
    this._sendWs({ type: 'create-room', device: detectDeviceInfo() });
  }

  async joinRoom(code) {
    await this.connectSignaling();
    const cleaned = String(code || '').replace(/[^0-9]/g, '').slice(0, 6);
    this._sendWs({ type: 'join-room', code: cleaned, device: detectDeviceInfo() });
  }

  leaveRoom() {
    this._sendWs({ type: 'leave-room' });
    this._resetSessionState();
  }

  _resetSessionState() {
    clearTimeout(this.p2pFallbackTimer);
    if (this._statsInterval) {
      clearInterval(this._statsInterval);
      this._statsInterval = null;
    }
    this.releaseWakeLock();

    if (this.dataDc) {
      try { this.dataDc.close(); } catch {}
    }
    if (this.controlDc) {
      try { this.controlDc.close(); } catch {}
    }
    if (this.pc) {
      try { this.pc.close(); } catch {}
    }
    this.pc = null;
    this.controlDc = null;
    this.dataDc = null;
    this.pendingIceCandidates = [];
    this.roomCode = null;
    this.role = null;
    this.peerDevice = null;
    this.transportMode = 'connecting';
    this.e2ee = null;
    this._e2eeCtrlQueue = Promise.resolve();
    this.sendQueue = [];
    this.isSendingLoopRunning = false;
    this.sendPaused = false;
    this.remoteFlowPaused = false;
    this.relayBackpressurePaused = false;
    if (this.activeReceive && this.activeReceive.sink) {
      this.activeReceive.sink.abort('Session ended').catch(() => {});
    }
    this.activeReceive = null;
    this.incomingOffers.clear();
    this._seenBubbleEvents.clear();
    this._pendingBubbleBatches.clear();
  }

  async _handleSignalingJson(raw) {
    let msg;
    try {
      msg = JSON.parse(raw);
    } catch {
      return;
    }

    switch (msg.type) {
      case 'pong':
        if (msg.ts) {
          this.pingRttMs = Math.max(1, Date.now() - msg.ts);
          this.emit('telemetry-meta', { rttMs: this.pingRttMs, candidateType: this.iceCandidateType });
        }
        break;

      case 'room-created':
        this.roomCode = msg.code;
        this.role = 'host';
        this.emit('room-created', { code: msg.code });
        break;

      case 'room-joined':
        this.roomCode = msg.code;
        this.role = 'guest';
        this.isInitiator = Boolean(msg.isInitiator);
        this.peerDevice = msg.peerDevice;
        this.emit('peer-connected', {
          code: msg.code,
          peerDevice: msg.peerDevice,
          role: 'guest'
        });
        this._setupPeerConnection(false);
        break;

      case 'peer-joined':
        this.isInitiator = Boolean(msg.isInitiator);
        this.peerDevice = msg.peerDevice;
        this.emit('peer-connected', {
          code: this.roomCode,
          peerDevice: msg.peerDevice,
          role: 'host'
        });
        this._setupPeerConnection(true);
        break;

      case 'room-error':
        this.emit('room-error', { code: msg.code, message: msg.message });
        break;

      case 'peer-left':
        this.emit('peer-left', { reason: msg.reason });
        this._resetSessionState();
        break;

      case 'rtc-offer':
        await this._handleRtcOffer(msg.sdp);
        break;

      case 'rtc-answer':
        await this._handleRtcAnswer(msg.sdp);
        break;

      case 'ice-candidate':
        await this._handleRemoteIce(msg.candidate);
        break;

      case 'transport-mode':
        if (msg.mode === 'relay') {
          if (this.signalingOnly) break;
          this.transportMode = 'relay';
          this.iceCandidateType = 'WebSocket Relay';
          clearTimeout(this.p2pFallbackTimer);
          if (this.pc) {
            try { this.pc.close(); } catch {}
            this.pc = null;
          }
          this.emit('transport-changed', { mode: 'relay', candidateType: 'WebSocket Relay' });
          this._ensureE2eeHandshake();
          this.flushPreQueuedFiles();
          this._wakeSenderLoop();
        }
        break;

      case 'relay-disabled':
        this.signalingOnly = true;
        this.emit('telemetry-meta', { signalingOnly: true });
        if (this.transportMode === 'relay') {
          this.transportMode = 'connecting';
          this._setupPeerConnection(this.isInitiator);
        }
        break;

      case 'relay-backpressure':
        this.relayBackpressurePaused = Boolean(msg.pause);
        if (!this.relayBackpressurePaused) this._wakeSenderLoop();
        break;

      case 'relay-control':
        await this._handlePeerControl(msg.payload);
        break;

      case 'bubble:hover':
      case 'bubble:heartbeat':
      case 'bubble:cancel':
      case 'bubble:commit':
      case 'bubble:complete':
      case 'bubble:error':
      case 'bubble:drag-hover':
      case 'bubble:drag-cancel':
      case 'bubble:drop-commit':
        this._emitBubbleSignal(msg.type, msg);
        break;
    }
  }

  _setupPeerConnection(isInitiator) {
    if (this.pc) {
      try { this.pc.close(); } catch {}
    }
    this.transportMode = 'connecting';
    this.emit('transport-changed', { mode: 'connecting', candidateType: '-' });

    const pc = new RTCPeerConnection({
      iceServers: this.iceServers,
      iceCandidatePoolSize: 6
    });
    this.pc = pc;

    pc.onicecandidate = (event) => {
      if (event.candidate) {
        this._sendWs({ type: 'ice-candidate', candidate: event.candidate });
      }
    };

    pc.oniceconnectionstatechange = () => {
      const state = pc.iceConnectionState;
      if (state === 'failed') {
        this.switchToRelay('ICE failed');
      }
    };

    pc.onconnectionstatechange = () => {
      if (pc.connectionState === 'connected') {
        this._inspectSelectedCandidatePair();
      } else if (pc.connectionState === 'failed') {
        this.switchToRelay('Connection failed');
      }
    };

    // Auto-fallback timer if P2P takes >10s (strict carrier CG-NAT without TURN)
    clearTimeout(this.p2pFallbackTimer);
    this.p2pFallbackTimer = setTimeout(() => {
      if (this.transportMode === 'connecting' && this.roomCode) {
        this.switchToRelay('P2P timeout');
      }
    }, P2P_CONNECT_TIMEOUT_MS);

    if (isInitiator) {
      const controlDc = pc.createDataChannel('control', { ordered: true });
      const dataDc = pc.createDataChannel('data', { ordered: true });
      this._bindControlChannel(controlDc);
      this._bindDataChannel(dataDc);
      this._createAndSendOffer();
    } else {
      pc.ondatachannel = (event) => {
        const ch = event.channel;
        if (ch.label === 'control') {
          this._bindControlChannel(ch);
        } else if (ch.label === 'data') {
          this._bindDataChannel(ch);
        }
      };
    }

    if (this._statsInterval) clearInterval(this._statsInterval);
    this._statsInterval = setInterval(() => {
      if (this.transportMode === 'p2p') {
        this._inspectSelectedCandidatePair();
      }
    }, 4000);
  }

  async _createAndSendOffer() {
    if (!this.pc || this.makingOffer) return;
    try {
      this.makingOffer = true;
      const offer = await this.pc.createOffer();
      await this.pc.setLocalDescription(offer);
      this._sendWs({ type: 'rtc-offer', sdp: this.pc.localDescription });
    } catch {
      this.switchToRelay('Offer error');
    } finally {
      this.makingOffer = false;
    }
  }

  async _handleRtcOffer(sdp) {
    if (!this.pc) this._setupPeerConnection(false);
    try {
      await this.pc.setRemoteDescription(new RTCSessionDescription(sdp));
      await this._flushPendingIce();
      const answer = await this.pc.createAnswer();
      await this.pc.setLocalDescription(answer);
      this._sendWs({ type: 'rtc-answer', sdp: this.pc.localDescription });
    } catch {
      this.switchToRelay('Answer error');
    }
  }

  async _handleRtcAnswer(sdp) {
    if (!this.pc) return;
    try {
      await this.pc.setRemoteDescription(new RTCSessionDescription(sdp));
      await this._flushPendingIce();
    } catch {
      this.switchToRelay('Remote answer error');
    }
  }

  async _handleRemoteIce(candidate) {
    if (!this.pc || !this.pc.remoteDescription) {
      this.pendingIceCandidates.push(candidate);
      return;
    }
    try {
      await this.pc.addIceCandidate(new RTCIceCandidate(candidate));
    } catch {
      // Ignore late/stale candidates
    }
  }

  async _flushPendingIce() {
    while (this.pendingIceCandidates.length > 0 && this.pc) {
      const c = this.pendingIceCandidates.shift();
      try {
        await this.pc.addIceCandidate(new RTCIceCandidate(c));
      } catch {
        // ignore
      }
    }
  }

  _bindControlChannel(ch) {
    this.controlDc = ch;
    ch.onopen = () => {
      this._checkP2PReady();
    };
    ch.onmessage = (event) => {
      if (typeof event.data !== 'string') return;
      try {
        const msg = JSON.parse(event.data);
        this._handlePeerControl(msg);
      } catch {
        // ignore malformed JSON
      }
    };
  }

  _bindDataChannel(ch) {
    this.dataDc = ch;
    ch.binaryType = 'arraybuffer';
    ch.bufferedAmountLowThreshold = RTC_LOW_WATER;
    ch.onopen = () => {
      this._negotiateChunkSize();
      this._checkP2PReady();
    };
    ch.onbufferedamountlow = () => {
      this._wakeSenderLoop();
    };
    ch.onmessage = (event) => {
      if (event.data instanceof ArrayBuffer) {
        this._handleIncomingBinaryChunk(event.data);
      }
    };
  }

  _negotiateChunkSize() {
    const maxMsg = this.pc && this.pc.sctp && this.pc.sctp.maxMessageSize;
    if (Number.isFinite(maxMsg) && maxMsg >= MAX_CHUNK_SIZE + E2EE_FRAME_OVERHEAD) {
      this.chunkSize = MAX_CHUNK_SIZE; // 256 KB
    } else if (Number.isFinite(maxMsg) && maxMsg >= MID_CHUNK_SIZE + E2EE_FRAME_OVERHEAD) {
      this.chunkSize = MID_CHUNK_SIZE; // 128 KB
    } else if (Number.isFinite(maxMsg) && maxMsg >= DEFAULT_CHUNK_SIZE + E2EE_FRAME_OVERHEAD) {
      this.chunkSize = DEFAULT_CHUNK_SIZE; // 64 KB
    } else if (Number.isFinite(maxMsg) && maxMsg >= 16384 + E2EE_FRAME_OVERHEAD) {
      this.chunkSize = 16384;
    } else {
      this.chunkSize = DEFAULT_CHUNK_SIZE;
    }
    this._sendPeerControl({ type: 'HELLO_CAPS', maxChunkSize: this.chunkSize });
  }

  _checkP2PReady() {
    if (
      this.controlDc && this.controlDc.readyState === 'open' &&
      this.dataDc && this.dataDc.readyState === 'open'
    ) {
      clearTimeout(this.p2pFallbackTimer);
      // Do not switch transport mid-transfer to avoid out-of-order frames across WS/RTC
      if (this.transportMode === 'relay' && (this.isSendingLoopRunning || this.activeReceive)) {
        return;
      }
      this.transportMode = 'p2p';
      this._inspectSelectedCandidatePair();
      this.emit('transport-changed', { mode: 'p2p', candidateType: this.iceCandidateType, chunkSize: this.chunkSize });
      this._ensureE2eeHandshake();
      this.flushPreQueuedFiles();
      this._wakeSenderLoop();
    }
  }

  async _inspectSelectedCandidatePair() {
    if (!this.pc || typeof this.pc.getStats !== 'function') return;
    try {
      const stats = await this.pc.getStats();
      stats.forEach((report) => {
        if (report.type === 'candidate-pair' && report.state === 'succeeded' && report.nominated) {
          const remoteCand = stats.get(report.remoteCandidateId);
          const localCand = stats.get(report.localCandidateId);
          const type = (localCand && localCand.candidateType) || (remoteCand && remoteCand.candidateType) || 'p2p';
          const labels = {
            host: 'Direct LAN (Host)',
            srflx: 'Direct Internet P2P (STUN)',
            prflx: 'Direct P2P (Peer Reflexive)',
            relay: 'TURN P2P Relay'
          };
          this.iceCandidateType = labels[type] || type;
          if (Number.isFinite(report.currentRoundTripTime)) {
            this.pingRttMs = Math.round(report.currentRoundTripTime * 1000);
          }
          this.emit('telemetry-meta', {
            rttMs: this.pingRttMs,
            candidateType: this.iceCandidateType,
            chunkSize: this.chunkSize
          });
        }
      });
    } catch {
      // ignore stats errors
    }
  }

  switchToRelay(reason = 'manual') {
    if (this.transportMode === 'relay' || !this.roomCode) return;
    if (this.signalingOnly) {
      // Cloudflare Worker is strictly signaling-only: attempt ICE restart instead of proxying files
      if (this.pc && this._iceRestartAttempts < 3) {
        this._iceRestartAttempts += 1;
        try {
          if (typeof this.pc.restartIce === 'function') this.pc.restartIce();
          if (this.isInitiator) this._createAndSendOffer();
        } catch {}
        this.emit('bubble:error', { reason: `Direct WebRTC retry (${this._iceRestartAttempts}/3) — ${reason}` });
      }
      return;
    }
    clearTimeout(this.p2pFallbackTimer);
    if (this.pc) {
      try { this.pc.close(); } catch {}
      this.pc = null;
    }
    this.transportMode = 'relay';
    this.chunkSize = DEFAULT_CHUNK_SIZE;
    this.iceCandidateType = 'WebSocket Relay';
    this._sendWs({ type: 'transport-mode', mode: 'relay', reason });
    this.emit('transport-changed', { mode: 'relay', candidateType: 'WebSocket Relay', chunkSize: this.chunkSize });
    this._ensureE2eeHandshake();
    this.flushPreQueuedFiles();
    this._wakeSenderLoop();
  }

  _sendRawPeerControl(payload) {
    if (this.transportMode === 'p2p' && this.controlDc && this.controlDc.readyState === 'open') {
      this.controlDc.send(JSON.stringify(payload));
    } else {
      this._sendWs({ type: 'relay-control', payload });
    }
  }

  async _ensureE2eeHandshake() {
    if (!PeerE2eeSession.isSupported() || this.e2ee || !this.roomCode) return;
    this.e2ee = new PeerE2eeSession(this.roomCode);
    const hello = await this.e2ee.init();
    this._sendRawPeerControl({ type: 'E2EE_HELLO', v: 1, pubKey: hello.pubKey, nonce: hello.nonce });
  }

  _sendPeerControl(payload) {
    if (payload && payload.type === 'E2EE_HELLO') {
      this._sendRawPeerControl(payload);
      return;
    }
    this._e2eeCtrlQueue = this._e2eeCtrlQueue.then(async () => {
      if (this.e2ee && this.e2ee.isEstablished) {
        const { seq, ct } = await this.e2ee.encryptControlJson(payload);
        this._sendRawPeerControl({ type: 'E2EE_CTRL', seq, ct });
      } else {
        this._sendRawPeerControl(payload);
      }
    }).catch(() => {});
  }

  async acquireWakeLock() {
    if (!('wakeLock' in navigator) || this.wakeLock) return false;
    try {
      this.wakeLock = await navigator.wakeLock.request('screen');
      this.wakeLock.addEventListener('release', () => {
        this.wakeLock = null;
        this.emit('wakelock-changed', { active: false });
      });
      this.emit('wakelock-changed', { active: true });
      return true;
    } catch {
      return false;
    }
  }

  async releaseWakeLock() {
    if (this.wakeLock) {
      try { await this.wakeLock.release(); } catch {}
      this.wakeLock = null;
      this.emit('wakelock-changed', { active: false });
    }
  }

  _normalizeBubbleType(bubbleType) {
    if (bubbleType === 'bubble:drag-hover') return 'bubble:hover';
    if (bubbleType === 'bubble:drag-cancel') return 'bubble:cancel';
    if (bubbleType === 'bubble:drop-commit') return 'bubble:commit';
    return bubbleType;
  }

  sendBubbleEvent(bubbleType, payload = {}) {
    const canonical = this._normalizeBubbleType(bubbleType);
    const allowed = new Set([
      'bubble:hover',
      'bubble:heartbeat',
      'bubble:cancel',
      'bubble:commit',
      'bubble:complete',
      'bubble:error'
    ]);
    if (!allowed.has(canonical)) return;
    if (!this.roomCode) return;

    const eventId = payload.eventId || `b_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
    const transferId = payload.transferId || payload.batchId || eventId;
    const previewDataUrl = typeof payload.previewDataUrl === 'string'
      ? payload.previewDataUrl
      : (typeof payload.tinyPreviewBase64 === 'string' ? payload.tinyPreviewBase64 : '');

    let safePayload = {
      ...payload,
      eventId,
      transferId,
      previewDataUrl: previewDataUrl.length <= 13000 ? previewDataUrl : ''
    };
    delete safePayload.tinyPreviewBase64;

    // Enforce strict <15KB signaling limit on Cloudflare Worker WebSocket
    if (JSON.stringify({ type: canonical, ...safePayload }).length > MAX_SIGNAL_BYTES - 128) {
      safePayload = { ...safePayload, previewDataUrl: '' };
    }

    if (this.e2ee && this.e2ee.isEstablished) {
      this._sendPeerControl({ type: 'BUBBLE_SIGNAL', bubbleType: canonical, ...safePayload });
    } else {
      this._sendWs({ type: canonical, ...safePayload });
    }
  }

  _emitBubbleSignal(bubbleType, msg) {
    if (!msg) return;
    const canonical = this._normalizeBubbleType(bubbleType);
    if (msg.eventId) {
      if (this._seenBubbleEvents.has(msg.eventId)) return;
      this._seenBubbleEvents.add(msg.eventId);
      if (this._seenBubbleEvents.size > 300) {
        const first = this._seenBubbleEvents.values().next().value;
        this._seenBubbleEvents.delete(first);
      }
    }
    const rawPreview = typeof msg.previewDataUrl === 'string' && msg.previewDataUrl
      ? msg.previewDataUrl
      : (typeof msg.tinyPreviewBase64 === 'string' ? msg.tinyPreviewBase64 : '');
    const detail = {
      transferId: msg.transferId ? String(msg.transferId).slice(0, 80) : (msg.batchId ? String(msg.batchId).slice(0, 80) : null),
      fileName: String(msg.fileName || '').slice(0, 180),
      fileSize: Number(msg.fileSize) || 0,
      fileType: String(msg.fileType || '').slice(0, 100),
      previewDataUrl: rawPreview.length <= 14000 ? rawPreview : '',
      tinyPreviewBase64: rawPreview.length <= 14000 ? rawPreview : '',
      edge: msg.edge === 'left' || msg.edge === 'right' ? msg.edge : 'right',
      itemCount: Math.max(1, Number(msg.itemCount) || 1),
      totalSize: Number(msg.totalSize) || Number(msg.fileSize) || 0,
      batchId: msg.batchId ? String(msg.batchId) : null,
      sha256: typeof msg.sha256 === 'string' ? msg.sha256.slice(0, 64) : '',
      sha256Verified: msg.sha256Verified === true ? true : (msg.sha256Verified === false ? false : null),
      reason: msg.reason ? String(msg.reason).slice(0, 160) : ''
    };
    if (canonical === 'bubble:commit' && detail.batchId) {
      this._pendingBubbleBatches.add(detail.batchId);
      if (this.incomingOffers.has(detail.batchId)) {
        this._pendingBubbleBatches.delete(detail.batchId);
        this.acceptIncomingBatch(detail.batchId, { hasUserGesture: false, preferFolder: false });
      }
    }
    this.emit(canonical, detail);
  }

  queueBubbleFiles(fileList) {
    const files = Array.from(fileList || []).filter((f) => f && f.size >= 0);
    if (files.length === 0) return { batchId: null, items: [], hasPeer: false };
    const hasPeer = Boolean(
      this.peerDevice &&
      this.transportMode !== 'connecting' &&
      (!this.e2ee || this.e2ee.isEstablished)
    );
    const batchId = `bb_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
    const newItems = files.map((file) => {
      const id = `f_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`;
      const item = {
        id,
        batchId,
        file,
        name: file.webkitRelativePath || file.name,
        size: file.size,
        mimeType: file.type || 'application/octet-stream',
        sentBytes: 0,
        bubbleCommit: true,
        status: hasPeer ? 'waiting-accept' : 'pre-queued',
        sinkConfirmResolve: null,
        ackResolve: null,
        resumeOffset: 0,
        startedAt: null,
        completedAt: null
      };
      this.sendQueue.push(item);
      return item;
    });

    this.emit('queue-updated', this.getQueueSnapshot());

    if (hasPeer) {
      this._sendPeerControl({
        type: 'OFFER_BATCH',
        batchId,
        bubbleCommit: true,
        files: newItems.map((i) => ({
          id: i.id,
          name: i.name,
          size: i.size,
          mimeType: i.mimeType
        }))
      });
    }

    return { batchId, items: newItems, hasPeer };
  }

  /* ===================== SENDER LOGIC ===================== */

  queueFilesToSend(fileList) {
    const files = Array.from(fileList || []).filter((f) => f && f.size >= 0);
    if (files.length === 0) return [];

    const hasPeer = Boolean(
      this.peerDevice &&
      this.transportMode !== 'connecting' &&
      (!this.e2ee || this.e2ee.isEstablished)
    );
    const batchId = `b_${Date.now()}_${Math.random().toString(36).slice(2, 7)}`;
    const newItems = files.map((file) => {
      const id = `f_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`;
      const item = {
        id,
        batchId,
        file,
        name: file.webkitRelativePath || file.name,
        size: file.size,
        mimeType: file.type || 'application/octet-stream',
        sentBytes: 0,
        status: hasPeer ? 'waiting-accept' : 'pre-queued',
        sinkConfirmResolve: null,
        ackResolve: null,
        resumeOffset: 0,
        startedAt: null,
        completedAt: null
      };
      this.sendQueue.push(item);
      return item;
    });

    this.emit('queue-updated', this.getQueueSnapshot());

    if (hasPeer) {
      this._sendPeerControl({
        type: 'OFFER_BATCH',
        batchId,
        files: newItems.map((i) => ({
          id: i.id,
          name: i.name,
          size: i.size,
          mimeType: i.mimeType
        }))
      });
    }

    return newItems;
  }

  flushPreQueuedFiles() {
    const preQueued = this.sendQueue.filter((i) => i.status === 'pre-queued');
    if (preQueued.length === 0) return;

    const batches = new Map();
    for (const item of preQueued) {
      const key = item.bubbleCommit && item.batchId ? item.batchId : '__regular_pre__';
      if (!batches.has(key)) batches.set(key, []);
      batches.get(key).push(item);
    }

    for (const [key, items] of batches.entries()) {
      const isBubble = key !== '__regular_pre__';
      const batchId = isBubble ? key : `b_${Date.now()}_pre`;
      for (const item of items) {
        item.batchId = batchId;
        item.status = 'waiting-accept';
      }
      this._sendPeerControl({
        type: 'OFFER_BATCH',
        batchId,
        bubbleCommit: isBubble,
        files: items.map((i) => ({
          id: i.id,
          name: i.name,
          size: i.size,
          mimeType: i.mimeType
        }))
      });
    }
    this.emit('queue-updated', this.getQueueSnapshot());
  }

  pauseTransfers() {
    this.sendPaused = true;
    for (const item of this.sendQueue) {
      if (item.status === 'active') item.status = 'paused';
    }
    this._sendPeerControl({ type: 'SENDER_PAUSED' });
    this.emit('queue-updated', this.getQueueSnapshot());
  }

  resumeTransfers() {
    this.sendPaused = false;
    for (const item of this.sendQueue) {
      if (item.status === 'paused') item.status = 'active';
    }
    this._sendPeerControl({ type: 'SENDER_RESUMED' });
    this.emit('queue-updated', this.getQueueSnapshot());
    this._wakeSenderLoop();
  }

  cancelFile(fileId) {
    const sendItem = this.sendQueue.find((i) => i.id === fileId);
    if (sendItem && sendItem.status !== 'completed') {
      sendItem.status = 'cancelled';
      if (sendItem.sinkConfirmResolve) {
        sendItem.sinkConfirmResolve(false);
        sendItem.sinkConfirmResolve = null;
      }
      if (sendItem.ackResolve) {
        sendItem.ackResolve();
        sendItem.ackResolve = null;
      }
      this._sendPeerControl({ type: 'FILE_CANCELLED', fileId });
      this.emit('queue-updated', this.getQueueSnapshot());
      this._wakeSenderLoop();
    }

    const recvItem = this.recvMap.get(fileId);
    if (recvItem && recvItem.status !== 'completed') {
      recvItem.status = 'cancelled';
      if (this.activeReceive && this.activeReceive.meta.id === fileId) {
        this.activeReceive.sink.abort('Cancelled').catch(() => {});
        this.activeReceive = null;
      }
      this._sendPeerControl({ type: 'FILE_DECLINED', fileId });
      this.emit('queue-updated', this.getQueueSnapshot());
    }
  }

  _wakeSenderLoop() {
    const waiters = this._resumeWaiters.splice(0, this._resumeWaiters.length);
    for (const resolve of waiters) resolve();
  }

  _waitForWake(timeoutMs = 150) {
    return new Promise((resolve) => {
      const timer = setTimeout(resolve, timeoutMs);
      this._resumeWaiters.push(() => {
        clearTimeout(timer);
        resolve();
      });
    });
  }

  async _waitForTransportDrain() {
    while (true) {
      if (this.sendPaused || this.remoteFlowPaused || this.relayBackpressurePaused) {
        await this._waitForWake(120);
        continue;
      }

      if (this.transportMode === 'p2p') {
        if (!this.dataDc || this.dataDc.readyState !== 'open') {
          await this._waitForWake(100);
          continue;
        }
        if (this.dataDc.bufferedAmount <= RTC_HIGH_WATER) return;
        await this._waitForWake(40);
      } else if (this.transportMode === 'relay') {
        if (!this.ws || this.ws.readyState !== WebSocket.OPEN) {
          await this._waitForWake(200);
          continue;
        }
        if (this.ws.bufferedAmount <= WS_HIGH_WATER) return;
        await this._waitForWake(40);
      } else {
        await this._waitForWake(120);
      }
    }
  }

  async _sendBinaryFrame(arrayBuffer, fileId = '') {
    let payload = arrayBuffer;
    if (this.e2ee && this.e2ee.isEstablished) {
      const plainU8 = arrayBuffer instanceof Uint8Array ? arrayBuffer : new Uint8Array(arrayBuffer);
      payload = await this.e2ee.encryptBinaryChunk(plainU8, fileId);
    }
    if (this.transportMode === 'p2p' && this.dataDc && this.dataDc.readyState === 'open') {
      this.dataDc.send(payload);
    } else if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(payload);
    } else {
      throw new Error('Transport disconnected');
    }
  }

  async _runSenderLoop() {
    if (this.isSendingLoopRunning) return;
    this.isSendingLoopRunning = true;
    await this.acquireWakeLock();

    try {
      while (true) {
        const nextItem = this.sendQueue.find(
          (i) => i.status === 'ready' || i.status === 'active'
        );
        if (!nextItem) break;

        if (this.transportMode === 'connecting') {
          await this._waitForWake(200);
          continue;
        }

        await this._sendSingleFile(nextItem);
      }
    } finally {
      this.isSendingLoopRunning = false;
      const hasPending = this.sendQueue.some((i) => i.status === 'ready' || i.status === 'active' || i.status === 'paused');
      if (!hasPending && !this.activeReceive) {
        this.releaseWakeLock();
      }
    }
  }

  async _sendSingleFile(item) {
    item.status = this.sendPaused ? 'paused' : 'active';
    item.startedAt = item.startedAt || Date.now();
    this.emit('queue-updated', this.getQueueSnapshot());

    // Wait for receiver confirmation that disk sink is open for THIS file
    const receiverReady = await new Promise((resolve) => {
      item.sinkConfirmResolve = resolve;
      this._sendPeerControl({
        type: 'FILE_START',
        fileId: item.id,
        name: item.name,
        size: item.size,
        mimeType: item.mimeType,
        offset: item.resumeOffset || 0
      });
    });

    if (!receiverReady || item.status === 'cancelled') {
      return;
    }

    let offset = item.resumeOffset || 0;
    item.sentBytes = offset;
    const sha256 = offset === 0 ? new StreamingSha256() : null;
    const READ_BLOCK_SIZE = 1024 * 1024; // Read 1 MB per disk slice, stream in chunkSize frames

    const needsDrain = () => {
      if (this.sendPaused || this.remoteFlowPaused || this.relayBackpressurePaused) return true;
      if (this.transportMode === 'p2p') {
        return !this.dataDc || this.dataDc.readyState !== 'open' || this.dataDc.bufferedAmount > RTC_HIGH_WATER;
      }
      if (this.transportMode === 'relay') {
        return !this.ws || this.ws.readyState !== WebSocket.OPEN || this.ws.bufferedAmount > WS_HIGH_WATER;
      }
      return true;
    };

    while (offset < item.size) {
      if (item.status === 'cancelled') return;

      const blockEnd = Math.min(offset + READ_BLOCK_SIZE, item.size);
      const blockBuffer = await item.file.slice(offset, blockEnd).arrayBuffer();
      const blockView = new Uint8Array(blockBuffer);
      if (sha256) sha256.update(blockView);
      let pos = 0;

      while (pos < blockView.byteLength) {
        if (item.status === 'cancelled') return;
        if (needsDrain()) {
          await this._waitForTransportDrain();
          if (item.status === 'cancelled') return;
        }

        const chunkSize = this.chunkSize;
        const sliceEnd = Math.min(pos + chunkSize, blockView.byteLength);
        const frame = blockView.subarray(pos, sliceEnd);
        await this._sendBinaryFrame(frame, item.id);

        pos = sliceEnd;
        offset += frame.byteLength;
        item.sentBytes = offset;
      }

      this.emit('progress', {
        fileId: item.id,
        direction: 'send',
        bytes: offset,
        total: item.size
      });
    }

    const fileSha256 = sha256 ? sha256.digestHex() : '';
    // Wait for receiver to flush disk sink and ACK completion
    await new Promise((resolve) => {
      item.ackResolve = resolve;
      this._sendPeerControl({
        type: 'FILE_END',
        fileId: item.id,
        totalBytes: item.size,
        sha256: fileSha256
      });
    });

    if (item.status !== 'cancelled') {
      item.status = 'completed';
      item.completedAt = Date.now();
      this.emit('queue-updated', this.getQueueSnapshot());
      this.emit('file-completed', { fileId: item.id, direction: 'send', name: item.name, size: item.size, sha256: fileSha256 });
    }
  }

  /* ===================== RECEIVER LOGIC ===================== */

  async _handlePeerControl(msg) {
    if (!msg || typeof msg.type !== 'string') return;

    if (msg.type === 'E2EE_CTRL') {
      if (!this.e2ee || !this.e2ee.isEstablished) return;
      try {
        const inner = await this.e2ee.decryptControlJson(msg.seq, msg.ct);
        await this._handlePeerControl(inner);
      } catch {}
      return;
    }

    switch (msg.type) {
      case 'E2EE_HELLO':
        if (PeerE2eeSession.isSupported() && msg.pubKey && msg.nonce) {
          try {
            if (!this.e2ee) await this._ensureE2eeHandshake();
            if (this.e2ee && !this.e2ee.isEstablished) {
              const safetyCode = await this.e2ee.establishWithPeer(msg.pubKey, msg.nonce);
              this.emit('telemetry-meta', { e2eeSafetyCode: safetyCode });
              this.flushPreQueuedFiles();
            }
          } catch {}
        }
        break;

      case 'HELLO_CAPS':
        if (Number.isFinite(msg.maxChunkSize) && msg.maxChunkSize > 0) {
          this.chunkSize = Math.min(this.chunkSize, msg.maxChunkSize);
          this.emit('telemetry-meta', { chunkSize: this.chunkSize });
        }
        break;

      case 'BUBBLE_SIGNAL': {
        const norm = this._normalizeBubbleType(msg.bubbleType);
        if (['bubble:hover', 'bubble:heartbeat', 'bubble:cancel', 'bubble:commit', 'bubble:complete', 'bubble:error'].includes(norm)) {
          this._emitBubbleSignal(norm, msg);
        }
        break;
      }

      case 'OFFER_BATCH': {
        const files = msg.files || [];
        const isBubble = Boolean(msg.bubbleCommit) || this._pendingBubbleBatches.has(msg.batchId);
        const shouldAutoAccept = Boolean(this.autoAccept);
        let totalSize = 0;
        for (const f of files) {
          totalSize += f.size || 0;
          this.recvMap.set(f.id, {
            id: f.id,
            batchId: msg.batchId,
            name: f.name,
            size: f.size,
            mimeType: f.mimeType || 'application/octet-stream',
            receivedBytes: 0,
            bubbleCommit: isBubble,
            status: shouldAutoAccept ? 'queued' : 'waiting-accept',
            savedResult: null,
            autoSaved: false
          });
        }
        this.emit('queue-updated', this.getQueueSnapshot());

        if (shouldAutoAccept) {
          this._pendingBubbleBatches.delete(msg.batchId);
          await this.acceptIncomingBatch(msg.batchId, { hasUserGesture: false, preferFolder: false });
        } else {
          this.incomingOffers.set(msg.batchId, { batchId: msg.batchId, files, totalSize, isBubble });
          this.emit('incoming-offer', { batchId: msg.batchId, files, totalSize, isBubble });
        }
        break;
      }

      case 'BATCH_ACCEPTED':
        for (const id of msg.fileIds || []) {
          const item = this.sendQueue.find((f) => f.id === id);
          if (item && item.status === 'waiting-accept') {
            item.status = 'ready';
          }
        }
        this.emit('queue-updated', this.getQueueSnapshot());
        this._runSenderLoop();
        break;

      case 'FILE_DECLINED': {
        const item = this.sendQueue.find((f) => f.id === msg.fileId);
        if (item) {
          item.status = 'cancelled';
          if (item.sinkConfirmResolve) item.sinkConfirmResolve(false);
          if (item.ackResolve) item.ackResolve();
          this.emit('queue-updated', this.getQueueSnapshot());
        }
        break;
      }

      case 'FILE_START':
        await this._prepareReceiveFile(msg);
        break;

      case 'FILE_SINK_READY': {
        const item = this.sendQueue.find((f) => f.id === msg.fileId);
        if (item && item.sinkConfirmResolve) {
          item.resumeOffset = msg.offset || 0;
          const res = item.sinkConfirmResolve;
          item.sinkConfirmResolve = null;
          res(true);
        }
        break;
      }

      case 'FILE_END':
        await this._finalizeReceiveFile(msg);
        break;

      case 'FILE_ACK': {
        const item = this.sendQueue.find((f) => f.id === msg.fileId);
        if (item && item.ackResolve) {
          const res = item.ackResolve;
          item.ackResolve = null;
          res();
        }
        break;
      }

      case 'FILE_CANCELLED': {
        const recvItem = this.recvMap.get(msg.fileId);
        if (recvItem && recvItem.status !== 'completed') {
          recvItem.status = 'cancelled';
          if (this.activeReceive && this.activeReceive.meta.id === msg.fileId) {
            await this.activeReceive.sink.abort('Cancelled by sender').catch(() => {});
            this.activeReceive = null;
          }
          this.emit('queue-updated', this.getQueueSnapshot());
        }
        break;
      }

      case 'FLOW_PAUSE':
        this.remoteFlowPaused = true;
        break;

      case 'FLOW_RESUME':
        this.remoteFlowPaused = false;
        this._wakeSenderLoop();
        break;

      case 'SENDER_PAUSED':
        if (this.activeReceive) {
          const rec = this.recvMap.get(this.activeReceive.meta.id);
          if (rec) rec.status = 'paused';
          this.emit('queue-updated', this.getQueueSnapshot());
        }
        break;

      case 'SENDER_RESUMED':
        if (this.activeReceive) {
          const rec = this.recvMap.get(this.activeReceive.meta.id);
          if (rec) rec.status = 'active';
          this.emit('queue-updated', this.getQueueSnapshot());
        }
        break;
    }
  }

  async acceptIncomingBatch(batchId, options = {}) {
    const { hasUserGesture = true, preferFolder = false } = options;
    const offer = this.incomingOffers.get(batchId);
    const fileIds = [];

    if (preferFolder && this.streamSaver.dirAccessSupported && !this.streamSaver.directoryHandle) {
      try {
        await this.streamSaver.pickSaveDirectory();
      } catch {
        // user cancelled folder picker; proceed with SW/OPFS
      }
    }

    if (offer) {
      this.incomingOffers.delete(batchId);
      for (const f of offer.files) {
        const rec = this.recvMap.get(f.id);
        if (rec) {
          rec.status = 'queued';
          fileIds.push(f.id);
        }
      }
    } else {
      for (const [id, rec] of this.recvMap) {
        if (rec.batchId === batchId) {
          rec.status = 'queued';
          fileIds.push(id);
        }
      }
    }

    this._lastAcceptHadGesture = hasUserGesture;
    this.emit('queue-updated', this.getQueueSnapshot());
    this._sendPeerControl({ type: 'BATCH_ACCEPTED', batchId, fileIds });
  }

  declineIncomingBatch(batchId) {
    const offer = this.incomingOffers.get(batchId);
    this.incomingOffers.delete(batchId);
    if (!offer) return;
    for (const f of offer.files) {
      const rec = this.recvMap.get(f.id);
      if (rec) rec.status = 'cancelled';
      this._sendPeerControl({ type: 'FILE_DECLINED', fileId: f.id });
    }
    this.emit('queue-updated', this.getQueueSnapshot());
  }

  async _prepareReceiveFile(msg) {
    await this.acquireWakeLock();
    const rec = this.recvMap.get(msg.fileId) || {
      id: msg.fileId,
      name: msg.name,
      size: msg.size,
      mimeType: msg.mimeType || 'application/octet-stream',
      receivedBytes: 0,
      status: 'active'
    };
    this.recvMap.set(msg.fileId, rec);

    let pendingWriteBytes = 0;
    let flowPaused = false;
    let writeQueue = Promise.resolve();

    const maybeUpdateFlow = () => {
      if (pendingWriteBytes > 16 * 1024 * 1024 && !flowPaused) {
        flowPaused = true;
        this._sendPeerControl({ type: 'FLOW_PAUSE' });
      } else if (pendingWriteBytes < 4 * 1024 * 1024 && flowPaused) {
        flowPaused = false;
        this._sendPeerControl({ type: 'FLOW_RESUME' });
      }
    };

    try {
      const sink = await this.streamSaver.openSink(
        { id: msg.fileId, name: msg.name, size: msg.size, mimeType: msg.mimeType },
        {
          hasUserGesture: Boolean(this._lastAcceptHadGesture),
          preferSavePicker: false,
          onBackpressure: (paused) => {
            flowPaused = paused;
            this._sendPeerControl({ type: paused ? 'FLOW_PAUSE' : 'FLOW_RESUME' });
          },
          onCancelled: () => {
            this.cancelFile(msg.fileId);
          }
        }
      );

      // Consume the single user gesture after first file in batch
      this._lastAcceptHadGesture = false;

      rec.status = 'active';
      const e2eeRef = this.e2ee;
      const startOffset = Number(msg.offset) || 0;
      const rxSha = startOffset === 0 ? new StreamingSha256() : null;
      const activeObj = {
        meta: { ...msg, id: msg.fileId },
        rec,
        sink,
        rxSha,
        expectedSha256: '',
        receivedBytes: startOffset,
        endSignalled: false,
        finalizing: false,
        enqueueWrite(buffer) {
          const len = buffer.byteLength;
          pendingWriteBytes += len;
          maybeUpdateFlow();
          const isEnc = PeerE2eeSession.isEncryptedFrame(buffer);
          writeQueue = writeQueue.then(async () => {
            let plainBuf = buffer;
            if (isEnc) {
              if (!e2eeRef || !e2eeRef.isEstablished) {
                throw new Error('Encrypted frame arrived before E2EE handshake');
              }
              plainBuf = await e2eeRef.decryptBinaryChunk(buffer, msg.fileId);
            } else if (e2eeRef && e2eeRef.isEstablished) {
              throw new Error('Unencrypted frame rejected in E2EE session');
            }
            if (rxSha) rxSha.update(plainBuf);
            const plainLen = plainBuf.byteLength;
            await sink.write(plainBuf);
            activeObj.receivedBytes += plainLen;
            rec.receivedBytes = activeObj.receivedBytes;
            pendingWriteBytes = Math.max(0, pendingWriteBytes - len);
            maybeUpdateFlow();
          });
          return writeQueue;
        },
        flush() {
          return writeQueue;
        }
      };
      this.activeReceive = activeObj;

      this.emit('sink-active', { sinkKind: sink.kind });
      this.emit('queue-updated', this.getQueueSnapshot());
      this._sendPeerControl({ type: 'FILE_SINK_READY', fileId: msg.fileId, offset: 0 });
    } catch (err) {
      rec.status = 'failed';
      rec.error = err && err.message ? err.message : 'Storage failed';
      this.emit('queue-updated', this.getQueueSnapshot());
      this._sendPeerControl({ type: 'FILE_DECLINED', fileId: msg.fileId });
    }
  }

  async _handleIncomingBinaryChunk(arrayBuffer) {
    const active = this.activeReceive;
    if (!active) return;

    // Schedule decryption + disk write sequentially in writeQueue
    active.enqueueWrite(arrayBuffer).then(async () => {
      this.emit('progress', {
        fileId: active.meta.id,
        direction: 'receive',
        bytes: active.receivedBytes,
        total: active.meta.size
      });
      if (active.endSignalled && active.receivedBytes >= active.meta.size) {
        await this._completeActiveReceive(active);
      }
    }).catch((err) => {
      active.rec.status = 'failed';
      active.rec.error = err && err.message ? err.message : 'Disk write error';
      this.emit('queue-updated', this.getQueueSnapshot());
    });
  }

  async _finalizeReceiveFile(msg) {
    const active = this.activeReceive;
    if (!active || active.meta.id !== msg.fileId) return;

    active.endSignalled = true;
    if (typeof msg.sha256 === 'string') {
      active.expectedSha256 = msg.sha256.toLowerCase();
    }
    if (Number.isFinite(msg.totalBytes) && msg.totalBytes >= 0) {
      active.meta.size = msg.totalBytes;
      active.rec.size = msg.totalBytes;
    }
    await active.flush();
    if (active.receivedBytes >= active.meta.size) {
      await this._completeActiveReceive(active);
    }
  }

  async _completeActiveReceive(active) {
    if (!active || active.finalizing) return;
    active.finalizing = true;

    await active.flush();
    const actualSha256 = active.rxSha ? active.rxSha.digestHex() : '';
    const sha256Verified = active.expectedSha256 && actualSha256
      ? (active.expectedSha256 === actualSha256)
      : null;

    const result = await active.sink.close();
    active.rec.status = sha256Verified === false ? 'failed' : 'completed';
    active.rec.error = sha256Verified === false ? 'SHA-256 checksum mismatch' : null;
    active.rec.receivedBytes = active.meta.size;
    active.rec.autoSaved = Boolean(result && result.autoSaved);
    active.rec.savedResult = result;
    active.rec.sha256 = actualSha256;
    active.rec.sha256Verified = sha256Verified;

    if (this.activeReceive === active) {
      this.activeReceive = null;
    }
    this._sendPeerControl({
      type: 'FILE_ACK',
      fileId: active.meta.id,
      sha256: actualSha256,
      sha256Verified
    });

    if (active.rec.bubbleCommit) {
      this.sendBubbleEvent(sha256Verified === false ? 'bubble:error' : 'bubble:complete', {
        transferId: active.rec.batchId || active.meta.id,
        fileName: active.meta.name,
        fileSize: active.meta.size,
        sha256: actualSha256,
        sha256Verified,
        reason: sha256Verified === false ? 'SHA-256 mismatch' : ''
      });
    }

    this.emit('queue-updated', this.getQueueSnapshot());
    this.emit('file-completed', {
      fileId: active.meta.id,
      direction: 'receive',
      name: active.meta.name,
      size: active.meta.size,
      mimeType: active.meta.mimeType || 'application/octet-stream',
      isBubble: Boolean(active.rec.bubbleCommit),
      sha256: actualSha256,
      sha256Verified,
      result
    });

    if (!this.isSendingLoopRunning) {
      this.releaseWakeLock();
    }
  }

  getQueueSnapshot() {
    const sent = this.sendQueue.map((i) => ({
      id: i.id,
      direction: 'send',
      name: i.name,
      size: i.size,
      bytes: i.sentBytes,
      status: i.status
    }));

    const received = Array.from(this.recvMap.values()).map((r) => ({
      id: r.id,
      direction: 'receive',
      name: r.name,
      size: r.size,
      bytes: r.receivedBytes,
      status: r.status,
      autoSaved: r.autoSaved,
      savedResult: r.savedResult,
      error: r.error
    }));

    return [...sent, ...received];
  }
}

/* UI Controller for ફાઇલ ટ્રાન્સફર */
'use strict';

import { TRANSLATIONS, formatBytes, formatDuration } from './i18n.js';
import { AdaptiveStreamSaver } from './stream-saver.js';
import { TransferEngine } from './transfer-engine.js';
import { BubbleReceiverOverlay } from './bubble-overlay.js';
import { BubbleShareController } from './bubble-share.js';

const streamSaver = new AdaptiveStreamSaver();
const engine = new TransferEngine({ streamSaver });
window.__ftEngine = engine;
let bubbleOverlay = null;
let bubbleStudio = null;
let bubbleRxLastBytes = 0;
let bubbleRxLastTs = 0;
let bubbleRxSpeedBps = 0;

let currentLang = localStorage.getItem('ft_lang') || 'gu';
let currentTheme =
  localStorage.getItem('ft_theme') ||
  (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
let currentSignalingStatus = 'connecting';
let lastProgressRenderTs = 0;

// Speed telemetry state
const speedHistory = new Array(40).fill(0);
let lastSampleBytes = 0;
let lastSampleTime = performance.now();
let smoothedBps = 0;
let totalTransferredSessionBytes = 0;
let lastRenderedQueueHash = '';
const objectUrls = new Map();

// DOM references
const els = {
  views: {
    home: document.getElementById('view-home'),
    waiting: document.getElementById('view-waiting'),
    transfer: document.getElementById('view-transfer')
  },
  serverDot: document.getElementById('server-dot'),
  serverLabel: document.getElementById('server-label'),
  langToggle: document.getElementById('lang-toggle'),
  langToggleLabel: document.getElementById('lang-toggle-label'),
  themeToggle: document.getElementById('theme-toggle'),
  httpBanner: document.getElementById('http-banner'),
  brandHomeLink: document.getElementById('brand-home-link'),

  // Home
  btnCreateCode: document.getElementById('btn-create-code'),
  homeDropzone: document.getElementById('home-dropzone'),
  homeFileInput: document.getElementById('home-file-input'),
  joinForm: document.getElementById('join-form'),
  otpBoxes: Array.from(document.querySelectorAll('.otp-box')),
  joinError: document.getElementById('join-error'),
  btnJoinCode: document.getElementById('btn-join-code'),
  btnJoinLabel: document.getElementById('btn-join-label'),

  // Waiting
  waitingCodeDisplay: document.getElementById('waiting-code-display'),
  btnCopyCode: document.getElementById('btn-copy-code'),
  copyCodeLabel: document.getElementById('copy-code-label'),
  btnCopyLink: document.getElementById('btn-copy-link'),
  copyLinkLabel: document.getElementById('copy-link-label'),
  btnWhatsappShare: document.getElementById('btn-whatsapp-share'),
  qrContainer: document.getElementById('qr-container'),
  waitingFileInput: document.getElementById('waiting-file-input'),
  prequeueSummary: document.getElementById('prequeue-summary'),
  btnCancelWaiting: document.getElementById('btn-cancel-waiting'),

  // Workspace
  peerDeviceName: document.getElementById('peer-device-name'),
  activeRoomChip: document.getElementById('active-room-chip'),
  transportBadge: document.getElementById('transport-badge'),
  transportLabel: document.getElementById('transport-label'),
  pingPill: document.getElementById('ping-pill'),
  wakelockPill: document.getElementById('wakelock-pill'),
  btnForceRelay: document.getElementById('btn-force-relay'),
  btnDisconnect: document.getElementById('btn-disconnect'),

  // Incoming Offer
  incomingOfferCard: document.getElementById('incoming-offer-card'),
  incomingOfferSummary: document.getElementById('incoming-offer-summary'),
  incomingOfferList: document.getElementById('incoming-offer-list'),
  btnAcceptOffer: document.getElementById('btn-accept-offer'),
  btnAcceptFolder: document.getElementById('btn-accept-folder'),
  btnDeclineOffer: document.getElementById('btn-decline-offer'),

  // Dropzone & Storage
  workspaceDropzone: document.getElementById('workspace-dropzone'),
  workspaceFileInput: document.getElementById('workspace-file-input'),
  workspaceFolderInput: document.getElementById('workspace-folder-input'),
  btnPickFiles: document.getElementById('btn-pick-files'),
  btnPickFolder: document.getElementById('btn-pick-folder'),
  storageEngineLabel: document.getElementById('storage-engine-label'),
  btnChooseSaveDir: document.getElementById('btn-choose-save-dir'),
  saveDirPill: document.getElementById('save-dir-pill'),
  autoAcceptToggle: document.getElementById('auto-accept-toggle'),

  // Telemetry & Queue
  telemetryCard: document.getElementById('telemetry-card'),
  statSpeed: document.getElementById('stat-speed'),
  statMbps: document.getElementById('stat-mbps'),
  statTransferred: document.getElementById('stat-transferred'),
  statEta: document.getElementById('stat-eta'),
  overallProgressFill: document.getElementById('overall-progress-fill'),
  overallProgressPct: document.getElementById('overall-progress-pct'),
  sparklineCanvas: document.getElementById('speed-sparkline'),
  btnPauseAll: document.getElementById('btn-pause-all'),
  btnResumeAll: document.getElementById('btn-resume-all'),

  queueCountBadge: document.getElementById('queue-count-badge'),
  queueEmpty: document.getElementById('queue-empty'),
  queueList: document.getElementById('queue-list'),

  // Diagnostics
  diagTransport: document.getElementById('diag-transport'),
  diagChunk: document.getElementById('diag-chunk'),
  diagStorage: document.getElementById('diag-storage'),
  diagLatency: document.getElementById('diag-latency'),

  btnInstallPwa: document.getElementById('btn-install-pwa'),
  btnDownloadApk: document.getElementById('btn-download-apk'),
  platformInstallBtns: Array.from(document.querySelectorAll('.btn-platform-install')),

  toast: document.getElementById('toast'),
  bubbleShareMount: document.getElementById('bubble-share-mount')
};

function t(key) {
  return (TRANSLATIONS[currentLang] && TRANSLATIONS[currentLang][key]) || TRANSLATIONS.gu[key] || key;
}

function applyTheme(theme) {
  currentTheme = theme === 'dark' ? 'dark' : 'light';
  document.documentElement.setAttribute('data-theme', currentTheme);
  localStorage.setItem('ft_theme', currentTheme);
  drawSparkline();
}

function applyLanguage(lang) {
  currentLang = lang === 'en' ? 'en' : 'gu';
  document.documentElement.lang = currentLang;
  localStorage.setItem('ft_lang', currentLang);
  els.langToggleLabel.textContent = currentLang === 'gu' ? 'EN' : 'ગુજરાતી';

  document.querySelectorAll('[data-i18n]').forEach((node) => {
    const key = node.getAttribute('data-i18n');
    if (key) node.textContent = t(key);
  });

  updateServerLabel();
  updateStorageLabel();
  updateTransportBadge(engine.transportMode, engine.iceCandidateType);
  renderQueue(engine.getQueueSnapshot(), true);
}

function updateServerLabel() {
  els.serverDot.className = `status-dot ${currentSignalingStatus}`;
  els.serverLabel.textContent =
    currentSignalingStatus === 'online'
      ? t('serverOnline')
      : currentSignalingStatus === 'offline'
        ? t('serverOffline')
        : t('serverConnecting');
}

function showView(viewName) {
  Object.entries(els.views).forEach(([key, el]) => {
    el.classList.toggle('active', key === viewName);
  });
}

let toastTimer = null;
function showToast(message) {
  els.toast.textContent = message;
  els.toast.classList.remove('hidden');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => {
    els.toast.classList.add('hidden');
  }, 2600);
}

function formatCodeDisplay(code) {
  const s = String(code || '').replace(/[^0-9]/g, '');
  if (s.length !== 6) return s;
  return `${s.slice(0, 3)} ${s.slice(3, 6)}`;
}

function getOtpCode() {
  return els.otpBoxes.map((b) => b.value.replace(/[^0-9]/g, '')).join('');
}

function setOtpCode(code) {
  const clean = String(code || '').replace(/[^0-9]/g, '').slice(0, 6);
  els.otpBoxes.forEach((box, idx) => {
    box.value = clean[idx] || '';
  });
}

function renderQrCode(url) {
  if (typeof window.qrcode !== 'function') return;
  try {
    const qr = window.qrcode(0, 'M');
    qr.addData(url);
    qr.make();
    els.qrContainer.innerHTML = qr.createSvgTag({ cellSize: 4, margin: 2, scalable: true });
  } catch {
    els.qrContainer.innerHTML = '';
  }
}

function updateStorageLabel() {
  const desc = streamSaver.getBestAvailableDescription();
  if (desc === 'fs-dir') {
    els.storageEngineLabel.textContent = t('saveEngineFS');
  } else if (desc === 'sw-stream') {
    els.storageEngineLabel.textContent = t('saveEngineSW');
  } else if (desc === 'opfs-worker') {
    els.storageEngineLabel.textContent = t('saveEngineOPFS');
  } else {
    els.storageEngineLabel.textContent = 'Memory Fallback (<400 MB)';
  }
  els.diagStorage.textContent = desc;
}

function updateTransportBadge(mode, candidateType) {
  els.transportBadge.className = `transport-badge ${mode}`;
  if (mode === 'p2p') {
    els.transportLabel.textContent = t('transportP2P');
    els.btnForceRelay.classList.add('hidden');
  } else if (mode === 'relay') {
    els.transportLabel.textContent = t('transportRelay');
    els.btnForceRelay.classList.add('hidden');
  } else {
    els.transportLabel.textContent = t('transportConnecting');
    els.btnForceRelay.classList.remove('hidden');
  }
  els.diagTransport.textContent = candidateType && candidateType !== '-' ? candidateType : mode;
}

/* ==================== FILE ICON HELPER ==================== */
function getFileSvg(filename) {
  const ext = (String(filename).split('.').pop() || '').toLowerCase();
  if (['mp4', 'mkv', 'mov', 'avi', 'webm', 'm4v', '3gp'].includes(ext)) {
    return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polygon points="23 7 16 12 23 17 23 7"/><rect x="1" y="5" width="15" height="14" rx="2"/></svg>';
  }
  if (['jpg', 'jpeg', 'png', 'gif', 'webp', 'heic', 'heif', 'svg', 'raw'].includes(ext)) {
    return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="3" width="18" height="18" rx="2"/><circle cx="8.5" cy="8.5" r="1.5"/><polyline points="21 15 16 10 5 21"/></svg>';
  }
  if (['zip', 'rar', '7z', 'tar', 'gz', 'apk', 'dmg', 'iso'].includes(ext)) {
    return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M21 8v13H3V8"/><path d="M1 3h22v5H1z"/><path d="M10 12h4"/></svg>';
  }
  return '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><polyline points="14 2 14 8 20 8"/></svg>';
}

function statusToLabel(status) {
  const map = {
    'pre-queued': t('statusPreQueued'),
    'waiting-accept': t('statusWaitingAccept'),
    ready: t('statusQueued'),
    queued: t('statusQueued'),
    active: t('statusActive'),
    paused: t('statusPaused'),
    completed: t('statusCompleted'),
    failed: t('statusFailed'),
    cancelled: t('statusCancelled')
  };
  return map[status] || status;
}

/* ==================== RENDER QUEUE & TELEMETRY ==================== */
function renderQueue(items, force = false) {
  els.queueCountBadge.textContent = String(items.length);
  els.queueEmpty.classList.toggle('hidden', items.length > 0);

  // Update waiting screen pre-queue summary
  const preCount = items.length;
  if (preCount > 0) {
    const preBytes = items.reduce((sum, i) => sum + (i.size || 0), 0);
    els.prequeueSummary.textContent = `${preCount} files (${formatBytes(preBytes)})`;
  } else {
    els.prequeueSummary.textContent = '';
  }

  const structHash = items.map((i) => `${i.id}:${i.status}:${i.autoSaved}`).join('|');
  if (force || structHash !== lastRenderedQueueHash) {
    lastRenderedQueueHash = structHash;
    els.queueList.innerHTML = '';

    for (const item of items) {
      const li = document.createElement('li');
      li.className = 'queue-item';
      li.dataset.fileId = item.id;

      const pct = item.size > 0 ? Math.min(100, Math.round((item.bytes / item.size) * 100)) : (item.status === 'completed' ? 100 : 0);
      const dirLabel = item.direction === 'send' ? t('directionSend') : t('directionRecv');
      const dirClass = item.direction === 'send' ? 'dir-send' : 'dir-recv';

      const pillClass =
        item.status === 'completed' ? 'completed' :
        item.status === 'active' ? 'active' :
        (item.status === 'failed' || item.status === 'cancelled') ? item.status : '';

      const canCancel = ['pre-queued', 'waiting-accept', 'ready', 'queued', 'active', 'paused'].includes(item.status);
      const canManualSave = item.direction === 'receive' && item.status === 'completed' && !item.autoSaved && item.savedResult && item.savedResult.file;

      li.innerHTML = `
        <div class="qi-top">
          <div class="qi-file">
            <div class="qi-icon" aria-hidden="true">${getFileSvg(item.name)}</div>
            <div class="qi-name-wrap">
              <span class="qi-name"></span>
              <div class="qi-sub">
                <span class="dir-badge ${dirClass}">${dirLabel}</span>
                <span class="mono qi-bytes">${formatBytes(item.bytes)} / ${formatBytes(item.size)}</span>
              </div>
            </div>
          </div>
          <div class="qi-right">
            <span class="status-pill ${pillClass}">${statusToLabel(item.status)}</span>
            ${canManualSave ? `<button type="button" class="btn btn-emerald btn-sm btn-save-manual" data-file-id="${item.id}">${t('saveManuallyBtn')}</button>` : ''}
            ${canCancel ? `<button type="button" class="btn btn-ghost btn-sm danger-text btn-cancel-item" data-file-id="${item.id}" aria-label="${t('cancelBtn')}">✕</button>` : ''}
          </div>
        </div>
        <div class="qi-progress-bg">
          <div class="qi-progress-fill ${item.status === 'completed' ? 'completed' : ''}" style="width: ${pct}%"></div>
        </div>
      `;
      li.querySelector('.qi-name').textContent = item.name;
      els.queueList.appendChild(li);
    }
  } else {
    // Fast in-place byte/progress update without DOM rebuild
    for (const item of items) {
      const li = els.queueList.querySelector(`[data-file-id="${item.id}"]`);
      if (!li) continue;
      const pct = item.size > 0 ? Math.min(100, (item.bytes / item.size) * 100) : 100;
      const bytesEl = li.querySelector('.qi-bytes');
      const fillEl = li.querySelector('.qi-progress-fill');
      if (bytesEl) bytesEl.textContent = `${formatBytes(item.bytes)} / ${formatBytes(item.size)}`;
      if (fillEl) fillEl.style.width = `${pct.toFixed(1)}%`;
    }
  }

  updateTelemetryControls(items);
}

function updateTelemetryControls(items) {
  const activeOrDone = items.filter((i) => i.status !== 'cancelled');
  const hasItems = activeOrDone.length > 0;
  els.telemetryCard.classList.toggle('hidden', !hasItems);

  const hasSendingActive = items.some((i) => i.direction === 'send' && i.status === 'active');
  const hasSendingPaused = items.some((i) => i.direction === 'send' && i.status === 'paused');
  els.btnPauseAll.classList.toggle('hidden', !hasSendingActive);
  els.btnResumeAll.classList.toggle('hidden', !hasSendingPaused);

  let totalBytes = 0;
  let doneBytes = 0;
  for (const item of activeOrDone) {
    totalBytes += item.size || 0;
    doneBytes += Math.min(item.bytes || 0, item.size || 0);
  }
  totalTransferredSessionBytes = doneBytes;

  const pct = totalBytes > 0 ? Math.min(100, (doneBytes / totalBytes) * 100) : 0;
  els.statTransferred.textContent = `${formatBytes(doneBytes)} / ${formatBytes(totalBytes)}`;
  els.overallProgressFill.style.width = `${pct.toFixed(1)}%`;
  els.overallProgressPct.textContent = `${Math.round(pct)}%`;

  const remainingBytes = Math.max(0, totalBytes - doneBytes);
  if (remainingBytes === 0 && totalBytes > 0) {
    els.statEta.textContent = t('done');
  } else if (smoothedBps > 1024) {
    els.statEta.textContent = formatDuration(remainingBytes / smoothedBps, currentLang);
  } else {
    els.statEta.textContent = t('calculating');
  }
}

function drawSparkline() {
  const canvas = els.sparklineCanvas;
  if (!canvas) return;
  const ctx = canvas.getContext('2d');
  const w = canvas.width;
  const h = canvas.height;
  ctx.clearRect(0, 0, w, h);

  const maxVal = Math.max(1024 * 1024, ...speedHistory); // min scale 1 MB/s
  const stepX = w / (speedHistory.length - 1);

  const strokeColor = currentTheme === 'dark' ? '#3B82F6' : '#2563EB';
  const fillColor = currentTheme === 'dark' ? 'rgba(59, 130, 246, 0.20)' : 'rgba(37, 99, 235, 0.14)';

  ctx.beginPath();
  speedHistory.forEach((val, idx) => {
    const x = idx * stepX;
    const y = h - 4 - ((val / maxVal) * (h - 10));
    if (idx === 0) ctx.moveTo(x, y);
    else ctx.lineTo(x, y);
  });

  ctx.strokeStyle = strokeColor;
  ctx.lineWidth = 2.2;
  ctx.lineJoin = 'round';
  ctx.stroke();

  ctx.lineTo(w, h);
  ctx.lineTo(0, h);
  ctx.closePath();
  ctx.fillStyle = fillColor;
  ctx.fill();
}

// 500ms telemetry sampler
setInterval(() => {
  const now = performance.now();
  const dtSec = Math.max(0.1, (now - lastSampleTime) / 1000);
  const items = engine.getQueueSnapshot();
  const activeCount = items.filter((i) => i.status === 'active').length;

  let currentTotal = 0;
  for (const i of items) {
    if (i.status !== 'cancelled') currentTotal += i.bytes || 0;
  }

  const delta = Math.max(0, currentTotal - lastSampleBytes);
  lastSampleBytes = currentTotal;
  lastSampleTime = now;

  const instBps = activeCount > 0 ? delta / dtSec : 0;
  smoothedBps = activeCount > 0 ? (smoothedBps * 0.6 + instBps * 0.4) : 0;

  speedHistory.push(smoothedBps);
  if (speedHistory.length > 40) speedHistory.shift();

  const mbPerSec = smoothedBps / (1024 * 1024);
  const mbps = (smoothedBps * 8) / (1000 * 1000);
  els.statSpeed.textContent = `${mbPerSec >= 100 ? mbPerSec.toFixed(0) : mbPerSec.toFixed(1)} MB/s`;
  els.statMbps.textContent = `${mbps >= 100 ? mbps.toFixed(0) : mbps.toFixed(1)} Mbps`;

  if (items.length > 0) {
    updateTelemetryControls(items);
    drawSparkline();
  }
}, 500);

/* ==================== EVENT WIRING ==================== */
let activeOfferBatchId = null;

function setupEngineEvents() {
  engine.addEventListener('signaling-status', (e) => {
    currentSignalingStatus = e.detail.status || 'connecting';
    updateServerLabel();
  });

  engine.addEventListener('room-created', (e) => {
    const code = e.detail.code;
    els.waitingCodeDisplay.textContent = formatCodeDisplay(code);
    const shareUrl = `${window.location.origin}/?code=${code}`;
    renderQrCode(shareUrl);
    els.btnWhatsappShare.href = `https://wa.me/?text=${encodeURIComponent(`${t('whatsappText')} ${code}\n${shareUrl}`)}`;
    showView('waiting');
  });

  engine.addEventListener('room-error', (e) => {
    els.btnJoinCode.disabled = false;
    els.btnJoinLabel.textContent = t('connectBtn');
    els.joinError.textContent = e.detail.message || t('errInvalidCode');
    els.joinError.classList.remove('hidden');
  });

  engine.addEventListener('peer-connected', (e) => {
    els.btnJoinCode.disabled = false;
    els.btnJoinLabel.textContent = t('connectBtn');
    els.joinError.classList.add('hidden');

    const dev = e.detail.peerDevice || {};
    els.peerDeviceName.textContent = dev.name || 'Connected Device';
    els.activeRoomChip.textContent = formatCodeDisplay(e.detail.code);
    updateTransportBadge(engine.transportMode, engine.iceCandidateType);
    bubbleStudio?.setPeerConnected(dev, e.detail.code);
    showView('transfer');
    showToast(t('connectedTitle'));
  });

  engine.addEventListener('transport-changed', (e) => {
    updateTransportBadge(e.detail.mode, e.detail.candidateType);
    if (e.detail.chunkSize) {
      els.diagChunk.textContent = `${Math.round(e.detail.chunkSize / 1024)} KB`;
    }
  });

  engine.addEventListener('telemetry-meta', (e) => {
    if (Number.isFinite(e.detail.rttMs)) {
      els.pingPill.textContent = `${e.detail.rttMs} ms`;
      els.pingPill.classList.remove('hidden');
      els.diagLatency.textContent = `${e.detail.rttMs} ms`;
    }
    if (e.detail.candidateType) {
      els.diagTransport.textContent = e.detail.candidateType;
    }
    if (e.detail.chunkSize) {
      els.diagChunk.textContent = `${Math.round(e.detail.chunkSize / 1024)} KB`;
    }
  });

  engine.addEventListener('wakelock-changed', (e) => {
    els.wakelockPill.classList.toggle('hidden', !e.detail.active);
  });

  engine.addEventListener('queue-updated', (e) => {
    renderQueue(e.detail, false);
  });

  engine.addEventListener('progress', (e) => {
    const now = performance.now();
    const d = e.detail || {};
    if (d.direction === 'receive') {
      if (bubbleRxLastTs === 0 || d.bytes < bubbleRxLastBytes) {
        bubbleRxLastTs = now;
        bubbleRxLastBytes = d.bytes || 0;
        bubbleRxSpeedBps = 0;
      } else {
        const dt = (now - bubbleRxLastTs) / 1000;
        if (dt >= 0.18) {
          const instant = (d.bytes - bubbleRxLastBytes) / dt;
          bubbleRxSpeedBps = bubbleRxSpeedBps > 0 ? bubbleRxSpeedBps * 0.65 + instant * 0.35 : instant;
          bubbleRxLastBytes = d.bytes;
          bubbleRxLastTs = now;
        }
      }
      const progPayload = { type: 'bubble:progress', bytes: d.bytes, total: d.total, speedBps: bubbleRxSpeedBps };
      bubbleOverlay?.updateProgress(progPayload);
      window.desktopApi?.sendBubbleEventToOverlay?.(progPayload);
    }
    if (now - lastProgressRenderTs >= 90) {
      lastProgressRenderTs = now;
      renderQueue(engine.getQueueSnapshot(), false);
    }
  });

  engine.addEventListener('bubble:hover', (e) => {
    bubbleOverlay?.showDragHover(e.detail);
    window.desktopApi?.sendBubbleEventToOverlay?.({ type: 'bubble:hover', ...e.detail });
  });

  engine.addEventListener('bubble:heartbeat', (e) => {
    bubbleOverlay?.kickHoverWatchdog(e.detail?.transferId);
    window.desktopApi?.sendBubbleEventToOverlay?.({ type: 'bubble:heartbeat', ...e.detail });
  });

  engine.addEventListener('bubble:cancel', () => {
    bubbleOverlay?.hideDragHover();
    window.desktopApi?.sendBubbleEventToOverlay?.({ type: 'bubble:cancel' });
  });

  engine.addEventListener('bubble:commit', (e) => {
    bubbleRxLastBytes = 0;
    bubbleRxLastTs = 0;
    bubbleRxSpeedBps = 0;
    bubbleOverlay?.startTransfer(e.detail);
    window.desktopApi?.sendBubbleEventToOverlay?.({ type: 'bubble:commit', ...e.detail });
  });

  engine.addEventListener('bubble:error', (e) => {
    bubbleOverlay?.showError(e.detail?.reason || 'Transfer error');
    window.desktopApi?.sendBubbleEventToOverlay?.({ type: 'bubble:error', reason: e.detail?.reason || 'Transfer error' });
  });

  engine.addEventListener('incoming-offer', (e) => {
    const { batchId, files, totalSize } = e.detail;
    activeOfferBatchId = batchId;
    els.incomingOfferSummary.textContent = `${files.length} files • ${formatBytes(totalSize)}`;
    els.incomingOfferList.innerHTML = '';
    for (const f of files.slice(0, 6)) {
      const li = document.createElement('li');
      li.textContent = `${f.name} (${formatBytes(f.size)})`;
      els.incomingOfferList.appendChild(li);
    }
    if (files.length > 6) {
      const li = document.createElement('li');
      li.textContent = `+${files.length - 6} more`;
      els.incomingOfferList.appendChild(li);
    }
    els.btnAcceptFolder.classList.toggle('hidden', !streamSaver.dirAccessSupported || Boolean(streamSaver.directoryHandle));
    els.incomingOfferCard.classList.remove('hidden');
  });

  engine.addEventListener('file-completed', (e) => {
    const { fileId, direction, name, size, mimeType, isBubble, sha256, sha256Verified, result } = e.detail;
    if (direction === 'receive') {
      const completedPayload = {
        fileId,
        name,
        size: size || result?.file?.size || 0,
        mimeType: mimeType || result?.file?.type || 'application/octet-stream',
        file: result?.file || null,
        filePath: result?.filePath || '',
        sha256: sha256 || '',
        sha256Verified,
        autoSaved: Boolean(result?.autoSaved)
      };
      if (isBubble || bubbleOverlay?.state === 'transferring') {
        bubbleOverlay?.showCompleted(completedPayload);
        window.desktopApi?.sendBubbleEventToOverlay?.({
          type: 'bubble:complete',
          fileId,
          name: completedPayload.name,
          size: completedPayload.size,
          mimeType: completedPayload.mimeType,
          filePath: completedPayload.filePath,
          sha256: completedPayload.sha256,
          sha256Verified: completedPayload.sha256Verified,
          autoSaved: completedPayload.autoSaved
        });
      }
      if (result && !result.autoSaved && result.file && !isBubble) {
        triggerFileDownload(fileId, name, result.file);
      }
    }
  });

  engine.addEventListener('peer-left', () => {
    showToast(t('errPeerLeft'));
    cleanupSessionUi();
    showView('home');
  });

  engine.addEventListener('signaling-lost', () => {
    showToast(t('errWsLost'));
  });
}

function triggerFileDownload(fileId, filename, file) {
  let url = objectUrls.get(fileId);
  if (!url) {
    url = URL.createObjectURL(file);
    objectUrls.set(fileId, url);
  }
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.style.display = 'none';
  document.body.appendChild(a);
  a.click();
  setTimeout(() => a.remove(), 1500);
}

function cleanupSessionUi() {
  els.incomingOfferCard.classList.add('hidden');
  els.pingPill.classList.add('hidden');
  els.wakelockPill.classList.add('hidden');
  activeOfferBatchId = null;
  lastSampleBytes = 0;
  smoothedBps = 0;
  speedHistory.fill(0);
  for (const [, url] of objectUrls) {
    URL.revokeObjectURL(url);
  }
  objectUrls.clear();
  bubbleRxLastBytes = 0;
  bubbleRxLastTs = 0;
  bubbleRxSpeedBps = 0;
  bubbleOverlay?.dismiss();
  bubbleStudio?.reset();
  renderQueue([], true);
}

function setupUiHandlers() {
  els.langToggle.addEventListener('click', () => {
    applyLanguage(currentLang === 'gu' ? 'en' : 'gu');
  });

  els.themeToggle.addEventListener('click', () => {
    applyTheme(currentTheme === 'light' ? 'dark' : 'light');
  });

  els.brandHomeLink.addEventListener('click', (e) => {
    e.preventDefault();
    if (engine.roomCode) {
      engine.leaveRoom();
      cleanupSessionUi();
    }
    showView('home');
  });

  // Create Room
  els.btnCreateCode.addEventListener('click', () => {
    engine.createRoom().catch(() => showToast(t('serverOffline')));
  });

  // Home Dropzone -> auto-create room + prequeue files
  const handleHomeFiles = async (files) => {
    if (!files || files.length === 0) return;
    await engine.createRoom();
    engine.queueFilesToSend(files);
  };

  els.homeFileInput.addEventListener('change', (e) => {
    handleHomeFiles(e.target.files);
    e.target.value = '';
  });

  ['dragenter', 'dragover'].forEach((evt) => {
    els.homeDropzone.addEventListener(evt, (e) => {
      e.preventDefault();
      els.homeDropzone.classList.add('drag-over');
    });
  });
  ['dragleave', 'drop'].forEach((evt) => {
    els.homeDropzone.addEventListener(evt, (e) => {
      e.preventDefault();
      els.homeDropzone.classList.remove('drag-over');
    });
  });
  els.homeDropzone.addEventListener('drop', (e) => {
    if (e.dataTransfer && e.dataTransfer.files) {
      handleHomeFiles(e.dataTransfer.files);
    }
  });

  // OTP Box Interactions
  els.otpBoxes.forEach((box, idx) => {
    box.addEventListener('input', (e) => {
      const digits = box.value.replace(/[^0-9]/g, '');
      if (digits.length > 1) {
        setOtpCode(digits);
        els.otpBoxes[Math.min(5, digits.length - 1)].focus();
        return;
      }
      box.value = digits;
      els.joinError.classList.add('hidden');
      if (digits && idx < 5) {
        els.otpBoxes[idx + 1].focus();
      }
    });

    box.addEventListener('keydown', (e) => {
      if (e.key === 'Backspace' && !box.value && idx > 0) {
        els.otpBoxes[idx - 1].focus();
        els.otpBoxes[idx - 1].value = '';
      }
    });

    box.addEventListener('paste', (e) => {
      e.preventDefault();
      const text = (e.clipboardData || window.clipboardData).getData('text');
      const digits = String(text || '').replace(/[^0-9]/g, '');
      if (digits.length > 0) {
        setOtpCode(digits);
        els.otpBoxes[Math.min(5, digits.length - 1)].focus();
      }
    });
  });

  els.joinForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    const code = getOtpCode();
    if (code.length !== 6) {
      els.joinError.textContent = t('errInvalidCode');
      els.joinError.classList.remove('hidden');
      return;
    }
    els.joinError.classList.add('hidden');
    els.btnJoinCode.disabled = true;
    els.btnJoinLabel.textContent = t('connectingBtn');
    try {
      await engine.joinRoom(code);
    } catch {
      els.btnJoinCode.disabled = false;
      els.btnJoinLabel.textContent = t('connectBtn');
      showToast(t('serverOffline'));
    }
  });

  // Waiting Screen Share Actions
  els.btnCopyCode.addEventListener('click', async () => {
    if (!engine.roomCode) return;
    await navigator.clipboard.writeText(engine.roomCode).catch(() => {});
    els.copyCodeLabel.textContent = t('codeCopied');
    setTimeout(() => {
      els.copyCodeLabel.textContent = t('copyCode');
    }, 1800);
  });

  els.btnCopyLink.addEventListener('click', async () => {
    if (!engine.roomCode) return;
    const shareUrl = `${window.location.origin}/?code=${engine.roomCode}`;
    await navigator.clipboard.writeText(shareUrl).catch(() => {});
    els.copyLinkLabel.textContent = t('linkCopied');
    setTimeout(() => {
      els.copyLinkLabel.textContent = t('copyLink');
    }, 1800);
  });

  els.waitingFileInput.addEventListener('change', (e) => {
    engine.queueFilesToSend(e.target.files);
    e.target.value = '';
  });

  els.btnCancelWaiting.addEventListener('click', () => {
    engine.leaveRoom();
    cleanupSessionUi();
    showView('home');
  });

  // Workspace Controls
  els.btnDisconnect.addEventListener('click', () => {
    engine.leaveRoom();
    cleanupSessionUi();
    showView('home');
  });

  els.btnForceRelay.addEventListener('click', () => {
    engine.switchToRelay('manual');
  });

  els.btnPickFiles.addEventListener('click', () => els.workspaceFileInput.click());
  els.workspaceFileInput.addEventListener('change', (e) => {
    engine.queueFilesToSend(e.target.files);
    e.target.value = '';
  });

  if ('webkitdirectory' in document.createElement('input')) {
    els.btnPickFolder.classList.remove('hidden');
    els.btnPickFolder.addEventListener('click', () => els.workspaceFolderInput.click());
    els.workspaceFolderInput.addEventListener('change', (e) => {
      engine.queueFilesToSend(e.target.files);
      e.target.value = '';
    });
  }

  ['dragenter', 'dragover'].forEach((evt) => {
    els.workspaceDropzone.addEventListener(evt, (e) => {
      e.preventDefault();
      els.workspaceDropzone.classList.add('drag-over');
    });
  });
  ['dragleave', 'drop'].forEach((evt) => {
    els.workspaceDropzone.addEventListener(evt, (e) => {
      e.preventDefault();
      els.workspaceDropzone.classList.remove('drag-over');
    });
  });
  els.workspaceDropzone.addEventListener('drop', (e) => {
    if (e.dataTransfer && e.dataTransfer.files) {
      engine.queueFilesToSend(e.dataTransfer.files);
    }
  });

  // Save Folder Picker & Auto-Accept
  if (streamSaver.dirAccessSupported) {
    els.btnChooseSaveDir.classList.remove('hidden');
    els.btnChooseSaveDir.addEventListener('click', async () => {
      try {
        const handle = await streamSaver.pickSaveDirectory();
        if (handle) {
          els.saveDirPill.textContent = `${t('saveFolderPicked')} ${handle.name}`;
          els.saveDirPill.classList.remove('hidden');
          updateStorageLabel();
        }
      } catch {
        // user cancelled
      }
    });
  }

  els.autoAcceptToggle.addEventListener('change', () => {
    engine.autoAccept = els.autoAcceptToggle.checked;
  });

  // Accept / Decline Incoming Offer
  els.btnAcceptOffer.addEventListener('click', async () => {
    if (!activeOfferBatchId) return;
    const bid = activeOfferBatchId;
    activeOfferBatchId = null;
    els.incomingOfferCard.classList.add('hidden');
    await engine.acceptIncomingBatch(bid, { hasUserGesture: true, preferFolder: false });
  });

  els.btnAcceptFolder.addEventListener('click', async () => {
    if (!activeOfferBatchId) return;
    const bid = activeOfferBatchId;
    activeOfferBatchId = null;
    els.incomingOfferCard.classList.add('hidden');
    await engine.acceptIncomingBatch(bid, { hasUserGesture: true, preferFolder: true });
    if (streamSaver.directoryHandle) {
      els.saveDirPill.textContent = `${t('saveFolderPicked')} ${streamSaver.directoryHandle.name}`;
      els.saveDirPill.classList.remove('hidden');
      updateStorageLabel();
    }
  });

  els.btnDeclineOffer.addEventListener('click', () => {
    if (!activeOfferBatchId) return;
    engine.declineIncomingBatch(activeOfferBatchId);
    activeOfferBatchId = null;
    els.incomingOfferCard.classList.add('hidden');
  });

  // Pause / Resume / Queue Item Actions
  els.btnPauseAll.addEventListener('click', () => engine.pauseTransfers());
  els.btnResumeAll.addEventListener('click', () => engine.resumeTransfers());

  els.queueList.addEventListener('click', (e) => {
    const cancelBtn = e.target.closest('.btn-cancel-item');
    if (cancelBtn) {
      engine.cancelFile(cancelBtn.dataset.fileId);
      return;
    }

    const saveBtn = e.target.closest('.btn-save-manual');
    if (saveBtn) {
      const id = saveBtn.dataset.fileId;
      const item = engine.getQueueSnapshot().find((i) => i.id === id);
      if (item && item.savedResult && item.savedResult.file) {
        triggerFileDownload(id, item.name, item.savedResult.file);
      }
    }
  });
}

let deferredInstallPrompt = null;

window.addEventListener('beforeinstallprompt', (e) => {
  e.preventDefault();
  deferredInstallPrompt = e;
  els.btnInstallPwa?.classList.remove('hidden');
  els.platformInstallBtns.forEach((btn) => btn.classList.remove('hidden'));
});

async function triggerPwaInstall() {
  if (!deferredInstallPrompt) return;
  deferredInstallPrompt.prompt();
  await deferredInstallPrompt.userChoice.catch(() => {});
  deferredInstallPrompt = null;
  els.btnInstallPwa?.classList.add('hidden');
  els.platformInstallBtns.forEach((btn) => btn.classList.add('hidden'));
}

async function checkApkAvailability() {
  try {
    const resp = await fetch('/api/health', { cache: 'no-store' });
    if (resp.ok) {
      const data = await resp.json();
      if (data.androidApkAvailable && els.btnDownloadApk) {
        els.btnDownloadApk.classList.remove('hidden');
      }
    }
  } catch {
    // ignore
  }
}

async function init() {
  applyTheme(currentTheme);
  applyLanguage(currentLang);

  if (!window.isSecureContext) {
    els.httpBanner.classList.remove('hidden');
  }

  els.btnInstallPwa?.addEventListener('click', triggerPwaInstall);
  els.platformInstallBtns.forEach((btn) => btn.addEventListener('click', triggerPwaInstall));
  checkApkAvailability();

  await streamSaver.init();
  updateStorageLabel();

  bubbleOverlay = new BubbleReceiverOverlay({
    mountTarget: document.body,
    desktopMode: Boolean(window.desktopApi),
    onSave: (item) => {
      if (item.file) {
        triggerFileDownload(item.fileId, item.name, item.file);
      }
    },
    onOpenFolder: (item) => {
      if (window.desktopApi?.openDownloadsFolder) {
        window.desktopApi.openDownloadsFolder(item.filePath || '');
      } else if (item.file) {
        triggerFileDownload(item.fileId, item.name, item.file);
      }
    },
    onDragPillOut: (item) => {
      if (window.desktopApi?.startFileDrag && item) {
        window.desktopApi.startFileDrag({
          fileId: item.fileId || '',
          name: item.name || '',
          filePath: item.filePath || ''
        });
      }
    }
  });
  window.__bubbleOverlay = bubbleOverlay;

  if (els.bubbleShareMount) {
    bubbleStudio = new BubbleShareController({
      container: els.bubbleShareMount,
      engine,
      overlay: bubbleOverlay,
      onNotify: (msg) => showToast(msg),
      onSwitchDevice: () => {
        engine.leaveRoom();
        cleanupSessionUi();
        showView('home');
      },
      onJoinCode: (code) => {
        if (engine.roomCode) {
          engine.leaveRoom();
          cleanupSessionUi();
        }
        setOtpCode(code);
        showView('home');
        els.btnJoinCode.click();
      }
    });
    window.__bubbleStudio = bubbleStudio;
  }

  setupEngineEvents();
  setupUiHandlers();

  await engine.connectSignaling().catch(() => {});

  // Deep-link support: /?code=123456
  const params = new URLSearchParams(window.location.search);
  const urlCode = params.get('code');
  if (urlCode) {
    const cleaned = urlCode.replace(/[^0-9]/g, '').slice(0, 6);
    if (cleaned.length === 6) {
      setOtpCode(cleaned);
      els.btnJoinCode.click();
    }
  }
}

init();

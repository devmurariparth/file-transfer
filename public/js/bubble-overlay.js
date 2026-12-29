/* Modular Transparent-Ready Bubble Share Receiver Overlay:
 * - Strict 5-stage state machine (IDLE -> EDGE_HOVER -> TRANSFERRING -> COMPLETED, CANCELLED/ERROR -> IDLE)
 * - 3s hover watchdog auto-dismiss if sender disconnects or drops touch unexpectedly
 * - Full-viewport blue glass tint (rgba(15, 95, 220, 0.18)) + 60fps 3D glossy soap/glass bubbles canvas
 * - Spring-animated Center Floating Preview Card + dark frosted status pill (Preview -> Receiving w/ progress & MB/s)
 * - Top-Center Dynamic Island Pill (Drag the pill, Preview lightbox, bright white Open folder)
 */
'use strict';

import {
  BubbleStateMachine,
  BUBBLE_STATES,
  HOVER_WATCHDOG_MS,
  MAX_PREVIEW_BYTES
} from './bubble-state.js';

const SAFE_DATA_IMAGE_RE = /^data:image\/(webp|jpeg|png);base64,[A-Za-z0-9+/=]+$/;
const RING_RADIUS = 16;
const RING_CIRC = 2 * Math.PI * RING_RADIUS;

export function formatBytesCompact(bytes) {
  const n = Number(bytes) || 0;
  if (n <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let idx = 0;
  let val = n;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx += 1;
  }
  return idx === 0 ? `${Math.round(val)} B` : `${val.toFixed(val >= 10 ? 1 : 2)} ${units[idx]}`;
}

export function isSafeThumbnail(src) {
  return typeof src === 'string' && src.length <= 16000 && SAFE_DATA_IMAGE_RE.test(src);
}

/**
 * Generates an OffscreenCanvas (fallback <canvas>) WebP/JPEG thumbnail strictly <12KB
 * without blocking pointer/touch drag frames.
 */
export async function generateTinyThumbnail(file, maxBytes = MAX_PREVIEW_BYTES) {
  if (!file || typeof document === 'undefined') return '';
  const type = String(file.type || '');
  if (!type.startsWith('image/') && !type.startsWith('video/')) return '';

  const encodeCanvas = async (source, srcW, srcH) => {
    if (!srcW || !srcH) return '';
    const attempts = [
      { maxDim: 220, quality: 0.72 },
      { maxDim: 176, quality: 0.64 },
      { maxDim: 136, quality: 0.54 },
      { maxDim: 104, quality: 0.42 }
    ];

    for (const { maxDim, quality } of attempts) {
      const scale = Math.min(1, maxDim / Math.max(srcW, srcH));
      const tw = Math.max(16, Math.round(srcW * scale));
      const th = Math.max(16, Math.round(srcH * scale));

      if (typeof OffscreenCanvas !== 'undefined') {
        try {
          const oc = new OffscreenCanvas(tw, th);
          const ctx = oc.getContext('2d');
          if (ctx) {
            ctx.clearRect(0, 0, tw, th);
            ctx.drawImage(source, 0, 0, tw, th);
            const formats = ['image/webp', 'image/jpeg'];
            for (const mime of formats) {
              try {
                const blob = await oc.convertToBlob({ type: mime, quality });
                if (blob && blob.size > 0 && blob.size * 1.38 < maxBytes) {
                  const dataUrl = await new Promise((resolve) => {
                    const reader = new FileReader();
                    reader.onload = () => resolve(typeof reader.result === 'string' ? reader.result : '');
                    reader.onerror = () => resolve('');
                    reader.readAsDataURL(blob);
                  });
                  if (dataUrl && dataUrl.length <= maxBytes && isSafeThumbnail(dataUrl)) {
                    return dataUrl;
                  }
                }
              } catch {
                // try next mime
              }
            }
          }
        } catch {
          // fallback to DOM canvas below
        }
      }

      const canvas = document.createElement('canvas');
      canvas.width = tw;
      canvas.height = th;
      const ctx = canvas.getContext('2d');
      if (!ctx) return '';
      ctx.drawImage(source, 0, 0, tw, th);
      for (const mime of ['image/webp', 'image/jpeg']) {
        const url = canvas.toDataURL(mime, quality);
        if (url.length <= maxBytes && isSafeThumbnail(url)) return url;
      }
    }
    return '';
  };

  if (type.startsWith('image/')) {
    if (typeof createImageBitmap === 'function') {
      try {
        const bitmap = await createImageBitmap(file);
        const result = await encodeCanvas(bitmap, bitmap.width, bitmap.height);
        bitmap.close?.();
        return result;
      } catch {
        // fallback below
      }
    }
    return new Promise((resolve) => {
      const url = URL.createObjectURL(file);
      const img = new Image();
      img.onload = async () => {
        const out = await encodeCanvas(img, img.naturalWidth, img.naturalHeight);
        URL.revokeObjectURL(url);
        resolve(out);
      };
      img.onerror = () => { URL.revokeObjectURL(url); resolve(''); };
      img.src = url;
    });
  }

  return new Promise((resolve) => {
    const url = URL.createObjectURL(file);
    const video = document.createElement('video');
    video.muted = true;
    video.playsInline = true;
    video.preload = 'metadata';
    const done = (val) => {
      clearTimeout(timer);
      URL.revokeObjectURL(url);
      resolve(val);
    };
    const timer = setTimeout(() => done(''), 1400);
    video.onloadeddata = () => {
      try {
        video.currentTime = Math.min(0.2, (video.duration || 0) * 0.1);
      } catch {
        encodeCanvas(video, video.videoWidth, video.videoHeight).then(done);
      }
    };
    video.onseeked = () => {
      encodeCanvas(video, video.videoWidth, video.videoHeight).then(done);
    };
    video.onerror = () => done('');
    video.src = url;
  });
}

function makeSvg(paths, viewBox = '0 0 24 24', cls = '') {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', viewBox);
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '2');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  if (cls) svg.setAttribute('class', cls);
  for (const [tag, attrs] of paths) {
    const node = document.createElementNS(ns, tag);
    for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, String(v));
    svg.appendChild(node);
  }
  return svg;
}

function createMediaSvg(fileType = '') {
  if (fileType.startsWith('video/')) {
    return makeSvg([
      ['rect', { x: 2, y: 5, width: 15, height: 14, rx: 2.5 }],
      ['path', { d: 'M17 10l5-3v10l-5-3z' }]
    ]);
  }
  if (fileType.startsWith('image/')) {
    return makeSvg([
      ['rect', { x: 3, y: 3, width: 18, height: 18, rx: 3 }],
      ['circle', { cx: 8.5, cy: 8.5, r: 1.5 }],
      ['polyline', { points: '21 15 16 10 5 21' }]
    ]);
  }
  return makeSvg([
    ['path', { d: 'M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z' }],
    ['polyline', { points: '14 2 14 8 20 8' }]
  ]);
}

export class BubbleReceiverOverlay {
  constructor({
    mountTarget = document.body,
    desktopMode = false,
    watchdogMs = HOVER_WATCHDOG_MS,
    onSave = null,
    onOpenFolder = null,
    onDragPillOut = null,
    onInteractiveChange = null
  } = {}) {
    this.mountTarget = mountTarget;
    this.desktopMode = Boolean(desktopMode);
    this.onSave = onSave;
    this.onOpenFolder = onOpenFolder;
    this.onDragPillOut = onDragPillOut;
    this.onInteractiveChange = onInteractiveChange;

    this.performanceMode = typeof localStorage !== 'undefined' && localStorage.getItem('ft_bubble_perf_mode') === '1';
    this.completedItem = null;
    this.previewUrl = null;
    this.activeFileName = '';
    this._bubbleRunning = false;
    this._rafId = null;
    this._lastFrameTs = 0;
    this._bubbles = [];

    this.machine = new BubbleStateMachine({
      watchdogMs,
      onStateChange: (next, _prev, meta) => {
        if (next === BUBBLE_STATES.CANCELLED && meta.reason === 'hover-watchdog-timeout') {
          this._fadeOutScene(250);
        }
      }
    });

    this._buildDom();
    this._bindEvents();
  }

  get state() {
    const s = this.machine.state;
    if (s === BUBBLE_STATES.EDGE_HOVER) return 'hover';
    if (s === BUBBLE_STATES.TRANSFERRING) return 'transferring';
    if (s === BUBBLE_STATES.COMPLETED) return 'completed';
    return 'idle';
  }

  _buildDom() {
    const root = document.createElement('div');
    root.className = 'bs-overlay-root';
    root.setAttribute('aria-live', 'polite');

    // Full-viewport subtle blue glass tint
    this.tint = document.createElement('div');
    this.tint.className = 'bs-screen-tint';

    // 60fps 3D Glossy Translucent Bubbles Canvas
    this.canvas = document.createElement('canvas');
    this.canvas.className = 'bs-bubbles-canvas';

    // Lightweight CSS ambient fallback when Perf Mode / reduced-motion is enabled
    this.perfAmbient = document.createElement('div');
    this.perfAmbient.className = 'bs-perf-ambient';

    // Center Floating Preview Stage (Preview Card + dark frosted status pill underneath)
    this.centerStage = document.createElement('div');
    this.centerStage.className = 'bs-center-stage';

    this.previewCard = document.createElement('div');
    this.previewCard.className = 'bs-preview-card';
    this.previewMedia = document.createElement('div');
    this.previewMedia.className = 'bs-preview-media';
    this.previewCard.appendChild(this.previewMedia);

    this.centerPill = document.createElement('div');
    this.centerPill.className = 'bs-center-pill';
    this.centerPillFill = document.createElement('div');
    this.centerPillFill.className = 'bs-center-pill-fill';
    this.centerPillInner = document.createElement('div');
    this.centerPillInner.className = 'bs-center-pill-inner';
    this.centerDot = document.createElement('span');
    this.centerDot.className = 'bs-status-dot';
    this.centerModeText = document.createElement('strong');
    this.centerModeText.textContent = 'Preview';
    this.centerFileText = document.createElement('span');
    this.centerFileText.className = 'bs-center-file';
    this.centerMetaText = document.createElement('span');
    this.centerMetaText.className = 'bs-center-meta';
    this.centerPillInner.append(this.centerDot, this.centerModeText, this.centerFileText, this.centerMetaText);
    this.centerPill.append(this.centerPillFill, this.centerPillInner);

    this.centerStage.append(this.previewCard, this.centerPill);

    // Top-Center Dynamic Island Liquid Glass Pill
    this.island = document.createElement('div');
    this.island.className = 'bs-island';

    const row = document.createElement('div');
    row.className = 'bs-island-row';

    this.ringWrap = document.createElement('div');
    this.ringWrap.className = 'bs-island-ring-wrap';
    const svgNs = 'http://www.w3.org/2000/svg';
    const ringSvg = document.createElementNS(svgNs, 'svg');
    ringSvg.setAttribute('class', 'bs-island-ring');
    ringSvg.setAttribute('viewBox', '0 0 38 38');
    const track = document.createElementNS(svgNs, 'circle');
    track.setAttribute('class', 'bs-ring-track');
    track.setAttribute('cx', '19'); track.setAttribute('cy', '19'); track.setAttribute('r', String(RING_RADIUS));
    this.ringFill = document.createElementNS(svgNs, 'circle');
    this.ringFill.setAttribute('class', 'bs-ring-fill');
    this.ringFill.setAttribute('cx', '19'); this.ringFill.setAttribute('cy', '19'); this.ringFill.setAttribute('r', String(RING_RADIUS));
    this.ringFill.setAttribute('stroke-dasharray', String(RING_CIRC));
    this.ringFill.setAttribute('stroke-dashoffset', String(RING_CIRC));
    ringSvg.append(track, this.ringFill);
    this.ringPct = document.createElement('span');
    this.ringPct.className = 'bs-island-ring-pct';
    this.ringPct.textContent = '0%';
    this.ringWrap.append(ringSvg, this.ringPct);

    this.checkBadge = document.createElement('div');
    this.checkBadge.className = 'bs-check-badge hidden';
    this.checkBadge.appendChild(makeSvg([['polyline', { points: '20 6 9 17 4 12' }]]));

    const textWrap = document.createElement('div');
    textWrap.className = 'bs-island-text';
    this.islandTitle = document.createElement('div');
    this.islandTitle.className = 'bs-island-title';
    const subRow = document.createElement('div');
    subRow.className = 'bs-island-sub';
    this.islandSubLeft = document.createElement('span');
    this.islandSubRight = document.createElement('span');
    subRow.append(this.islandSubLeft, this.islandSubRight);
    textWrap.append(this.islandTitle, subRow);

    this.closeBtn = document.createElement('button');
    this.closeBtn.type = 'button';
    this.closeBtn.className = 'bs-island-close';
    this.closeBtn.setAttribute('aria-label', 'Dismiss');
    this.closeBtn.textContent = '×';

    row.append(this.ringWrap, this.checkBadge, textWrap, this.closeBtn);

    this.barWrap = document.createElement('div');
    this.barWrap.className = 'bs-island-bar';
    this.barFill = document.createElement('div');
    this.barFill.className = 'bs-island-bar-fill';
    this.barWrap.appendChild(this.barFill);

    this.actionsRow = document.createElement('div');
    this.actionsRow.className = 'bs-island-actions hidden';

    // 1. Drag the pill (drag-grip icon)
    this.dragPillBtn = document.createElement('button');
    this.dragPillBtn.type = 'button';
    this.dragPillBtn.className = 'bs-pill-btn bs-pill-btn--drag';
    this.dragPillBtn.draggable = true;
    this.dragPillBtn.append(
      makeSvg([
        ['circle', { cx: 9, cy: 6, r: 1 }],
        ['circle', { cx: 15, cy: 6, r: 1 }],
        ['circle', { cx: 9, cy: 12, r: 1 }],
        ['circle', { cx: 15, cy: 12, r: 1 }],
        ['circle', { cx: 9, cy: 18, r: 1 }],
        ['circle', { cx: 15, cy: 18, r: 1 }]
      ]),
      document.createTextNode('Drag the pill')
    );

    // 2. Preview
    this.previewBtn = document.createElement('button');
    this.previewBtn.type = 'button';
    this.previewBtn.className = 'bs-pill-btn';
    this.previewBtn.append(
      makeSvg([
        ['path', { d: 'M1 12s4-7 11-7 11 7 11 7-4 7-11 7-11-7-11-7z' }],
        ['circle', { cx: 12, cy: 12, r: 3 }]
      ]),
      document.createTextNode('Preview')
    );

    // 3. Open folder (bright white primary pill button)
    this.openFolderBtn = document.createElement('button');
    this.openFolderBtn.type = 'button';
    this.openFolderBtn.className = 'bs-pill-btn bs-pill-btn--white';
    this.openFolderLabel = document.createElement('span');
    this.openFolderLabel.textContent = 'Open folder';
    this.openFolderBtn.append(
      makeSvg([
        ['path', { d: 'M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z' }]
      ]),
      this.openFolderLabel
    );

    this.actionsRow.append(this.dragPillBtn, this.previewBtn, this.openFolderBtn);
    this.island.append(row, this.barWrap, this.actionsRow);

    // Full-screen Liquid Glass Preview Lightbox
    this.lightbox = document.createElement('div');
    this.lightbox.className = 'bs-lightbox';
    this.lightbox.setAttribute('role', 'dialog');
    this.lightbox.setAttribute('aria-modal', 'true');

    const lbPanel = document.createElement('div');
    lbPanel.className = 'bs-lightbox-panel';
    const lbHead = document.createElement('div');
    lbHead.className = 'bs-lightbox-head';
    this.lbTitle = document.createElement('div');
    this.lbTitle.className = 'bs-lightbox-title';
    this.lbCloseBtn = document.createElement('button');
    this.lbCloseBtn.type = 'button';
    this.lbCloseBtn.className = 'bs-island-close';
    this.lbCloseBtn.setAttribute('aria-label', 'Close preview');
    this.lbCloseBtn.textContent = '×';
    lbHead.append(this.lbTitle, this.lbCloseBtn);
    this.lbBody = document.createElement('div');
    this.lbBody.className = 'bs-lightbox-body';
    const lbFoot = document.createElement('div');
    lbFoot.className = 'bs-lightbox-foot';
    this.lbSaveBtn = document.createElement('button');
    this.lbSaveBtn.type = 'button';
    this.lbSaveBtn.className = 'bs-pill-btn bs-pill-btn--white';
    this.lbSaveBtn.style.flex = '0 0 auto';
    this.lbSaveBtn.textContent = 'Open folder';
    lbFoot.appendChild(this.lbSaveBtn);
    lbPanel.append(lbHead, this.lbBody, lbFoot);
    this.lightbox.appendChild(lbPanel);

    root.append(this.tint, this.canvas, this.perfAmbient, this.centerStage, this.island, this.lightbox);
    this.root = root;
    this.mountTarget.appendChild(root);
  }

  _bindEvents() {
    this.closeBtn.addEventListener('click', () => this.dismiss());
    this.previewBtn.addEventListener('click', () => this.openPreviewLightbox());
    this.lbCloseBtn.addEventListener('click', () => this.closePreviewLightbox());
    this.lightbox.addEventListener('click', (e) => {
      if (e.target === this.lightbox) this.closePreviewLightbox();
    });

    const handleOpenOrSave = () => {
      if (!this.completedItem) return;
      if ((this.desktopMode || this.completedItem.filePath || this.completedItem.autoSaved) && this.onOpenFolder) {
        this.onOpenFolder(this.completedItem);
        return;
      }
      if (this.onSave) this.onSave(this.completedItem);
    };
    this.openFolderBtn.addEventListener('click', handleOpenOrSave);
    this.lbSaveBtn.addEventListener('click', handleOpenOrSave);

    // Native OS file drag-out (Windows Tauri tauri-plugin-drag / Electron startDrag) + Web fallback
    this.dragPillBtn.addEventListener('dragstart', (e) => {
      const item = this.completedItem;
      if (!item) return;
      if (this.onDragPillOut) {
        this.onDragPillOut(item, e);
      }
      const url = this._ensurePreviewUrl(item);
      if (url && e.dataTransfer) {
        const mime = item.mimeType || 'application/octet-stream';
        const safeName = String(item.name || 'file').replace(/:/g, '_');
        try {
          e.dataTransfer.setData('DownloadURL', `${mime}:${safeName}:${url}`);
          e.dataTransfer.setData('text/plain', item.name || 'file');
          e.dataTransfer.effectAllowed = 'copy';
        } catch {
          // ignore on restricted mobile browsers
        }
      }
    });

    let pillStart = null;
    this.dragPillBtn.addEventListener('pointerdown', (e) => {
      if (e.pointerType === 'mouse' && this.completedItem?.filePath && this.onDragPillOut) {
        this.onDragPillOut(this.completedItem, e);
        return;
      }
      if (e.pointerType === 'mouse' && this.dragPillBtn.draggable) return;
      pillStart = { x: e.clientX, y: e.clientY };
      this.island.classList.add('dragging-out');
      this.dragPillBtn.setPointerCapture?.(e.pointerId);
    });
    this.dragPillBtn.addEventListener('pointermove', (e) => {
      if (!pillStart) return;
      const dx = e.clientX - pillStart.x;
      const dy = e.clientY - pillStart.y;
      this.island.style.transform = `translate3d(calc(-50% + ${dx}px), ${dy}px, 0) scale(1.03)`;
    });
    const endPillDrag = (e) => {
      if (!pillStart) return;
      const dx = e.clientX - pillStart.x;
      const dy = e.clientY - pillStart.y;
      pillStart = null;
      this.island.classList.remove('dragging-out');
      this.island.style.transform = '';
      if (Math.hypot(dx, dy) > 85) handleOpenOrSave();
    };
    this.dragPillBtn.addEventListener('pointerup', endPillDrag);
    this.dragPillBtn.addEventListener('pointercancel', () => {
      pillStart = null;
      this.island.classList.remove('dragging-out');
      this.island.style.transform = '';
    });

    // Click-through coordination for transparent Tauri/Electron overlay windows
    const syncInteractive = (active) => {
      if (this.onInteractiveChange) this.onInteractiveChange(Boolean(active));
    };
    this.island.addEventListener('pointerenter', () => syncInteractive(true));
    this.island.addEventListener('pointerleave', () => {
      if (!this.lightbox.classList.contains('visible')) syncInteractive(false);
    });

    window.addEventListener('resize', this._handleResize = () => {
      if (this._bubbleRunning) this._resizeCanvas();
    });
    document.addEventListener('visibilitychange', this._handleVis = () => {
      if (document.hidden && this._bubbleRunning) {
        cancelAnimationFrame(this._rafId);
        this._rafId = null;
      } else if (!document.hidden && this._bubbleRunning && !this._rafId) {
        this._lastFrameTs = performance.now();
        this._rafId = requestAnimationFrame(this._tickBubbles);
      }
    });
  }

  setPerformanceMode(enabled) {
    this.performanceMode = Boolean(enabled);
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem('ft_bubble_perf_mode', this.performanceMode ? '1' : '0');
    }
    if (this._bubbleRunning) {
      if (this.performanceMode) {
        this._stopBubbleCanvas();
        this.perfAmbient.classList.add('active');
      } else {
        this.perfAmbient.classList.remove('active');
        this._startBubbleCanvas();
      }
    }
  }

  showDragHover(detail = {}) {
    const thumb = detail.previewDataUrl || detail.tinyPreviewBase64 || '';
    this.activeFileName = detail.fileName || 'Shared File';
    this.machine.transition(BUBBLE_STATES.EDGE_HOVER, {
      transferId: detail.transferId || detail.batchId || null,
      armWatchdog: true
    });

    this.previewMedia.replaceChildren();
    if (isSafeThumbnail(thumb)) {
      const img = document.createElement('img');
      img.src = thumb;
      img.alt = this.activeFileName;
      this.previewMedia.appendChild(img);
    } else {
      this.previewMedia.appendChild(createMediaSvg(detail.fileType || ''));
    }

    const extra = detail.itemCount > 1 ? ` (+${detail.itemCount - 1})` : '';
    this.centerDot.className = 'bs-status-dot pulsing';
    this.centerModeText.textContent = 'Preview';
    this.centerFileText.textContent = `${this.activeFileName}${extra}`;
    this.centerMetaText.textContent = formatBytesCompact(detail.totalSize || detail.fileSize || 0);
    this.centerPillFill.style.width = '0%';
    this.centerPill.classList.remove('receiving');

    this.tint.classList.add('visible');
    this.centerStage.classList.remove('exiting', 'hidden-stage');
    this.centerStage.classList.add('visible', detail.edge === 'left' ? 'edge-left' : 'edge-right');
    this._startBubbles();
  }

  kickHoverWatchdog(transferId = null) {
    this.machine.kickWatchdog(transferId);
  }

  hideDragHover() {
    if (this.machine.state === BUBBLE_STATES.EDGE_HOVER) {
      this.machine.transition(BUBBLE_STATES.CANCELLED, { reason: 'sender-cancel' });
    }
    this._fadeOutScene(250);
  }

  _fadeOutScene(durationMs = 250) {
    this.root.style.setProperty('--bs-fade-ms', `${durationMs}ms`);
    this.centerStage.classList.remove('visible', 'edge-left', 'edge-right');
    this.centerStage.classList.add('exiting');
    this.tint.classList.remove('visible');
    this._stopBubbles();
  }

  startTransfer(detail = {}) {
    this.machine.transition(BUBBLE_STATES.TRANSFERRING, {
      transferId: detail.transferId || detail.batchId || null
    });
    this._releasePreviewUrl();
    this.completedItem = null;

    this.activeFileName = detail.itemCount > 1
      ? `${detail.fileName || 'Files'} (+${detail.itemCount - 1})`
      : (detail.fileName || this.activeFileName || 'Receiving file...');

    // Keep tint + bubbles + center card visible while updating pill to Receiving
    this.tint.classList.add('visible');
    this.centerStage.classList.remove('exiting');
    this.centerStage.classList.add('visible');
    this.centerDot.className = 'bs-status-dot receiving';
    this.centerModeText.textContent = 'Receiving';
    this.centerFileText.textContent = this.activeFileName;
    this.centerMetaText.textContent = '0%';
    this.centerPill.classList.add('receiving');
    this._startBubbles();

    this.island.classList.remove('completed');
    this.ringWrap.classList.remove('hidden');
    this.checkBadge.classList.add('hidden');
    this.barWrap.classList.remove('hidden');
    this.actionsRow.classList.add('hidden');

    this.islandTitle.textContent = this.activeFileName;
    this.islandSubLeft.textContent = formatBytesCompact(detail.totalSize || detail.fileSize || 0);
    this.islandSubRight.textContent = 'Starting...';
    this.updateProgress({ bytes: 0, total: detail.totalSize || detail.fileSize || 1, speedBps: 0 });
    this.island.classList.add('visible');
  }

  updateProgress({ fileName, bytes = 0, total = 0, speedBps = 0 } = {}) {
    if (this.machine.state !== BUBBLE_STATES.TRANSFERRING) return;
    if (fileName) {
      this.activeFileName = fileName;
      this.islandTitle.textContent = fileName;
      this.centerFileText.textContent = fileName;
    }
    const pct = total > 0 ? Math.min(100, Math.round((bytes / total) * 100)) : 0;
    const speedLabel = speedBps > 0 ? `${(speedBps / (1024 * 1024)).toFixed(1)} MB/s` : 'Connecting...';
    this.ringFill.setAttribute('stroke-dashoffset', String(RING_CIRC * (1 - pct / 100)));
    this.ringPct.textContent = `${pct}%`;
    this.barFill.style.width = `${pct}%`;
    this.islandSubLeft.textContent = `${formatBytesCompact(bytes)} / ${formatBytesCompact(total)}`;
    this.islandSubRight.textContent = speedLabel;
    this.centerPillFill.style.width = `${pct}%`;
    this.centerMetaText.textContent = `${pct}% • ${speedLabel}`;
  }

  showCompleted(item = {}) {
    this.machine.transition(BUBBLE_STATES.COMPLETED, {
      transferId: item.transferId || item.fileId || null
    });
    this.completedItem = item;

    // Fade out center preview card, blue tint, and bubbles in 350ms leaving ONLY the Top-Center pill
    this._fadeOutScene(350);

    this.ringWrap.classList.add('hidden');
    this.barWrap.classList.add('hidden');
    this.checkBadge.classList.remove('hidden');
    this.actionsRow.classList.remove('hidden');
    this.island.classList.add('visible', 'completed');

    this.islandTitle.textContent = item.name || this.activeFileName || 'Received File';
    const verifiedSuffix = item.sha256Verified === true ? ' • SHA-256 OK' : '';
    this.islandSubLeft.textContent = `Received • Just now${verifiedSuffix}`;
    this.islandSubRight.textContent = formatBytesCompact(item.size || 0);

    const canPreview = Boolean(item.file || item.objectUrl || item.previewSupported);
    this.previewBtn.disabled = !canPreview;
    this.previewBtn.style.opacity = canPreview ? '1' : '0.45';
    this.openFolderLabel.textContent = (this.desktopMode || item.filePath || item.autoSaved) ? 'Open folder' : 'Save';
  }

  showError(reason = 'Transfer error') {
    this.machine.transition(BUBBLE_STATES.ERROR, { reason });
    this._fadeOutScene(250);
    this.island.classList.remove('completed');
    this.islandTitle.textContent = reason;
    this.islandSubLeft.textContent = 'Bubble Share';
    this.islandSubRight.textContent = '';
    this.island.classList.add('visible');
    setTimeout(() => {
      if (this.machine.state === BUBBLE_STATES.IDLE) {
        this.island.classList.remove('visible');
      }
    }, 2200);
  }

  _ensurePreviewUrl(item) {
    if (item.objectUrl) return item.objectUrl;
    if (this.previewUrl) return this.previewUrl;
    if (typeof Blob !== 'undefined' && item.file instanceof Blob) {
      this.previewUrl = URL.createObjectURL(item.file);
      return this.previewUrl;
    }
    return null;
  }

  _releasePreviewUrl() {
    if (this.previewUrl) {
      try { URL.revokeObjectURL(this.previewUrl); } catch {}
      this.previewUrl = null;
    }
  }

  async openPreviewLightbox() {
    const item = this.completedItem;
    if (!item) return;
    this.lbTitle.textContent = item.name || 'Preview';
    this.lbBody.replaceChildren();
    const mime = String(item.mimeType || item.file?.type || '').toLowerCase();
    const lowerName = String(item.name || '').toLowerCase();
    const url = this._ensurePreviewUrl(item);

    if (!url && !(typeof Blob !== 'undefined' && item.file instanceof Blob)) {
      const p = document.createElement('p');
      p.className = 'bs-lightbox-text';
      p.textContent = 'Saved directly to disk — click Open folder to reveal it in Explorer.';
      this.lbBody.appendChild(p);
    } else if (mime.startsWith('image/') || /\.(png|jpe?g|webp|gif|bmp|avif)$/i.test(lowerName)) {
      const img = document.createElement('img');
      img.src = url;
      img.alt = item.name || 'Image preview';
      this.lbBody.appendChild(img);
    } else if (mime.startsWith('video/') || /\.(mp4|webm|mov|m4v)$/i.test(lowerName)) {
      const vid = document.createElement('video');
      vid.src = url;
      vid.controls = true;
      vid.playsInline = true;
      this.lbBody.appendChild(vid);
    } else if (mime === 'application/pdf' || lowerName.endsWith('.pdf')) {
      const frame = document.createElement('iframe');
      frame.src = url;
      frame.title = item.name || 'PDF preview';
      this.lbBody.appendChild(frame);
    } else if (
      typeof Blob !== 'undefined' &&
      item.file instanceof Blob &&
      (mime.startsWith('text/') || mime === 'application/json' || /\.(txt|md|json|csv|log|js|ts|kt|swift|xml|html|css)$/i.test(lowerName))
    ) {
      const pre = document.createElement('pre');
      pre.className = 'bs-lightbox-text';
      pre.textContent = await item.file.slice(0, 512 * 1024).text();
      this.lbBody.appendChild(pre);
    } else {
      const p = document.createElement('p');
      p.className = 'bs-lightbox-text';
      p.textContent = `${item.name || 'File'} (${formatBytesCompact(item.size || 0)})\nPreview supports images, videos, PDFs, and text files.`;
      this.lbBody.appendChild(p);
    }

    this.lightbox.classList.add('visible');
    if (this.onInteractiveChange) this.onInteractiveChange(true);
  }

  closePreviewLightbox() {
    this.lightbox.classList.remove('visible');
    this.lbBody.replaceChildren();
    if (this.onInteractiveChange && !this.island.classList.contains('visible')) {
      this.onInteractiveChange(false);
    }
  }

  dismiss() {
    this.closePreviewLightbox();
    this._fadeOutScene(250);
    this.island.classList.remove('visible', 'completed');
    this.machine.reset();
    this.completedItem = null;
    this._releasePreviewUrl();
    if (this.onInteractiveChange) this.onInteractiveChange(false);
  }

  _startBubbles() {
    if (this._bubbleRunning) return;
    this._bubbleRunning = true;
    const reduced = typeof window !== 'undefined' && window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    if (this.performanceMode || reduced) {
      this.perfAmbient.classList.add('active');
    } else {
      this.perfAmbient.classList.remove('active');
      this._startBubbleCanvas();
    }
  }

  _resizeCanvas() {
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const w = window.innerWidth;
    const h = window.innerHeight;
    this.canvas.width = Math.max(1, Math.round(w * dpr));
    this.canvas.height = Math.max(1, Math.round(h * dpr));
    this.canvas.style.width = `${w}px`;
    this.canvas.style.height = `${h}px`;
    const ctx = this.canvas.getContext('2d');
    if (ctx) ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  }

  _seedBubbles() {
    const w = window.innerWidth;
    const h = window.innerHeight;
    const count = Math.min(34, Math.max(18, Math.round(w / 42)));
    this._bubbles = Array.from({ length: count }, (_, idx) => ({
      x: Math.random() * w,
      y: h * 0.15 + Math.random() * h * 1.1,
      r: 14 + Math.random() * 42,
      vy: 38 + Math.random() * 72,
      driftAmp: 12 + Math.random() * 26,
      driftFreq: 0.55 + Math.random() * 1.05,
      phase: idx * 0.8 + Math.random() * Math.PI * 2,
      alpha: 0.24 + Math.random() * 0.34,
      hue: idx % 2 === 0 ? 'rgba(125, 211, 252,' : 'rgba(196, 181, 253,'
    }));
  }

  _startBubbleCanvas() {
    this._resizeCanvas();
    this._seedBubbles();
    this.canvas.classList.add('active');
    this._lastFrameTs = performance.now();
    if (!this._rafId) {
      this._rafId = requestAnimationFrame(this._tickBubbles);
    }
  }

  _tickBubbles = (now) => {
    if (!this._bubbleRunning || this.performanceMode) {
      this._rafId = null;
      return;
    }
    const dt = Math.min(0.05, Math.max(0.008, (now - this._lastFrameTs) / 1000));
    this._lastFrameTs = now;
    const w = window.innerWidth;
    const h = window.innerHeight;
    const ctx = this.canvas.getContext('2d');
    if (ctx) {
      ctx.clearRect(0, 0, w, h);
      const tSec = now * 0.001;
      for (const b of this._bubbles) {
        b.y -= b.vy * dt;
        const cx = b.x + Math.sin(tSec * b.driftFreq + b.phase) * b.driftAmp;
        if (b.y + b.r < -30) {
          b.y = h + b.r + Math.random() * 90;
          b.x = Math.random() * w;
        }
        // 3D glossy translucent soap/glass bubble body
        const grad = ctx.createRadialGradient(
          cx - b.r * 0.34, b.y - b.r * 0.34, b.r * 0.06,
          cx, b.y, b.r
        );
        grad.addColorStop(0, `rgba(255, 255, 255, ${b.alpha * 1.45})`);
        grad.addColorStop(0.38, `rgba(186, 230, 253, ${b.alpha * 0.25})`);
        grad.addColorStop(0.82, `${b.hue} ${b.alpha * 0.34})`);
        grad.addColorStop(1, `rgba(255, 255, 255, ${b.alpha * 0.85})`);

        ctx.beginPath();
        ctx.arc(cx, b.y, b.r, 0, Math.PI * 2);
        ctx.fillStyle = grad;
        ctx.fill();

        // Cyan/violet iridescent rim reflection
        ctx.lineWidth = 1.4;
        ctx.strokeStyle = `rgba(255, 255, 255, ${b.alpha * 1.25})`;
        ctx.stroke();

        // Specular white crescent highlight (top-left)
        ctx.beginPath();
        ctx.arc(cx, b.y, b.r * 0.72, Math.PI * 1.08, Math.PI * 1.48);
        ctx.lineWidth = Math.max(1.8, b.r * 0.11);
        ctx.lineCap = 'round';
        ctx.strokeStyle = `rgba(255, 255, 255, ${b.alpha * 1.65})`;
        ctx.stroke();

        // Secondary rim bounce (bottom-right)
        ctx.beginPath();
        ctx.arc(cx, b.y, b.r * 0.76, Math.PI * 0.12, Math.PI * 0.42);
        ctx.lineWidth = Math.max(1, b.r * 0.05);
        ctx.strokeStyle = `${b.hue} ${b.alpha * 0.9})`;
        ctx.stroke();
      }
    }
    this._rafId = requestAnimationFrame(this._tickBubbles);
  };

  _stopBubbleCanvas() {
    this.canvas.classList.remove('active');
    if (this._rafId) {
      cancelAnimationFrame(this._rafId);
      this._rafId = null;
    }
    const ctx = this.canvas.getContext('2d');
    if (ctx) ctx.clearRect(0, 0, window.innerWidth, window.innerHeight);
  }

  _stopBubbles() {
    this._bubbleRunning = false;
    this.perfAmbient.classList.remove('active');
    this._stopBubbleCanvas();
  }

  destroy() {
    this.machine.destroy();
    this.dismiss();
    window.removeEventListener('resize', this._handleResize);
    document.removeEventListener('visibilitychange', this._handleVis);
    this.root.remove();
  }
}

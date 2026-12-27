/* Modular, Transparent-Background-Ready Bubble Share Receiver Overlay:
 * - Floating Liquid Glass Preview Card (bubble:drag-hover / cancel)
 * - 60fps Translucent Floating Glass Bubbles Canvas (auto-simplified in Performance Mode)
 * - Top-Center Dynamic Island Liquid Glass Pill (Live Progress -> Completed w/ Drag, Preview, Save/Open Folder)
 * - Instant Liquid Glass Lightbox Modal (Images, Videos, PDFs, Text)
 *
 * Works standalone inside PWA/Web, Electron transparent overlay window, or Tauri alwaysOnTop overlay.
 */
'use strict';

const SAFE_DATA_IMAGE_RE = /^data:image\/(jpeg|png|webp);base64,[A-Za-z0-9+/=]+$/;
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
  return typeof src === 'string' && src.length <= 24000 && SAFE_DATA_IMAGE_RE.test(src);
}

/**
 * Generates an offscreen <canvas> JPEG thumbnail strictly under 15 KB base64
 * without blocking pointer/touch drag frames.
 */
export async function generateTinyThumbnail(file, maxBytes = 15000) {
  if (!file || typeof document === 'undefined') return '';
  const type = String(file.type || '');
  if (!type.startsWith('image/') && !type.startsWith('video/')) return '';

  const drawToTinyJpeg = (source, srcW, srcH) => {
    if (!srcW || !srcH) return '';
    const canvas = document.createElement('canvas');
    const ctx = canvas.getContext('2d');
    if (!ctx) return '';

    const attempts = [
      { maxDim: 180, quality: 0.68 },
      { maxDim: 140, quality: 0.56 },
      { maxDim: 108, quality: 0.45 },
      { maxDim: 84, quality: 0.36 }
    ];

    for (const { maxDim, quality } of attempts) {
      const scale = Math.min(1, maxDim / Math.max(srcW, srcH));
      canvas.width = Math.max(16, Math.round(srcW * scale));
      canvas.height = Math.max(16, Math.round(srcH * scale));
      ctx.clearRect(0, 0, canvas.width, canvas.height);
      ctx.drawImage(source, 0, 0, canvas.width, canvas.height);
      const url = canvas.toDataURL('image/jpeg', quality);
      if (url.length <= maxBytes) return url;
    }
    return '';
  };

  if (type.startsWith('image/')) {
    if (typeof createImageBitmap === 'function') {
      try {
        const bitmap = await createImageBitmap(file);
        const result = drawToTinyJpeg(bitmap, bitmap.width, bitmap.height);
        bitmap.close?.();
        return result;
      } catch {
        // Fallback to Image element below
      }
    }
    return new Promise((resolve) => {
      const url = URL.createObjectURL(file);
      const img = new Image();
      img.onload = () => {
        const out = drawToTinyJpeg(img, img.naturalWidth, img.naturalHeight);
        URL.revokeObjectURL(url);
        resolve(out);
      };
      img.onerror = () => {
        URL.revokeObjectURL(url);
        resolve('');
      };
      img.src = url;
    });
  }

  // Video first-frame thumbnail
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
        done(drawToTinyJpeg(video, video.videoWidth, video.videoHeight));
      }
    };
    video.onseeked = () => {
      done(drawToTinyJpeg(video, video.videoWidth, video.videoHeight));
    };
    video.onerror = () => done('');
    video.src = url;
  });
}

function createMediaSvg(mimeType = '') {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '1.9');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');

  const path = document.createElementNS(ns, 'path');
  if (mimeType.startsWith('image/')) {
    const rect = document.createElementNS(ns, 'rect');
    rect.setAttribute('x', '3'); rect.setAttribute('y', '3');
    rect.setAttribute('width', '18'); rect.setAttribute('height', '18'); rect.setAttribute('rx', '3');
    const c = document.createElementNS(ns, 'circle');
    c.setAttribute('cx', '8.5'); c.setAttribute('cy', '8.5'); c.setAttribute('r', '1.5');
    path.setAttribute('d', 'M21 15l-5-5L5 21');
    svg.append(rect, c, path);
  } else if (mimeType.startsWith('video/')) {
    const rect = document.createElementNS(ns, 'rect');
    rect.setAttribute('x', '2'); rect.setAttribute('y', '5');
    rect.setAttribute('width', '15'); rect.setAttribute('height', '14'); rect.setAttribute('rx', '2');
    path.setAttribute('d', 'M17 10l5-3v10l-5-3z');
    svg.append(rect, path);
  } else {
    path.setAttribute('d', 'M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z');
    const poly = document.createElementNS(ns, 'polyline');
    poly.setAttribute('points', '14 2 14 8 20 8');
    svg.append(path, poly);
  }
  return svg;
}

function createSmallIcon(kind) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '2.2');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');

  const p = document.createElementNS(ns, 'path');
  if (kind === 'check') {
    p.setAttribute('d', 'M20 6L9 17l-5-5');
    svg.appendChild(p);
  } else if (kind === 'drag') {
    p.setAttribute('d', 'M5 9l-3 3 3 3M9 5l3-3 3 3M15 19l-3 3-3-3M19 9l3 3-3 3M2 12h20M12 2v20');
    svg.appendChild(p);
  } else if (kind === 'eye') {
    p.setAttribute('d', 'M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z');
    const c = document.createElementNS(ns, 'circle');
    c.setAttribute('cx', '12'); c.setAttribute('cy', '12'); c.setAttribute('r', '3');
    svg.append(p, c);
  } else if (kind === 'save') {
    p.setAttribute('d', 'M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5M12 15V3');
    svg.appendChild(p);
  }
  return svg;
}

export class BubbleReceiverOverlay {
  constructor(options = {}) {
    this.mountTarget = options.mountTarget || document.body;
    this.desktopMode = Boolean(options.desktopMode);
    this.onSave = options.onSave || null;
    this.onOpenFolder = options.onOpenFolder || null;
    this.onInteractiveChange = options.onInteractiveChange || null;
    this.onDragPillOut = options.onDragPillOut || null;
    this.performanceMode = Boolean(
      options.performanceMode ??
      (typeof localStorage !== 'undefined' && localStorage.getItem('ft_bubble_perf_mode') === '1')
    );

    this.state = 'idle'; // 'idle' | 'hover' | 'transferring' | 'completed'
    this.completedItem = null; // { fileId, name, size, mimeType, file, objectUrl, autoSaved }
    this.previewUrl = null;
    this._rafId = null;
    this._bubbles = [];
    this._bubbleRunning = false;
    this._lastFrameTs = 0;

    this._buildDom();
    this._bindEvents();
  }

  _buildDom() {
    const root = document.createElement('div');
    root.className = 'bs-overlay-root';
    root.setAttribute('data-bubble-overlay', '1');

    // Bubbles Canvas (60fps) + Perf-Mode lightweight fallback
    this.canvas = document.createElement('canvas');
    this.canvas.className = 'bs-bubbles-canvas';
    this.canvas.setAttribute('aria-hidden', 'true');
    this.perfAmbient = document.createElement('div');
    this.perfAmbient.className = 'bs-perf-ambient';

    // Center Liquid Glass Preview Card
    this.previewCard = document.createElement('div');
    this.previewCard.className = 'bs-preview-card';
    this.previewCard.setAttribute('role', 'status');
    this.previewCard.setAttribute('aria-live', 'polite');

    this.previewKicker = document.createElement('span');
    this.previewKicker.className = 'bs-preview-kicker';
    this.previewKicker.textContent = 'Incoming Bubble';

    this.previewMedia = document.createElement('div');
    this.previewMedia.className = 'bs-preview-media';

    this.previewName = document.createElement('div');
    this.previewName.className = 'bs-preview-name';

    this.previewMeta = document.createElement('div');
    this.previewMeta.className = 'bs-preview-meta';

    this.previewCard.append(this.previewKicker, this.previewMedia, this.previewName, this.previewMeta);

    // Top-Center Dynamic Island Liquid Glass Pill
    this.island = document.createElement('div');
    this.island.className = 'bs-island';
    this.island.setAttribute('role', 'region');
    this.island.setAttribute('aria-label', 'Bubble Share Transfer Status');

    this.islandRow = document.createElement('div');
    this.islandRow.className = 'bs-island-row';

    this.ringWrap = document.createElement('div');
    this.ringWrap.className = 'bs-island-ring-wrap';
    const ns = 'http://www.w3.org/2000/svg';
    const ringSvg = document.createElementNS(ns, 'svg');
    ringSvg.setAttribute('class', 'bs-island-ring');
    ringSvg.setAttribute('viewBox', '0 0 38 38');
    const track = document.createElementNS(ns, 'circle');
    track.setAttribute('class', 'bs-ring-track');
    track.setAttribute('cx', '19'); track.setAttribute('cy', '19'); track.setAttribute('r', String(RING_RADIUS));
    this.ringFill = document.createElementNS(ns, 'circle');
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
    this.checkBadge.className = 'bs-island-check hidden';
    this.checkBadge.appendChild(createSmallIcon('check'));

    const info = document.createElement('div');
    info.className = 'bs-island-info';
    this.islandTitle = document.createElement('div');
    this.islandTitle.className = 'bs-island-title';
    this.islandSub = document.createElement('div');
    this.islandSub.className = 'bs-island-sub';
    this.islandSubLeft = document.createElement('span');
    this.islandSubRight = document.createElement('span');
    this.islandSub.append(this.islandSubLeft, this.islandSubRight);
    info.append(this.islandTitle, this.islandSub);

    this.closeBtn = document.createElement('button');
    this.closeBtn.type = 'button';
    this.closeBtn.className = 'bs-island-close';
    this.closeBtn.setAttribute('aria-label', 'Dismiss');
    this.closeBtn.textContent = '×';

    this.islandRow.append(this.ringWrap, this.checkBadge, info, this.closeBtn);

    this.barWrap = document.createElement('div');
    this.barWrap.className = 'bs-island-bar';
    this.barFill = document.createElement('div');
    this.barFill.className = 'bs-island-bar-fill';
    this.barWrap.appendChild(this.barFill);

    this.actionsRow = document.createElement('div');
    this.actionsRow.className = 'bs-island-actions hidden';

    this.dragPillBtn = document.createElement('button');
    this.dragPillBtn.type = 'button';
    this.dragPillBtn.className = 'bs-pill-btn bs-pill-btn--drag';
    this.dragPillBtn.draggable = true;
    this.dragPillBtn.append(createSmallIcon('drag'), document.createTextNode('Drag the pill'));

    this.previewBtn = document.createElement('button');
    this.previewBtn.type = 'button';
    this.previewBtn.className = 'bs-pill-btn';
    this.previewBtn.append(createSmallIcon('eye'), document.createTextNode('Preview'));

    this.saveBtn = document.createElement('button');
    this.saveBtn.type = 'button';
    this.saveBtn.className = 'bs-pill-btn bs-pill-btn--primary';
    this.saveBtnLabel = document.createTextNode('Save');
    this.saveBtn.append(createSmallIcon('save'), this.saveBtnLabel);

    this.actionsRow.append(this.dragPillBtn, this.previewBtn, this.saveBtn);
    this.island.append(this.islandRow, this.barWrap, this.actionsRow);

    // Instant Liquid Glass Preview Lightbox Modal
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
    this.lbSaveBtn.className = 'bs-pill-btn bs-pill-btn--primary';
    this.lbSaveBtn.style.flex = '0 0 auto';
    this.lbSaveBtn.append(createSmallIcon('save'), document.createTextNode('Save / Open Folder'));
    lbFoot.appendChild(this.lbSaveBtn);

    lbPanel.append(lbHead, this.lbBody, lbFoot);
    this.lightbox.appendChild(lbPanel);

    root.append(this.canvas, this.perfAmbient, this.previewCard, this.island, this.lightbox);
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

    const handleSaveAction = () => {
      if (!this.completedItem) return;
      if (this.desktopMode || this.completedItem.autoSaved) {
        if (this.onOpenFolder) {
          this.onOpenFolder(this.completedItem);
          return;
        }
      }
      if (this.onSave) this.onSave(this.completedItem);
    };
    this.saveBtn.addEventListener('click', handleSaveAction);
    this.lbSaveBtn.addEventListener('click', handleSaveAction);

    // Draggable pill handle: HTML5 DownloadURL + native desktop drag-out + touch drag-to-save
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
          // Safari/mobile may restrict DownloadURL
        }
      }
    });

    let pillStart = null;
    this.dragPillBtn.addEventListener('pointerdown', (e) => {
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
      if (Math.hypot(dx, dy) > 85) {
        handleSaveAction();
      }
    };
    this.dragPillBtn.addEventListener('pointerup', endPillDrag);
    this.dragPillBtn.addEventListener('pointercancel', () => {
      pillStart = null;
      this.island.classList.remove('dragging-out');
      this.island.style.transform = '';
    });

    // Click-through coordination for transparent Electron/Tauri desktop overlay windows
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
    this.state = 'hover';
    this.previewMedia.replaceChildren();
    if (isSafeThumbnail(detail.tinyPreviewBase64)) {
      const img = document.createElement('img');
      img.src = detail.tinyPreviewBase64;
      img.alt = detail.fileName || 'Incoming preview';
      this.previewMedia.appendChild(img);
    } else {
      this.previewMedia.appendChild(createMediaSvg(detail.fileType || ''));
    }

    const extra = detail.itemCount > 1 ? ` (+${detail.itemCount - 1} more)` : '';
    this.previewKicker.textContent = detail.itemCount > 1 ? `Bubble • ${detail.itemCount} items` : 'Incoming Bubble';
    this.previewName.textContent = `${detail.fileName || 'Shared File'}${extra}`;
    this.previewMeta.textContent = formatBytesCompact(detail.totalSize || detail.fileSize || 0);

    this.previewCard.classList.remove('edge-left', 'edge-right');
    this.previewCard.classList.add(detail.edge === 'left' ? 'edge-left' : 'edge-right', 'visible');
  }

  hideDragHover() {
    this.previewCard.classList.remove('visible', 'edge-left', 'edge-right');
    if (this.state === 'hover') this.state = 'idle';
  }

  startTransfer(detail = {}) {
    this.hideDragHover();
    this.state = 'transferring';
    this._releasePreviewUrl();
    this.completedItem = null;

    this.island.classList.remove('completed');
    this.ringWrap.classList.remove('hidden');
    this.checkBadge.classList.add('hidden');
    this.barWrap.classList.remove('hidden');
    this.actionsRow.classList.add('hidden');

    const label = detail.itemCount > 1
      ? `${detail.fileName || 'Files'} (+${detail.itemCount - 1})`
      : (detail.fileName || 'Receiving file...');
    this.islandTitle.textContent = label;
    this.islandSubLeft.textContent = formatBytesCompact(detail.totalSize || detail.fileSize || 0);
    this.islandSubRight.textContent = 'Starting...';
    this.updateProgress({ bytes: 0, total: detail.totalSize || detail.fileSize || 1, speedBps: 0 });
    this.island.classList.add('visible');

    this._bubbleRunning = true;
    const reduced = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    if (this.performanceMode || reduced) {
      this.perfAmbient.classList.add('active');
    } else {
      this.perfAmbient.classList.remove('active');
      this._startBubbleCanvas();
    }
  }

  updateProgress({ fileName, bytes = 0, total = 0, speedBps = 0 } = {}) {
    if (this.state !== 'transferring') return;
    if (fileName) this.islandTitle.textContent = fileName;
    const pct = total > 0 ? Math.min(100, Math.round((bytes / total) * 100)) : 0;
    const offset = RING_CIRC * (1 - pct / 100);
    this.ringFill.setAttribute('stroke-dashoffset', String(offset));
    this.ringPct.textContent = `${pct}%`;
    this.barFill.style.width = `${pct}%`;
    this.islandSubLeft.textContent = `${formatBytesCompact(bytes)} / ${formatBytesCompact(total)}`;
    this.islandSubRight.textContent = speedBps > 0 ? `${(speedBps / (1024 * 1024)).toFixed(1)} MB/s` : 'Connecting...';
  }

  showCompleted(item = {}) {
    this.hideDragHover();
    this._stopBubbles();
    this.state = 'completed';
    this.completedItem = item;

    this.ringWrap.classList.add('hidden');
    this.barWrap.classList.add('hidden');
    this.checkBadge.classList.remove('hidden');
    this.actionsRow.classList.remove('hidden');
    this.island.classList.add('visible', 'completed');

    this.islandTitle.textContent = item.name || 'Received File';
    this.islandSubLeft.textContent = 'Received • Just now';
    this.islandSubRight.textContent = formatBytesCompact(item.size || 0);

    const canPreview = Boolean(item.file || item.objectUrl || item.previewSupported);
    this.previewBtn.disabled = !canPreview;
    this.previewBtn.style.opacity = canPreview ? '1' : '0.45';
    this.saveBtnLabel.textContent = (this.desktopMode || item.autoSaved) ? 'Open Folder' : 'Save';
  }

  _ensurePreviewUrl(item) {
    if (item.objectUrl) return item.objectUrl;
    if (this.previewUrl) return this.previewUrl;
    if (item.file instanceof Blob) {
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

    if (!url && !(item.file instanceof Blob)) {
      const p = document.createElement('p');
      p.className = 'bs-lightbox-text';
      p.textContent = 'File saved directly to disk — click Save / Open Folder to view it.';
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
      item.file instanceof Blob &&
      (mime.startsWith('text/') || mime === 'application/json' || /\.(txt|md|json|csv|log|js|ts|kt|swift|xml|html|css)$/i.test(lowerName))
    ) {
      const pre = document.createElement('pre');
      pre.className = 'bs-lightbox-text';
      const slice = item.file.slice(0, 512 * 1024);
      pre.textContent = await slice.text();
      this.lbBody.appendChild(pre);
    } else {
      const p = document.createElement('p');
      p.className = 'bs-lightbox-text';
      p.textContent = `${item.name || 'File'} (${formatBytesCompact(item.size || 0)})\nPreview is available for images, videos, PDFs, and text files.`;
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
    this.hideDragHover();
    this._stopBubbles();
    this.island.classList.remove('visible', 'completed');
    this.state = 'idle';
    this.completedItem = null;
    this._releasePreviewUrl();
    if (this.onInteractiveChange) this.onInteractiveChange(false);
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
    const count = Math.min(28, Math.max(14, Math.round(w / 52)));
    this._bubbles = Array.from({ length: count }, (_, idx) => ({
      x: Math.random() * w,
      y: h + Math.random() * h * 0.65,
      r: 12 + Math.random() * 34,
      vy: 42 + Math.random() * 78,
      driftAmp: 12 + Math.random() * 24,
      driftFreq: 0.6 + Math.random() * 1.1,
      phase: idx * 0.7 + Math.random() * Math.PI * 2,
      alpha: 0.22 + Math.random() * 0.32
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
        if (b.y + b.r < -24) {
          b.y = h + b.r + Math.random() * 80;
          b.x = Math.random() * w;
        }
        const grad = ctx.createRadialGradient(
          cx - b.r * 0.3, b.y - b.r * 0.32, b.r * 0.08,
          cx, b.y, b.r
        );
        grad.addColorStop(0, `rgba(255, 255, 255, ${b.alpha * 1.45})`);
        grad.addColorStop(0.55, `rgba(125, 211, 252, ${b.alpha * 0.42})`);
        grad.addColorStop(1, `rgba(37, 99, 235, ${b.alpha * 0.14})`);

        ctx.beginPath();
        ctx.arc(cx, b.y, b.r, 0, Math.PI * 2);
        ctx.fillStyle = grad;
        ctx.fill();
        ctx.lineWidth = 1.2;
        ctx.strokeStyle = `rgba(255, 255, 255, ${b.alpha * 1.15})`;
        ctx.stroke();

        ctx.beginPath();
        ctx.arc(cx - b.r * 0.32, b.y - b.r * 0.34, b.r * 0.2, 0, Math.PI * 2);
        ctx.fillStyle = `rgba(255, 255, 255, ${b.alpha * 1.6})`;
        ctx.fill();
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
    this.dismiss();
    window.removeEventListener('resize', this._handleResize);
    document.removeEventListener('visibilitychange', this._handleVis);
    this.root.remove();
  }
}

/* Bubble Share Sender Studio:
 * - Active Connected Device pill + Refresh / Switch Device ("My Devices" + OAuth Hook)
 * - "My Stuff" Media Picker (Photos | Files | Folders) + Multi-Select + Async <15KB Thumbnails
 * - 60fps Pointer/Touch/Mouse Edge-Drag Gesture (18% left/right edge threshold, haptics, aura)
 * - Live Signaling: bubble:drag-hover -> bubble:drag-cancel -> bubble:drop-commit
 */
'use strict';

import { generateTinyThumbnail, formatBytesCompact } from './bubble-overlay.js';

export const EDGE_THRESHOLD_RATIO = 0.18;
const MY_DEVICES_KEY = 'ft_my_devices';

export function detectBubbleEdge(clientX, viewportWidth, ratio = EDGE_THRESHOLD_RATIO) {
  const w = Number(viewportWidth) || 0;
  if (w <= 0) return null;
  const threshold = w * ratio;
  if (clientX <= threshold) return 'left';
  if (clientX >= w - threshold) return 'right';
  return null;
}

export function loadSavedDevices(storage = typeof localStorage !== 'undefined' ? localStorage : null) {
  if (!storage) return [];
  try {
    const raw = storage.getItem(MY_DEVICES_KEY);
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed.slice(0, 12) : [];
  } catch {
    return [];
  }
}

export function savePairedDevice(deviceMeta, code, storage = typeof localStorage !== 'undefined' ? localStorage : null) {
  if (!storage || !deviceMeta) return [];
  const name = String(deviceMeta.name || 'Device').slice(0, 64);
  const os = String(deviceMeta.os || 'Unknown').slice(0, 32);
  const list = loadSavedDevices(storage).filter((d) => !(d.name === name && d.os === os));
  const entry = {
    id: `${os}_${name}`.toLowerCase().replace(/[^a-z0-9]+/g, '_'),
    name,
    os,
    lastCode: String(code || '').replace(/[^0-9]/g, '').slice(0, 6),
    lastSeenAt: Date.now()
  };
  const next = [entry, ...list].slice(0, 10);
  try {
    storage.setItem(MY_DEVICES_KEY, JSON.stringify(next));
  } catch {
    // ignore storage quota errors
  }
  return next;
}

function createGlyphSvg(kind) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '1.9');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');

  const p = document.createElementNS(ns, 'path');
  if (kind === 'video') {
    const rect = document.createElementNS(ns, 'rect');
    rect.setAttribute('x', '2'); rect.setAttribute('y', '5');
    rect.setAttribute('width', '15'); rect.setAttribute('height', '14'); rect.setAttribute('rx', '2');
    p.setAttribute('d', 'M17 10l5-3v10l-5-3z');
    svg.append(rect, p);
  } else if (kind === 'folder') {
    p.setAttribute('d', 'M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z');
    svg.appendChild(p);
  } else if (kind === 'plus') {
    p.setAttribute('d', 'M12 5v14M5 12h14');
    svg.appendChild(p);
  } else {
    p.setAttribute('d', 'M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z');
    const poly = document.createElementNS(ns, 'polyline');
    poly.setAttribute('points', '14 2 14 8 20 8');
    svg.append(p, poly);
  }
  return svg;
}

export class BubbleShareController {
  constructor({
    container,
    engine,
    overlay,
    onSwitchDevice = null,
    onJoinCode = null,
    onNotify = null,
    desktopApi = typeof window !== 'undefined' ? window.desktopApi : null
  }) {
    this.container = container;
    this.engine = engine;
    this.overlay = overlay;
    this.onSwitchDevice = onSwitchDevice;
    this.onJoinCode = onJoinCode;
    this.onNotify = onNotify;
    this.desktopApi = desktopApi || null;

    this.activeTab = 'photos'; // 'photos' | 'files' | 'folders'
    this.multiSelect = false;
    this.selectedIds = new Set();
    this.items = []; // { id, file, category, name, size, type, previewBase64, thumbPending }
    this.peerName = 'Connected Device';
    this.overlayActive = false;

    this._dragState = null;
    this._bottomToastTimer = null;
    this._nextItemId = 1;

    this._buildDom();
    this._bindEvents();
  }

  _buildDom() {
    this.studio = document.createElement('section');
    this.studio.className = 'bs-studio';
    this.studio.setAttribute('aria-label', 'Bubble Share Edge Drag Studio');

    // Header: Active Connected Device Pill + Controls
    const header = document.createElement('div');
    header.className = 'bs-studio-header';

    this.activePill = document.createElement('div');
    this.activePill.className = 'bs-active-pill';
    const dot = document.createElement('span');
    dot.className = 'bs-pulse-dot';
    this.activePillLabel = document.createElement('span');
    this.activePillLabel.textContent = 'Connected Device — Ready. Drag to either edge to send.';
    this.activePill.append(dot, this.activePillLabel);

    const actions = document.createElement('div');
    actions.className = 'bs-header-actions';

    this.perfBtn = document.createElement('button');
    this.perfBtn.type = 'button';
    this.perfBtn.className = `bs-chip-btn${this.overlay?.performanceMode ? ' active' : ''}`;
    this.perfBtn.textContent = this.overlay?.performanceMode ? 'Perf Mode: ON' : 'Perf Mode';

    if (this.desktopApi?.toggleBubbleOverlay) {
      this.overlayBtn = document.createElement('button');
      this.overlayBtn.type = 'button';
      this.overlayBtn.className = 'bs-chip-btn';
      this.overlayBtn.textContent = 'Desktop Bubbles';
      actions.appendChild(this.overlayBtn);
    }

    this.switchBtn = document.createElement('button');
    this.switchBtn.type = 'button';
    this.switchBtn.className = 'bs-chip-btn';
    this.switchBtn.textContent = 'Refresh / Switch Device';

    actions.append(this.perfBtn, this.switchBtn);
    header.append(this.activePill, actions);

    // Picker Bar: Liquid Glass Segmented Tabs + Multi-Select Toggle
    const pickerBar = document.createElement('div');
    pickerBar.className = 'bs-picker-bar';

    this.segmented = document.createElement('div');
    this.segmented.className = 'bs-segmented';
    this.segmented.setAttribute('role', 'tablist');
    this.tabButtons = {};
    for (const [key, label] of [['photos', 'Photos'], ['files', 'Files'], ['folders', 'Folders']]) {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = `bs-seg-tab${key === this.activeTab ? ' active' : ''}`;
      btn.setAttribute('role', 'tab');
      btn.setAttribute('aria-selected', key === this.activeTab ? 'true' : 'false');
      btn.dataset.tab = key;
      btn.textContent = label;
      this.tabButtons[key] = btn;
      this.segmented.appendChild(btn);
    }

    const pickerRight = document.createElement('div');
    pickerRight.className = 'bs-header-actions';
    this.multiBtn = document.createElement('button');
    this.multiBtn.type = 'button';
    this.multiBtn.className = 'bs-chip-btn';
    this.multiBtn.textContent = 'Multi-select';

    this.sendSelectedBtn = document.createElement('button');
    this.sendSelectedBtn.type = 'button';
    this.sendSelectedBtn.className = 'bs-chip-btn active hidden';
    this.sendSelectedBtn.textContent = 'Send Selected';

    pickerRight.append(this.multiBtn, this.sendSelectedBtn);
    pickerBar.append(this.segmented, pickerRight);

    // Helper Hint
    const hint = document.createElement('p');
    hint.className = 'bs-hint';
    const hintDot = document.createElement('span');
    hintDot.className = 'bs-hint-dot';
    hint.append(hintDot, document.createTextNode('Hold & drag any item to either edge. Release to send or pull back to cancel.'));

    // Hidden Native Inputs
    this.inputPhotos = document.createElement('input');
    this.inputPhotos.type = 'file';
    this.inputPhotos.accept = 'image/*,video/*';
    this.inputPhotos.multiple = true;
    this.inputPhotos.className = 'sr-only';

    this.inputFiles = document.createElement('input');
    this.inputFiles.type = 'file';
    this.inputFiles.multiple = true;
    this.inputFiles.className = 'sr-only';

    this.inputFolders = document.createElement('input');
    this.inputFolders.type = 'file';
    this.inputFolders.multiple = true;
    this.inputFolders.setAttribute('webkitdirectory', '');
    this.inputFolders.className = 'sr-only';

    // Media Thumbnail Grid
    this.grid = document.createElement('div');
    this.grid.className = 'bs-media-grid';

    this.studio.append(header, pickerBar, hint, this.inputPhotos, this.inputFiles, this.inputFolders, this.grid);
    this.container.appendChild(this.studio);

    // Edge Auras + Drag Ghost + Bottom Sent Toast (mounted on body for viewport edges)
    this.leftAura = document.createElement('div');
    this.leftAura.className = 'bs-edge-aura bs-edge-aura--left';
    this.leftAuraBadge = document.createElement('span');
    this.leftAuraBadge.className = 'bs-edge-badge';
    this.leftAuraBadge.textContent = 'Release to send';
    this.leftAura.appendChild(this.leftAuraBadge);

    this.rightAura = document.createElement('div');
    this.rightAura.className = 'bs-edge-aura bs-edge-aura--right';
    this.rightAuraBadge = document.createElement('span');
    this.rightAuraBadge.className = 'bs-edge-badge';
    this.rightAuraBadge.textContent = 'Release to send';
    this.rightAura.appendChild(this.rightAuraBadge);

    this.ghost = document.createElement('div');
    this.ghost.className = 'bs-drag-ghost';
    this.ghostThumb = document.createElement('div');
    this.ghostThumb.className = 'bs-drag-ghost-thumb';
    this.ghostName = document.createElement('div');
    this.ghostName.className = 'bs-drag-ghost-name';
    this.ghostCount = document.createElement('div');
    this.ghostCount.className = 'bs-drag-ghost-count hidden';
    this.ghost.append(this.ghostThumb, this.ghostName, this.ghostCount);

    this.bottomToast = document.createElement('div');
    this.bottomToast.className = 'bs-bottom-toast';
    this.bottomToast.setAttribute('role', 'status');
    this.bottomToast.setAttribute('aria-live', 'polite');

    // "My Devices" Quick-Switcher Modal
    this.devicesModal = document.createElement('div');
    this.devicesModal.className = 'bs-modal-backdrop';
    this.devicesModal.setAttribute('role', 'dialog');
    this.devicesModal.setAttribute('aria-modal', 'true');
    const modalCard = document.createElement('div');
    modalCard.className = 'bs-modal-card';
    const modalHead = document.createElement('div');
    modalHead.className = 'bs-modal-head';
    const modalTitle = document.createElement('h4');
    modalTitle.textContent = 'My Devices & Quick Switch';
    this.modalCloseBtn = document.createElement('button');
    this.modalCloseBtn.type = 'button';
    this.modalCloseBtn.className = 'bs-island-close';
    this.modalCloseBtn.style.background = 'rgba(15, 23, 42, 0.14)';
    this.modalCloseBtn.style.color = 'inherit';
    this.modalCloseBtn.textContent = '×';
    modalHead.append(modalTitle, this.modalCloseBtn);

    this.deviceListEl = document.createElement('div');
    this.deviceListEl.className = 'bs-device-list';

    const oauthHook = document.createElement('div');
    oauthHook.className = 'bs-oauth-hook';
    const oauthText = document.createElement('span');
    oauthText.textContent = 'Google Account Auto-Pairing hook ready (add OAuth Client ID to enable cloud sync).';
    const oauthBtn = document.createElement('button');
    oauthBtn.type = 'button';
    oauthBtn.className = 'bs-chip-btn';
    oauthBtn.textContent = 'Connect';
    oauthBtn.addEventListener('click', () => {
      if (this.onNotify) {
        this.onNotify('Google OAuth Client ID not configured yet — using LAN & 6-digit saved devices.');
      }
    });
    oauthHook.append(oauthText, oauthBtn);

    modalCard.append(modalHead, this.deviceListEl, oauthHook);
    this.devicesModal.appendChild(modalCard);

    document.body.append(this.leftAura, this.rightAura, this.ghost, this.bottomToast, this.devicesModal);
    this.renderGrid();
  }

  _bindEvents() {
    Object.entries(this.tabButtons).forEach(([tab, btn]) => {
      btn.addEventListener('click', () => {
        this.activeTab = tab;
        Object.entries(this.tabButtons).forEach(([k, b]) => {
          b.classList.toggle('active', k === tab);
          b.setAttribute('aria-selected', k === tab ? 'true' : 'false');
        });
        this.renderGrid();
      });
    });

    this.multiBtn.addEventListener('click', () => {
      this.multiSelect = !this.multiSelect;
      if (!this.multiSelect) this.selectedIds.clear();
      this.multiBtn.classList.toggle('active', this.multiSelect);
      this._syncSelectedBtn();
      this.renderGrid();
    });

    this.sendSelectedBtn.addEventListener('click', () => {
      const batch = this.items.filter((i) => this.selectedIds.has(i.id));
      if (batch.length > 0) this._commitBatchSend(batch, 'right');
    });

    this.perfBtn.addEventListener('click', () => {
      const next = !this.overlay?.performanceMode;
      this.overlay?.setPerformanceMode(next);
      this.perfBtn.classList.toggle('active', next);
      this.perfBtn.textContent = next ? 'Perf Mode: ON' : 'Perf Mode';
      if (this.desktopApi?.sendBubbleEventToOverlay) {
        this.desktopApi.sendBubbleEventToOverlay({ type: 'bubble:perf-mode', enabled: next });
      }
    });

    if (this.overlayBtn) {
      this.overlayBtn.addEventListener('click', async () => {
        this.overlayActive = await this.desktopApi.toggleBubbleOverlay(!this.overlayActive);
        this.overlayBtn.classList.toggle('active', this.overlayActive);
        this.overlayBtn.textContent = this.overlayActive ? 'Overlay: ON' : 'Desktop Bubbles';
      });
    }

    this.switchBtn.addEventListener('click', () => this.openDevicesModal());
    this.modalCloseBtn.addEventListener('click', () => this.closeDevicesModal());
    this.devicesModal.addEventListener('click', (e) => {
      if (e.target === this.devicesModal) this.closeDevicesModal();
    });

    this.inputPhotos.addEventListener('change', (e) => { this.addFiles(e.target.files, 'photos'); e.target.value = ''; });
    this.inputFiles.addEventListener('change', (e) => { this.addFiles(e.target.files, 'files'); e.target.value = ''; });
    this.inputFolders.addEventListener('change', (e) => { this.addFiles(e.target.files, 'folders'); e.target.value = ''; });

    // Support dragging files straight from Windows Explorer / macOS Finder to either screen edge
    let osDragEdge = null;
    window.addEventListener('dragover', (e) => {
      if (!this.engine.roomCode || !this.container?.closest?.('.view.active') || !e.dataTransfer?.types?.includes('Files')) return;
      e.preventDefault();
      const edge = detectBubbleEdge(e.clientX, window.innerWidth);
      this._setEdgeAura(true, edge);
      if (edge && edge !== osDragEdge) {
        osDragEdge = edge;
        this.engine.sendBubbleEvent('bubble:drag-hover', {
          fileName: 'Dropped File',
          fileSize: 0,
          fileType: '',
          tinyPreviewBase64: '',
          edge,
          itemCount: 1,
          totalSize: 0
        });
      } else if (!edge && osDragEdge) {
        osDragEdge = null;
        this.engine.sendBubbleEvent('bubble:drag-cancel', {});
      }
    });
    window.addEventListener('dragleave', (e) => {
      if (e.relatedTarget === null && osDragEdge) {
        osDragEdge = null;
        this._setEdgeAura(false, null);
        this.engine.sendBubbleEvent('bubble:drag-cancel', {});
      }
    });
    window.addEventListener('drop', (e) => {
      if (!this.engine.roomCode || !this.container?.closest?.('.view.active') || !e.dataTransfer?.files?.length) return;
      const edge = detectBubbleEdge(e.clientX, window.innerWidth);
      if (edge) {
        e.preventDefault();
        osDragEdge = null;
        this._setEdgeAura(false, null);
        const added = this.addFiles(e.dataTransfer.files, 'files');
        this._commitBatchSend(added, edge);
      }
    });
  }

  setPeerConnected(deviceMeta, code) {
    this.peerName = String(deviceMeta?.name || 'Connected Device');
    this.activePillLabel.textContent = `${this.peerName} — Ready. Drag to either edge to send.`;
    this.leftAuraBadge.textContent = `Send to ${this.peerName}`;
    this.rightAuraBadge.textContent = `Send to ${this.peerName}`;
    savePairedDevice(deviceMeta, code);
  }

  reset() {
    this.selectedIds.clear();
    this._syncSelectedBtn();
    this._setEdgeAura(false, null);
    this._hideGhost();
    this.closeDevicesModal();
  }

  _triggerPicker(category = this.activeTab) {
    if (category === 'photos') this.inputPhotos.click();
    else if (category === 'folders') this.inputFolders.click();
    else this.inputFiles.click();
  }

  addFiles(fileList, categoryHint = this.activeTab) {
    const incoming = Array.from(fileList || []).filter(Boolean);
    const created = [];
    for (const file of incoming) {
      const mime = String(file.type || '');
      const inferredCategory =
        categoryHint === 'folders' || file.webkitRelativePath
          ? 'folders'
          : (mime.startsWith('image/') || mime.startsWith('video/') ? 'photos' : 'files');
      const item = {
        id: `bs_${this._nextItemId++}`,
        file,
        category: inferredCategory,
        name: file.webkitRelativePath || file.name,
        size: file.size || 0,
        type: mime || 'application/octet-stream',
        previewBase64: '',
        thumbPending: mime.startsWith('image/') || mime.startsWith('video/')
      };
      this.items.unshift(item);
      created.push(item);
      if (item.thumbPending) {
        this._generateThumbAsync(item);
      }
    }
    this.items = this.items.slice(0, 60);
    this.renderGrid();
    return created;
  }

  _generateThumbAsync(item) {
    const run = async () => {
      try {
        const b64 = await generateTinyThumbnail(item.file, 15000);
        item.previewBase64 = b64;
        item.thumbPending = false;
        const imgEl = this.grid.querySelector(`[data-item-id="${item.id}"] img`);
        if (imgEl && b64) {
          imgEl.src = b64;
        } else if (b64) {
          const thumbWrap = this.grid.querySelector(`[data-item-id="${item.id}"] .bs-item-thumb`);
          if (thumbWrap) {
            thumbWrap.replaceChildren();
            const img = document.createElement('img');
            img.src = b64;
            img.alt = item.name;
            thumbWrap.appendChild(img);
          }
        }
      } catch {
        item.thumbPending = false;
      }
    };
    if (typeof requestIdleCallback === 'function') {
      requestIdleCallback(() => { run(); }, { timeout: 500 });
    } else {
      setTimeout(run, 16);
    }
  }

  _syncSelectedBtn() {
    const count = this.selectedIds.size;
    this.sendSelectedBtn.classList.toggle('hidden', count === 0);
    this.sendSelectedBtn.textContent = `Send Selected (${count})`;
  }

  renderGrid() {
    this.grid.replaceChildren();
    const filtered = this.items.filter((i) => i.category === this.activeTab);

    if (filtered.length === 0) {
      const empty = document.createElement('div');
      empty.className = 'bs-media-empty';
      empty.setAttribute('role', 'button');
      empty.tabIndex = 0;
      const iconKind = this.activeTab === 'folders' ? 'folder' : (this.activeTab === 'photos' ? 'plus' : 'file');
      empty.appendChild(createGlyphSvg(iconKind));
      const title = document.createElement('strong');
      title.textContent = this.activeTab === 'photos'
        ? 'Add Photos or Videos'
        : this.activeTab === 'folders'
          ? 'Add a Folder'
          : 'Add Any File';
      const sub = document.createElement('span');
      sub.textContent = 'Hold & drag any item to the left or right edge to bubble-send.';
      sub.style.fontSize = '12px';
      empty.append(title, sub);
      empty.addEventListener('click', () => this._triggerPicker(this.activeTab));
      empty.addEventListener('keydown', (e) => {
        if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); this._triggerPicker(this.activeTab); }
      });
      this.grid.appendChild(empty);
      return;
    }

    const addTile = document.createElement('button');
    addTile.type = 'button';
    addTile.className = 'bs-add-tile';
    addTile.append(createGlyphSvg('plus'), document.createTextNode(`Add ${this.activeTab}`));
    addTile.addEventListener('click', () => this._triggerPicker(this.activeTab));
    this.grid.appendChild(addTile);

    for (const item of filtered) {
      const card = document.createElement('div');
      card.className = `bs-item-card${this.selectedIds.has(item.id) ? ' selected' : ''}`;
      card.dataset.itemId = item.id;
      card.setAttribute('role', 'button');
      card.tabIndex = 0;

      if (this.multiSelect) {
        const chk = document.createElement('div');
        chk.className = 'bs-item-check';
        chk.textContent = this.selectedIds.has(item.id) ? '✓' : '';
        card.appendChild(chk);
      }

      const thumb = document.createElement('div');
      thumb.className = 'bs-item-thumb';
      if (item.previewBase64) {
        const img = document.createElement('img');
        img.src = item.previewBase64;
        img.alt = item.name;
        thumb.appendChild(img);
      } else {
        const glyph = item.type.startsWith('video/')
          ? 'video'
          : (item.category === 'folders' ? 'folder' : 'file');
        thumb.appendChild(createGlyphSvg(glyph));
      }

      const nameEl = document.createElement('div');
      nameEl.className = 'bs-item-name';
      nameEl.textContent = item.name.split('/').pop() || item.name;
      const sizeEl = document.createElement('div');
      sizeEl.className = 'bs-item-size';
      sizeEl.textContent = formatBytesCompact(item.size);

      card.append(thumb, nameEl, sizeEl);
      this._attachCardGestures(card, item);
      this.grid.appendChild(card);
    }
  }

  _attachCardGestures(card, item) {
    card.addEventListener('click', () => {
      if (this._dragState?.didDrag) return;
      if (this.multiSelect) {
        if (this.selectedIds.has(item.id)) this.selectedIds.delete(item.id);
        else this.selectedIds.add(item.id);
        this._syncSelectedBtn();
        this.renderGrid();
      }
    });

    card.addEventListener('pointerdown', (e) => {
      if (e.button && e.button !== 0) return;
      const startX = e.clientX;
      const startY = e.clientY;
      let started = false;
      let currentEdge = null;
      let holdTimer = null;

      const batch = (this.multiSelect && this.selectedIds.has(item.id))
        ? this.items.filter((i) => this.selectedIds.has(i.id))
        : [item];

      const beginDrag = (cx, cy) => {
        if (started) return;
        started = true;
        card.classList.add('dragging');
        card.style.touchAction = 'none';
        try { card.setPointerCapture(e.pointerId); } catch {}
        this._dragState = { didDrag: true, pointerId: e.pointerId };
        this._showGhost(item, batch.length, cx, cy, false);
        this._setEdgeAura(true, null);
      };

      if (e.pointerType !== 'mouse') {
        holdTimer = setTimeout(() => beginDrag(startX, startY), 160);
      }

      const onMove = (ev) => {
        if (ev.pointerId !== e.pointerId) return;
        const dx = ev.clientX - startX;
        const dy = ev.clientY - startY;
        if (!started) {
          if (e.pointerType === 'mouse' && Math.hypot(dx, dy) >= 8) {
            beginDrag(ev.clientX, ev.clientY);
          } else if (e.pointerType !== 'mouse') {
            if (Math.abs(dx) >= 12 && Math.abs(dx) > Math.abs(dy)) {
              clearTimeout(holdTimer);
              beginDrag(ev.clientX, ev.clientY);
            } else if (Math.abs(dy) >= 14) {
              clearTimeout(holdTimer);
              cleanup();
              return;
            }
          }
          if (!started) return;
        }
        ev.preventDefault();
        const edge = detectBubbleEdge(ev.clientX, window.innerWidth);
        this._moveGhost(ev.clientX, ev.clientY, Boolean(edge));
        this._setEdgeAura(true, edge);

        if (edge && edge !== currentEdge) {
          currentEdge = edge;
          try { navigator.vibrate?.(25); } catch {}
          const totalSize = batch.reduce((acc, b) => acc + (b.size || 0), 0);
          this.engine.sendBubbleEvent('bubble:drag-hover', {
            fileName: item.name.split('/').pop() || item.name,
            fileSize: item.size,
            fileType: item.type,
            tinyPreviewBase64: item.previewBase64 || '',
            edge,
            itemCount: batch.length,
            totalSize
          });
        } else if (!edge && currentEdge) {
          currentEdge = null;
          this.engine.sendBubbleEvent('bubble:drag-cancel', {});
        }
      };

      const cleanup = () => {
        clearTimeout(holdTimer);
        card.classList.remove('dragging');
        card.style.touchAction = '';
        card.removeEventListener('pointermove', onMove);
        card.removeEventListener('pointerup', onUp);
        card.removeEventListener('pointercancel', onCancel);
        this._hideGhost();
        this._setEdgeAura(false, null);
        setTimeout(() => { this._dragState = null; }, 50);
      };

      const onUp = (ev) => {
        if (ev.pointerId !== e.pointerId) return;
        const releaseEdge = started ? detectBubbleEdge(ev.clientX, window.innerWidth) : null;
        const wasDragging = started;
        cleanup();
        if (wasDragging && releaseEdge) {
          this._commitBatchSend(batch, releaseEdge);
        } else if (wasDragging && currentEdge) {
          this.engine.sendBubbleEvent('bubble:drag-cancel', {});
        }
      };

      const onCancel = () => {
        if (currentEdge) {
          this.engine.sendBubbleEvent('bubble:drag-cancel', {});
        }
        cleanup();
      };

      card.addEventListener('pointermove', onMove);
      card.addEventListener('pointerup', onUp);
      card.addEventListener('pointercancel', onCancel);
    });
  }

  _commitBatchSend(batchItems, edge) {
    if (!batchItems || batchItems.length === 0) return;
    const primary = batchItems[0];
    const totalSize = batchItems.reduce((acc, b) => acc + (b.size || 0), 0);
    const { batchId } = this.engine.queueBubbleFiles(batchItems.map((b) => b.file));

    this.engine.sendBubbleEvent('bubble:drop-commit', {
      fileName: primary.name.split('/').pop() || primary.name,
      fileSize: primary.size,
      fileType: primary.type,
      tinyPreviewBase64: primary.previewBase64 || '',
      edge,
      itemCount: batchItems.length,
      totalSize,
      batchId
    });

    this.showBottomToast(`Sent to ${this.peerName}`);
    if (this.multiSelect) {
      this.selectedIds.clear();
      this._syncSelectedBtn();
      this.renderGrid();
    }
  }

  _setEdgeAura(visible, armedEdge) {
    this.leftAura.classList.toggle('visible', Boolean(visible));
    this.rightAura.classList.toggle('visible', Boolean(visible));
    this.leftAura.classList.toggle('armed', armedEdge === 'left');
    this.rightAura.classList.toggle('armed', armedEdge === 'right');
  }

  _showGhost(item, count, cx, cy, armed) {
    this.ghostThumb.replaceChildren();
    if (item.previewBase64) {
      const img = document.createElement('img');
      img.src = item.previewBase64;
      img.alt = '';
      this.ghostThumb.appendChild(img);
    } else {
      this.ghostThumb.appendChild(createGlyphSvg(item.type.startsWith('video/') ? 'video' : 'file'));
    }
    this.ghostName.textContent = item.name.split('/').pop() || item.name;
    this.ghostCount.classList.toggle('hidden', count <= 1);
    this.ghostCount.textContent = String(count);
    this._moveGhost(cx, cy, armed);
  }

  _moveGhost(cx, cy, armed) {
    const x = cx - 76;
    const y = cy - 76;
    this.ghost.style.transform = `translate3d(${Math.round(x)}px, ${Math.round(y)}px, 0) scale(${armed ? 1.07 : 1})`;
    this.ghost.classList.toggle('armed', Boolean(armed));
  }

  _hideGhost() {
    this.ghost.style.transform = 'translate3d(-9999px, -9999px, 0)';
    this.ghost.classList.remove('armed');
  }

  showBottomToast(text) {
    this.bottomToast.textContent = text;
    this.bottomToast.classList.add('visible');
    clearTimeout(this._bottomToastTimer);
    this._bottomToastTimer = setTimeout(() => {
      this.bottomToast.classList.remove('visible');
    }, 2600);
  }

  async openDevicesModal() {
    this.deviceListEl.replaceChildren();
    const saved = loadSavedDevices();
    let lanPeers = [];
    if (this.desktopApi?.getNearbyPeers) {
      lanPeers = await this.desktopApi.getNearbyPeers().catch(() => []);
    }

    const addRow = (title, subtitle, actionLabel, onAction) => {
      const row = document.createElement('div');
      row.className = 'bs-device-row';
      const meta = document.createElement('div');
      meta.className = 'bs-device-meta';
      const s = document.createElement('strong');
      s.textContent = title;
      const sub = document.createElement('span');
      sub.textContent = subtitle;
      meta.append(s, sub);
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'bs-chip-btn active';
      btn.textContent = actionLabel;
      btn.addEventListener('click', onAction);
      row.append(meta, btn);
      this.deviceListEl.appendChild(row);
    };

    for (const p of lanPeers) {
      addRow(p.name, `Nearby LAN • Code ${p.code}`, 'Connect', () => {
        this.closeDevicesModal();
        if (this.onJoinCode) this.onJoinCode(p.code, p.wsUrl);
      });
    }
    for (const d of saved) {
      addRow(d.name, `Saved • ${d.os}${d.lastCode ? ` • Last ${d.lastCode}` : ''}`, 'Reconnect', () => {
        this.closeDevicesModal();
        if (d.lastCode && this.onJoinCode) this.onJoinCode(d.lastCode);
        else if (this.onSwitchDevice) this.onSwitchDevice();
      });
    }
    if (lanPeers.length === 0 && saved.length === 0) {
      const empty = document.createElement('p');
      empty.style.fontSize = '12.5px';
      empty.style.color = 'var(--bs-muted)';
      empty.textContent = 'No saved or nearby LAN devices yet. Switch to enter a 6-digit code.';
      this.deviceListEl.appendChild(empty);
    }

    const newRoomBtn = document.createElement('button');
    newRoomBtn.type = 'button';
    newRoomBtn.className = 'bs-chip-btn';
    newRoomBtn.style.width = '100%';
    newRoomBtn.style.justifyContent = 'center';
    newRoomBtn.textContent = 'Disconnect & Pair Another Device';
    newRoomBtn.addEventListener('click', () => {
      this.closeDevicesModal();
      if (this.onSwitchDevice) this.onSwitchDevice();
    });
    this.deviceListEl.appendChild(newRoomBtn);

    this.devicesModal.classList.add('visible');
  }

  closeDevicesModal() {
    this.devicesModal.classList.remove('visible');
  }
}

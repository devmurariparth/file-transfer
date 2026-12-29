/* Bubble Share Sender Studio & Gesture Engine:
 * - Top bar: <- Bubble Share | Refresh | Settings
 * - Active Device Card (Liquid Glass): device icon, name, online dot, "Ready. Drag to either edge to send."
 * - "My stuff" header w/ item count + refresh, 3 segmented tabs (Photos | Files | Folders)
 * - 220ms long-press (<10px tolerance) before LIFTED so vertical scrolling never breaks
 * - 16% edge hover (with 22% hysteresis pull-back cancel), <12KB cached WebP/JPEG thumbnail, 1s heartbeat
 */
'use strict';

import {
  BubbleStateMachine,
  BUBBLE_STATES,
  HOVER_EDGE_RATIO,
  CANCEL_EDGE_RATIO,
  LONG_PRESS_MS,
  LONG_PRESS_MOVE_PX,
  HOVER_HEARTBEAT_MS,
  MAX_PREVIEW_BYTES,
  detectEdgeZone
} from './bubble-state.js';
import { generateTinyThumbnail, formatBytesCompact } from './bubble-overlay.js';

export const EDGE_THRESHOLD_RATIO = HOVER_EDGE_RATIO;
const MY_DEVICES_KEY = 'ft_my_devices';

export function detectBubbleEdge(clientX, viewportWidth, ratio = HOVER_EDGE_RATIO) {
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
  try { storage.setItem(MY_DEVICES_KEY, JSON.stringify(next)); } catch {}
  return next;
}

function makeSvg(paths) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('fill', 'none');
  svg.setAttribute('stroke', 'currentColor');
  svg.setAttribute('stroke-width', '2');
  svg.setAttribute('stroke-linecap', 'round');
  svg.setAttribute('stroke-linejoin', 'round');
  for (const [tag, attrs] of paths) {
    const node = document.createElementNS(ns, tag);
    for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, String(v));
    svg.appendChild(node);
  }
  return svg;
}

function createGlyphSvg(kind) {
  if (kind === 'video') {
    return makeSvg([
      ['rect', { x: 2, y: 5, width: 15, height: 14, rx: 2 }],
      ['path', { d: 'M17 10l5-3v10l-5-3z' }]
    ]);
  }
  if (kind === 'folder') {
    return makeSvg([['path', { d: 'M22 19a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h5l2 3h9a2 2 0 0 1 2 2z' }]]);
  }
  if (kind === 'plus') {
    return makeSvg([['path', { d: 'M12 5v14M5 12h14' }]]);
  }
  return makeSvg([
    ['path', { d: 'M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z' }],
    ['polyline', { points: '14 2 14 8 20 8' }]
  ]);
}

export class BubbleShareController {
  constructor({
    container,
    engine,
    overlay,
    onSwitchDevice = null,
    onJoinCode = null,
    onNotify = null,
    onBack = null,
    desktopApi = typeof window !== 'undefined' ? window.desktopApi : null
  }) {
    this.container = container;
    this.engine = engine;
    this.overlay = overlay;
    this.onSwitchDevice = onSwitchDevice;
    this.onJoinCode = onJoinCode;
    this.onNotify = onNotify;
    this.onBack = onBack;
    this.desktopApi = desktopApi || null;

    this.activeTab = 'photos';
    this.multiSelect = false;
    this.selectedIds = new Set();
    this.items = [];
    this.peerName = 'Connected Device';
    this.overlayActive = false;
    this._nextItemId = 1;
    this._dragState = null;
    this._heartbeatTimer = null;
    this._bottomToastTimer = null;
    this.machine = new BubbleStateMachine();

    this._buildDom();
    this._bindEvents();
  }

  _buildDom() {
    this.studio = document.createElement('section');
    this.studio.className = 'bs-studio';
    this.studio.setAttribute('aria-label', 'Bubble Share Edge Drag Studio');

    // Top bar: <- Bubble Share | Refresh | Settings
    const topBar = document.createElement('div');
    topBar.className = 'bs-topbar';

    this.backBtn = document.createElement('button');
    this.backBtn.type = 'button';
    this.backBtn.className = 'bs-back-title';
    this.backBtn.append(
      makeSvg([['path', { d: 'M19 12H5M12 19l-7-7 7-7' }]]),
      document.createTextNode('Bubble Share')
    );

    const topActions = document.createElement('div');
    topActions.className = 'bs-header-actions';

    if (this.desktopApi?.toggleBubbleOverlay) {
      this.overlayBtn = document.createElement('button');
      this.overlayBtn.type = 'button';
      this.overlayBtn.className = 'bs-chip-btn';
      this.overlayBtn.textContent = 'Desktop Bubbles';
      topActions.appendChild(this.overlayBtn);
    }

    this.refreshBtn = document.createElement('button');
    this.refreshBtn.type = 'button';
    this.refreshBtn.className = 'bs-chip-btn';
    this.refreshBtn.textContent = 'Refresh';

    this.settingsBtn = document.createElement('button');
    this.settingsBtn.type = 'button';
    this.settingsBtn.className = 'bs-icon-circle';
    this.settingsBtn.setAttribute('aria-label', 'Bubble Share Settings');
    this.settingsBtn.appendChild(makeSvg([
      ['circle', { cx: 12, cy: 12, r: 3 }],
      ['path', { d: 'M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09A1.65 1.65 0 0 0 9 19.4a1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09A1.65 1.65 0 0 0 4.6 9a1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9c.26.6.77 1.02 1.4 1.09H21a2 2 0 1 1 0 4h-.09c-.66.06-1.25.49-1.51 1.1z' }]
    ]));

    topActions.append(this.refreshBtn, this.settingsBtn);
    topBar.append(this.backBtn, topActions);

    // Active Device Card (Liquid Glass — tap to switch devices)
    this.deviceCard = document.createElement('button');
    this.deviceCard.type = 'button';
    this.deviceCard.className = 'bs-active-device-card';

    const devIcon = document.createElement('div');
    devIcon.className = 'bs-device-avatar';
    devIcon.appendChild(makeSvg([
      ['rect', { x: 3, y: 4, width: 18, height: 13, rx: 2 }],
      ['path', { d: 'M8 21h8M12 17v4' }]
    ]));

    const devMeta = document.createElement('div');
    devMeta.className = 'bs-device-info';
    const devTitleRow = document.createElement('div');
    devTitleRow.className = 'bs-device-title-row';
    this.activeDeviceName = document.createElement('strong');
    this.activeDeviceName.textContent = 'Connected Device';
    const onlineDot = document.createElement('span');
    onlineDot.className = 'bs-pulse-dot';
    devTitleRow.append(onlineDot, this.activeDeviceName);
    this.activeDeviceSub = document.createElement('span');
    this.activeDeviceSub.className = 'bs-device-sub';
    this.activeDeviceSub.textContent = 'Ready. Drag to either edge to send.';
    devMeta.append(devTitleRow, this.activeDeviceSub);

    const switchHint = document.createElement('span');
    switchHint.className = 'bs-switch-tag';
    switchHint.textContent = 'Switch';
    this.deviceCard.append(devIcon, devMeta, switchHint);

    // "My stuff" Section Header w/ item count + refresh
    const stuffHead = document.createElement('div');
    stuffHead.className = 'bs-stuff-head';
    const stuffTitleWrap = document.createElement('div');
    stuffTitleWrap.className = 'bs-stuff-title';
    const stuffTitle = document.createElement('strong');
    stuffTitle.textContent = 'My stuff';
    this.itemCountBadge = document.createElement('span');
    this.itemCountBadge.className = 'bs-count-badge';
    this.itemCountBadge.textContent = '0';
    stuffTitleWrap.append(stuffTitle, this.itemCountBadge);

    const stuffActions = document.createElement('div');
    stuffActions.className = 'bs-header-actions';
    this.multiBtn = document.createElement('button');
    this.multiBtn.type = 'button';
    this.multiBtn.className = 'bs-chip-btn';
    this.multiBtn.textContent = 'Multi-select';
    this.sendSelectedBtn = document.createElement('button');
    this.sendSelectedBtn.type = 'button';
    this.sendSelectedBtn.className = 'bs-chip-btn active hidden';
    this.sendSelectedBtn.textContent = 'Send Selected';
    this.stuffRefreshBtn = document.createElement('button');
    this.stuffRefreshBtn.type = 'button';
    this.stuffRefreshBtn.className = 'bs-icon-circle';
    this.stuffRefreshBtn.setAttribute('aria-label', 'Refresh My stuff');
    this.stuffRefreshBtn.appendChild(makeSvg([
      ['polyline', { points: '23 4 23 10 17 10' }],
      ['path', { d: 'M20.49 15a9 9 0 1 1-2.12-9.36L23 10' }]
    ]));
    stuffActions.append(this.multiBtn, this.sendSelectedBtn, this.stuffRefreshBtn);
    stuffHead.append(stuffTitleWrap, stuffActions);

    // 3 Segmented Liquid Glass Tabs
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

    const hint = document.createElement('p');
    hint.className = 'bs-hint';
    const hintDot = document.createElement('span');
    hintDot.className = 'bs-hint-dot';
    hint.append(hintDot, document.createTextNode('Hold & drag any item to either edge. Release to send or pull back to cancel.'));

    // Hidden file pickers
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

    this.grid = document.createElement('div');
    this.grid.className = 'bs-media-grid';

    this.studio.append(
      topBar,
      this.deviceCard,
      stuffHead,
      this.segmented,
      hint,
      this.grid,
      this.inputPhotos,
      this.inputFiles,
      this.inputFolders
    );
    this.container.appendChild(this.studio);

    // Floating viewport overlays: Left/Right edge auras, circular glossy bubble ghost, bottom pills/toast
    this.leftAura = document.createElement('div');
    this.leftAura.className = 'bs-edge-aura bs-edge-aura--left';
    this.leftAuraBadge = document.createElement('div');
    this.leftAuraBadge.className = 'bs-edge-badge';
    this.leftAuraBadge.textContent = 'Release to send';
    this.leftAura.appendChild(this.leftAuraBadge);

    this.rightAura = document.createElement('div');
    this.rightAura.className = 'bs-edge-aura bs-edge-aura--right';
    this.rightAuraBadge = document.createElement('div');
    this.rightAuraBadge.className = 'bs-edge-badge';
    this.rightAuraBadge.textContent = 'Release to send';
    this.rightAura.appendChild(this.rightAuraBadge);

    // Circular glossy preview bubble following pointer at 60fps
    this.ghost = document.createElement('div');
    this.ghost.className = 'bs-drag-bubble';
    this.ghostThumb = document.createElement('div');
    this.ghostThumb.className = 'bs-drag-bubble-media';
    this.ghostGloss = document.createElement('div');
    this.ghostGloss.className = 'bs-drag-bubble-gloss';
    this.ghostCount = document.createElement('span');
    this.ghostCount.className = 'bs-drag-ghost-count hidden';
    this.ghost.append(this.ghostThumb, this.ghostGloss, this.ghostCount);

    // Bottom blue glass pill shown during LIFTED / EDGE_HOVER
    this.dragGuidePill = document.createElement('div');
    this.dragGuidePill.className = 'bs-guide-pill';
    this.dragGuidePill.textContent = 'Drag to either edge';

    // Bottom light-glass confirmation toast shown on commit
    this.bottomToast = document.createElement('div');
    this.bottomToast.className = 'bs-bottom-toast';
    this.bottomToast.setAttribute('role', 'status');

    // Settings & My Devices modal
    this.devicesModal = document.createElement('div');
    this.devicesModal.className = 'bs-modal-backdrop';
    const card = document.createElement('div');
    card.className = 'bs-modal-card';
    const head = document.createElement('div');
    head.className = 'bs-modal-head';
    const h4 = document.createElement('h4');
    h4.textContent = 'My Devices & Bubble Settings';
    this.modalCloseBtn = document.createElement('button');
    this.modalCloseBtn.type = 'button';
    this.modalCloseBtn.className = 'bs-chip-btn';
    this.modalCloseBtn.textContent = 'Close';
    head.append(h4, this.modalCloseBtn);

    this.perfRow = document.createElement('div');
    this.perfRow.className = 'bs-device-row';
    this.perfRow.style.marginBottom = '10px';
    const perfMeta = document.createElement('div');
    perfMeta.className = 'bs-device-meta';
    const perfStrong = document.createElement('strong');
    perfStrong.textContent = 'Performance Mode';
    const perfSpan = document.createElement('span');
    perfSpan.textContent = 'Simplify canvas bubbles for low-power devices';
    perfMeta.append(perfStrong, perfSpan);
    this.perfBtn = document.createElement('button');
    this.perfBtn.type = 'button';
    this.perfBtn.className = `bs-chip-btn${this.overlay?.performanceMode ? ' active' : ''}`;
    this.perfBtn.textContent = this.overlay?.performanceMode ? 'ON' : 'OFF';
    this.perfRow.append(perfMeta, this.perfBtn);

    this.deviceListEl = document.createElement('div');
    this.deviceListEl.className = 'bs-device-list';

    const oauthBox = document.createElement('div');
    oauthBox.className = 'bs-oauth-hook';
    const oauthText = document.createElement('span');
    oauthText.textContent = 'Google "My Devices" auto-pairing activates once OAuth Client ID is configured.';
    const oauthBadge = document.createElement('strong');
    oauthBadge.textContent = 'OAuth Hook';
    oauthBox.append(oauthText, oauthBadge);

    card.append(head, this.perfRow, this.deviceListEl, oauthBox);
    this.devicesModal.appendChild(card);

    document.body.append(this.leftAura, this.rightAura, this.ghost, this.dragGuidePill, this.bottomToast, this.devicesModal);
    this.renderGrid();
  }

  _bindEvents() {
    this.backBtn.addEventListener('click', () => {
      if (this.onBack) this.onBack();
      else if (this.onSwitchDevice) this.onSwitchDevice();
    });

    this.refreshBtn.addEventListener('click', () => this.openDevicesModal());
    this.stuffRefreshBtn.addEventListener('click', () => {
      this.renderGrid();
      this.onNotify?.('Refreshed My stuff');
    });
    this.settingsBtn.addEventListener('click', () => this.openDevicesModal());
    this.deviceCard.addEventListener('click', () => this.openDevicesModal());
    this.modalCloseBtn.addEventListener('click', () => this.closeDevicesModal());
    this.devicesModal.addEventListener('click', (e) => {
      if (e.target === this.devicesModal) this.closeDevicesModal();
    });

    Object.entries(this.tabButtons).forEach(([tab, btn]) => {
      btn.addEventListener('click', () => {
        this.activeTab = tab;
        Object.entries(this.tabButtons).forEach(([k, el]) => {
          el.classList.toggle('active', k === tab);
          el.setAttribute('aria-selected', k === tab ? 'true' : 'false');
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
      if (batch.length > 0) this._commitBatchSend(batch, 'right', `tr_${Date.now()}`);
    });

    this.perfBtn.addEventListener('click', () => {
      const next = !this.overlay?.performanceMode;
      this.overlay?.setPerformanceMode(next);
      this.perfBtn.classList.toggle('active', next);
      this.perfBtn.textContent = next ? 'ON' : 'OFF';
      this.desktopApi?.sendBubbleEventToOverlay?.({ type: 'bubble:perf-mode', enabled: next });
    });

    if (this.overlayBtn) {
      this.overlayBtn.addEventListener('click', async () => {
        this.overlayActive = await this.desktopApi.toggleBubbleOverlay(!this.overlayActive);
        this.overlayBtn.classList.toggle('active', this.overlayActive);
        this.overlayBtn.textContent = this.overlayActive ? 'Overlay: ON' : 'Desktop Bubbles';
      });
    }

    this.inputPhotos.addEventListener('change', (e) => { this.addFiles(e.target.files, 'photos'); e.target.value = ''; });
    this.inputFiles.addEventListener('change', (e) => { this.addFiles(e.target.files, 'files'); e.target.value = ''; });
    this.inputFolders.addEventListener('change', (e) => { this.addFiles(e.target.files, 'folders'); e.target.value = ''; });

    // Safety cleanup if window loses focus mid-hover
    window.addEventListener('blur', () => {
      if (this.machine.state === BUBBLE_STATES.EDGE_HOVER) {
        const tid = this.machine.transferId;
        this._stopHeartbeat();
        this.machine.transition(BUBBLE_STATES.CANCELLED, { transferId: tid });
        this.engine.sendBubbleEvent('bubble:cancel', { transferId: tid });
        this._clearDragUi();
      }
    });

    // OS Finder/Explorer file drag directly to either edge (16% enter / 22% exit)
    let osEdge = null;
    let osTid = null;
    window.addEventListener('dragover', (e) => {
      if (!this.engine.roomCode || !this.container?.closest?.('.view.active') || !e.dataTransfer?.types?.includes('Files')) return;
      e.preventDefault();
      const edge = detectEdgeZone(e.clientX, window.innerWidth, osEdge);
      this._setEdgeAura(true, edge);
      if (edge && edge !== osEdge) {
        osEdge = edge;
        osTid = `tr_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`;
        this.dragGuidePill.classList.add('visible');
        this.dragGuidePill.textContent = `Release to send ${edge}`;
        this.engine.sendBubbleEvent('bubble:hover', {
          transferId: osTid,
          fileName: 'Dropped File',
          fileSize: 0,
          fileType: '',
          previewDataUrl: '',
          edge,
          itemCount: 1,
          totalSize: 0
        });
        this._startHeartbeat(osTid);
      } else if (!edge && osEdge) {
        this._stopHeartbeat();
        this.engine.sendBubbleEvent('bubble:cancel', { transferId: osTid });
        osEdge = null;
        osTid = null;
        this.dragGuidePill.textContent = 'Drag to either edge';
      }
    });
    window.addEventListener('dragleave', (e) => {
      if (e.relatedTarget === null && osEdge) {
        this._stopHeartbeat();
        this.engine.sendBubbleEvent('bubble:cancel', { transferId: osTid });
        osEdge = null;
        osTid = null;
        this._setEdgeAura(false, null);
        this.dragGuidePill.classList.remove('visible');
      }
    });
    window.addEventListener('drop', (e) => {
      if (!this.engine.roomCode || !this.container?.closest?.('.view.active') || !e.dataTransfer?.files?.length) return;
      const edge = detectEdgeZone(e.clientX, window.innerWidth, osEdge);
      if (edge) {
        e.preventDefault();
        const tid = osTid || `tr_${Date.now()}`;
        this._stopHeartbeat();
        osEdge = null;
        osTid = null;
        this._setEdgeAura(false, null);
        this.dragGuidePill.classList.remove('visible');
        const added = this.addFiles(e.dataTransfer.files, 'files');
        this._commitBatchSend(added, edge, tid);
      }
    });
  }

  _startHeartbeat(transferId) {
    this._stopHeartbeat();
    if (!transferId) return;
    this._heartbeatTimer = setInterval(() => {
      if (this.machine.state === BUBBLE_STATES.EDGE_HOVER || transferId) {
        this.engine.sendBubbleEvent('bubble:heartbeat', { transferId });
      }
    }, HOVER_HEARTBEAT_MS);
  }

  _stopHeartbeat() {
    if (this._heartbeatTimer) {
      clearInterval(this._heartbeatTimer);
      this._heartbeatTimer = null;
    }
  }

  setPeerConnected(deviceMeta, code) {
    this.peerName = String(deviceMeta?.name || 'Connected Device');
    this.activeDeviceName.textContent = this.peerName;
    this.activeDeviceSub.textContent = 'Ready. Drag to either edge to send.';
    this.leftAuraBadge.textContent = `Send to ${this.peerName}`;
    this.rightAuraBadge.textContent = `Send to ${this.peerName}`;
    savePairedDevice(deviceMeta, code);
  }

  reset() {
    this._stopHeartbeat();
    this.machine.reset();
    for (const item of this.items) {
      if (item.localPreviewUrl) {
        try { URL.revokeObjectURL(item.localPreviewUrl); } catch {}
        item.localPreviewUrl = '';
      }
    }
    this.selectedIds.clear();
    this._syncSelectedBtn();
    this._clearDragUi();
    this.closeDevicesModal();
  }

  _clearDragUi() {
    document.body.classList.remove('bs-scroll-lock');
    this.grid.classList.remove('bs-grid-dimmed');
    this.dragGuidePill.classList.remove('visible');
    this.dragGuidePill.textContent = 'Drag to either edge';
    this._setEdgeAura(false, null);
    this._hideGhost();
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
      const localPreviewUrl = mime.startsWith('image/') && typeof URL !== 'undefined' && URL.createObjectURL
        ? URL.createObjectURL(file)
        : '';
      const item = {
        id: `bs_${this._nextItemId++}`,
        file,
        category: inferredCategory,
        name: file.webkitRelativePath || file.name,
        size: file.size || 0,
        type: mime || 'application/octet-stream',
        localPreviewUrl,
        previewDataUrl: '',
        thumbPromise: null
      };
      this.items.unshift(item);
      created.push(item);
      if (mime.startsWith('image/') || mime.startsWith('video/')) {
        this._ensureThumbCached(item);
      }
    }
    this.items = this.items.slice(0, 60);
    this.itemCountBadge.textContent = String(this.items.length);
    this.renderGrid();
    return created;
  }

  _ensureThumbCached(item) {
    if (item.previewDataUrl) return Promise.resolve(item.previewDataUrl);
    if (item.thumbPromise) return item.thumbPromise;
    item.thumbPromise = generateTinyThumbnail(item.file, MAX_PREVIEW_BYTES)
      .then((url) => {
        item.previewDataUrl = url || '';
        // Only paint tiny signaling thumb on grid when no crisp full-res localPreviewUrl exists
        if (!item.localPreviewUrl) {
          const thumbWrap = this.grid.querySelector(`[data-item-id="${item.id}"] .bs-item-thumb`);
          if (thumbWrap && url) {
            thumbWrap.replaceChildren();
            const img = document.createElement('img');
            img.src = url;
            img.alt = item.name;
            thumbWrap.appendChild(img);
          }
        }
        return item.previewDataUrl;
      })
      .catch(() => '');
    return item.thumbPromise;
  }

  _syncSelectedBtn() {
    const count = this.selectedIds.size;
    this.sendSelectedBtn.classList.toggle('hidden', count === 0);
    this.sendSelectedBtn.textContent = `Send Selected (${count})`;
  }

  renderGrid() {
    this.grid.replaceChildren();
    this.itemCountBadge.textContent = String(this.items.length);
    const filtered = this.items.filter((i) => i.category === this.activeTab);

    if (filtered.length === 0) {
      const empty = document.createElement('div');
      empty.className = 'bs-media-empty';
      empty.setAttribute('role', 'button');
      empty.tabIndex = 0;
      empty.appendChild(createGlyphSvg(this.activeTab === 'folders' ? 'folder' : (this.activeTab === 'photos' ? 'plus' : 'file')));
      const title = document.createElement('strong');
      title.textContent = this.activeTab === 'photos'
        ? 'Add Photos or Videos'
        : this.activeTab === 'folders'
          ? 'Add a Folder'
          : 'Add Any File';
      const sub = document.createElement('span');
      sub.textContent = 'Hold 220ms & drag any item to either edge to bubble-send.';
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
      const crispSrc = item.localPreviewUrl || item.previewDataUrl;
      if (crispSrc) {
        const img = document.createElement('img');
        img.src = crispSrc;
        img.alt = item.name;
        img.decoding = 'async';
        thumb.appendChild(img);
      } else {
        thumb.appendChild(createGlyphSvg(item.type.startsWith('video/') ? 'video' : (item.category === 'folders' ? 'folder' : 'file')));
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
      const transferId = `tr_${Date.now()}_${Math.random().toString(36).slice(2, 6)}`;
      let lifted = false;
      let currentEdge = null;
      let cancelledBeforeLift = false;
      let holdTimer = null;

      const batch = (this.multiSelect && this.selectedIds.has(item.id))
        ? this.items.filter((i) => this.selectedIds.has(i.id))
        : [item];

      const enterLifted = (cx, cy) => {
        if (lifted || cancelledBeforeLift) return;
        lifted = true;
        this.machine.transition(BUBBLE_STATES.LIFTED, { transferId });
        card.classList.add('dragging');
        card.style.touchAction = 'none';
        document.body.classList.add('bs-scroll-lock');
        this.grid.classList.add('bs-grid-dimmed');
        try { card.setPointerCapture(e.pointerId); } catch {}
        try { navigator.vibrate?.(20); } catch {}
        this._dragState = { didDrag: true, pointerId: e.pointerId };
        this._showGhost(item, batch.length, cx, cy, false);
        this._setEdgeAura(true, null);
        this.dragGuidePill.textContent = 'Drag to either edge';
        this.dragGuidePill.classList.add('visible');
      };

      // Strict 220ms long-press (<10px movement tolerance) so normal scrolling NEVER breaks
      holdTimer = setTimeout(() => enterLifted(startX, startY), LONG_PRESS_MS);

      const onMove = (ev) => {
        if (ev.pointerId !== e.pointerId) return;
        const dist = Math.hypot(ev.clientX - startX, ev.clientY - startY);

        if (!lifted) {
          if (dist >= LONG_PRESS_MOVE_PX) {
            cancelledBeforeLift = true;
            clearTimeout(holdTimer);
            cleanup();
          }
          return;
        }

        ev.preventDefault();
        const edge = detectEdgeZone(ev.clientX, window.innerWidth, currentEdge);
        this._moveGhost(ev.clientX, ev.clientY, Boolean(edge));
        this._setEdgeAura(true, edge);

        if (edge && edge !== currentEdge) {
          currentEdge = edge;
          this.machine.transition(BUBBLE_STATES.EDGE_HOVER, { transferId });
          this.dragGuidePill.textContent = `Release to send (${edge})`;
          try { navigator.vibrate?.(30); } catch {}

          const totalSize = batch.reduce((acc, b) => acc + (b.size || 0), 0);
          const emitHover = (previewDataUrl) => {
            if (this.machine.state !== BUBBLE_STATES.EDGE_HOVER || this.machine.transferId !== transferId) return;
            this.engine.sendBubbleEvent('bubble:hover', {
              transferId,
              fileName: item.name.split('/').pop() || item.name,
              fileSize: item.size,
              fileType: item.type,
              previewDataUrl: previewDataUrl || '',
              edge,
              itemCount: batch.length,
              totalSize
            });
          };
          if (item.previewDataUrl) {
            emitHover(item.previewDataUrl);
          } else {
            emitHover('');
            this._ensureThumbCached(item).then((url) => {
              if (url) emitHover(url);
            });
          }
          this._startHeartbeat(transferId);
        } else if (!edge && currentEdge) {
          // Pulled back past 22% hysteresis threshold -> return to LIFTED + cancel receiver preview
          currentEdge = null;
          this._stopHeartbeat();
          this.machine.transition(BUBBLE_STATES.LIFTED, { transferId });
          this.dragGuidePill.textContent = 'Drag to either edge';
          this.engine.sendBubbleEvent('bubble:cancel', { transferId });
        }
      };

      const cleanup = () => {
        clearTimeout(holdTimer);
        card.classList.remove('dragging');
        card.style.touchAction = '';
        card.removeEventListener('pointermove', onMove);
        card.removeEventListener('pointerup', onUp);
        card.removeEventListener('pointercancel', onCancel);
        this._clearDragUi();
        setTimeout(() => { this._dragState = null; }, 60);
      };

      const onUp = (ev) => {
        if (ev.pointerId !== e.pointerId) return;
        const releaseEdge = lifted ? detectEdgeZone(ev.clientX, window.innerWidth, currentEdge) : null;
        const wasLifted = lifted;
        const hadHover = Boolean(currentEdge);
        this._stopHeartbeat();
        cleanup();

        if (wasLifted && releaseEdge) {
          this._commitBatchSend(batch, releaseEdge, transferId);
        } else if (wasLifted) {
          this.machine.transition(BUBBLE_STATES.CANCELLED, { transferId });
          if (hadHover) {
            this.engine.sendBubbleEvent('bubble:cancel', { transferId });
          }
        }
      };

      const onCancel = () => {
        this._stopHeartbeat();
        const hadHover = Boolean(currentEdge);
        cleanup();
        if (lifted) {
          this.machine.transition(BUBBLE_STATES.CANCELLED, { transferId });
          if (hadHover) {
            this.engine.sendBubbleEvent('bubble:cancel', { transferId });
          }
        }
      };

      card.addEventListener('pointermove', onMove);
      card.addEventListener('pointerup', onUp);
      card.addEventListener('pointercancel', onCancel);
    });
  }

  _commitBatchSend(batchItems, edge, transferId = `tr_${Date.now()}`) {
    if (!batchItems || batchItems.length === 0) return;
    const primary = batchItems[0];
    const totalSize = batchItems.reduce((acc, b) => acc + (b.size || 0), 0);
    this.machine.transition(BUBBLE_STATES.TRANSFERRING, { transferId });

    const { batchId } = this.engine.queueBubbleFiles(batchItems.map((b) => b.file));

    this.engine.sendBubbleEvent('bubble:commit', {
      transferId,
      fileName: primary.name.split('/').pop() || primary.name,
      fileSize: primary.size,
      fileType: primary.type,
      previewDataUrl: primary.previewDataUrl || '',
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
    setTimeout(() => {
      if (this.machine.state === BUBBLE_STATES.TRANSFERRING && this.machine.transferId === transferId) {
        this.machine.transition(BUBBLE_STATES.COMPLETED, { transferId });
      }
    }, 800);
  }

  _setEdgeAura(visible, armedEdge) {
    this.leftAura.classList.toggle('visible', Boolean(visible));
    this.rightAura.classList.toggle('visible', Boolean(visible));
    this.leftAura.classList.toggle('armed', armedEdge === 'left');
    this.rightAura.classList.toggle('armed', armedEdge === 'right');
  }

  _showGhost(item, count, cx, cy, armed) {
    this.ghostThumb.replaceChildren();
    const ghostSrc = item.localPreviewUrl || item.previewDataUrl;
    if (ghostSrc) {
      const img = document.createElement('img');
      img.src = ghostSrc;
      img.alt = '';
      img.decoding = 'async';
      this.ghostThumb.appendChild(img);
    } else {
      this.ghostThumb.appendChild(createGlyphSvg(item.type.startsWith('video/') ? 'video' : 'file'));
    }
    this.ghostCount.classList.toggle('hidden', count <= 1);
    this.ghostCount.textContent = String(count);
    this._moveGhost(cx, cy, armed);
  }

  _moveGhost(cx, cy, armed) {
    this.ghost.style.transform = `translate3d(${Math.round(cx - 56)}px, ${Math.round(cy - 56)}px, 0) scale(${armed ? 1.12 : 1})`;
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

export { CANCEL_EDGE_RATIO, LONG_PRESS_MS, LONG_PRESS_MOVE_PX };

/* Runtime configuration + automatic Tauri v2 desktopApi bridge */
'use strict';

(function initFtConfig() {
  const existing = (typeof window !== 'undefined' && window.__FT_CONFIG__) || {};
  const defaultRepo = 'devmurariparth/file-transfer';
  const defaultSignalingUrl = 'https://file-transfer-webrtc.devmurariparth410.workers.dev';
  const merged = {
    githubRepo: existing.githubRepo || defaultRepo,
    signalingUrl: String(existing.signalingUrl || defaultSignalingUrl).trim().replace(/\/+$/, ''),
    appName: existing.appName || 'FILE TRANSFER',
    releasesUrl: ''
  };
  if (/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(merged.githubRepo)) {
    merged.releasesUrl = `https://github.com/${merged.githubRepo}/releases`;
  }
  if (typeof window !== 'undefined') {
    window.__FT_CONFIG__ = merged;
    attachTauriBridge();
  }

  function attachTauriBridge() {
    if (window.desktopApi || !window.__TAURI__ || !window.__TAURI__.core || typeof window.__TAURI__.core.invoke !== 'function') {
      return;
    }
    const invoke = window.__TAURI__.core.invoke;
    const listen = window.__TAURI__.event && window.__TAURI__.event.listen;
    let cachedIconPath = '';
    invoke('get_drag_icon_path').then((p) => { cachedIconPath = String(p || ''); }).catch(() => {});

    window.desktopApi = {
      platform: 'win32',
      runtime: 'tauri',
      getSaveDir: () => invoke('get_save_dir'),
      setSaveDir: (dir) => invoke('set_save_dir', { dir: String(dir || '') }),
      openDownloadsFolder: (filePath = '') => invoke('open_downloads_folder', { filePath: filePath ? String(filePath) : null }),
      toggleBubbleOverlay: (enabled) => invoke('toggle_bubble_overlay', { enabled: Boolean(enabled) }),
      sendBubbleEventToOverlay: (payload) => { invoke('send_bubble_event', { payload }).catch(() => {}); },
      onBubbleEvent: (callback) => {
        if (typeof listen !== 'function') return () => {};
        let unlisten = null;
        listen('bubble-event', (event) => callback(event && event.payload)).then((fn) => { unlisten = fn; }).catch(() => {});
        return () => { if (typeof unlisten === 'function') unlisten(); };
      },
      setOverlayInteractive: (active) => { invoke('set_overlay_interactive', { active: Boolean(active) }).catch(() => {}); },
      openDiskSink: ({ fileId, fileName }) => invoke('open_disk_sink', { fileId: String(fileId), fileName: String(fileName || 'file.bin') }),
      writeDiskChunk: (fileId, bytes) => invoke('write_disk_chunk', { fileId: String(fileId), bytes }),
      closeDiskSink: (fileId) => invoke('close_disk_sink', { fileId: String(fileId) }),
      abortDiskSink: (fileId) => invoke('abort_disk_sink', { fileId: String(fileId) }),
      startFileDrag: (fileRef) => {
        const filePath = typeof fileRef === 'string' ? fileRef : (fileRef && fileRef.filePath ? String(fileRef.filePath) : '');
        if (!filePath) return;
        invoke('plugin:drag|start_drag', {
          item: [filePath],
          icon: cachedIconPath || filePath
        }).catch(() => {});
      }
    };
  }
})();

/* Runtime configuration for FILE TRANSFER (overwritten on Cloudflare Pages / Tauri builds by scripts/build-pages.js) */
'use strict';

(function initFtConfig() {
  const existing = (typeof window !== 'undefined' && window.__FT_CONFIG__) || {};
  // Set via GITHUB_REPO (or VITE_GITHUB_REPO) env var during `npm run build`,
  // or edit this default string directly for static deploys (format: "owner/repo").
  const defaultRepo = 'devmurariparth/file-transfer';
  const merged = {
    githubRepo: existing.githubRepo || defaultRepo,
    appName: existing.appName || 'FILE TRANSFER',
    releasesUrl: ''
  };
  if (/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(merged.githubRepo)) {
    merged.releasesUrl = `https://github.com/${merged.githubRepo}/releases`;
  }
  if (typeof window !== 'undefined') {
    window.__FT_CONFIG__ = merged;

    // Auto-bridge Tauri v2 commands into window.desktopApi so Bubble Share overlay
    // and Downloads folder opening work identically in both Electron and Tauri v2.
    if (!window.desktopApi && window.__TAURI__ && window.__TAURI__.core && typeof window.__TAURI__.core.invoke === 'function') {
      const invoke = window.__TAURI__.core.invoke;
      const listen = window.__TAURI__.event && window.__TAURI__.event.listen;
      window.desktopApi = {
        platform: 'win32',
        runtime: 'tauri',
        openDownloadsFolder: () => invoke('open_downloads_folder'),
        toggleBubbleOverlay: (enabled) => invoke('toggle_bubble_overlay', { enabled: Boolean(enabled) }),
        sendBubbleEventToOverlay: (payload) => { invoke('send_bubble_event', { payload }).catch(() => {}); },
        onBubbleEvent: (callback) => {
          if (typeof listen !== 'function') return () => {};
          let unlisten = null;
          listen('bubble-event', (event) => callback(event && event.payload)).then((fn) => { unlisten = fn; }).catch(() => {});
          return () => { if (typeof unlisten === 'function') unlisten(); };
        },
        setOverlayInteractive: (active) => { invoke('set_overlay_interactive', { active: Boolean(active) }).catch(() => {}); }
      };
    }
  }
})();

/* Adaptive 4-tier zero-RAM receiver sink for 10 GB - 50 GB+ files across Desktop, Android, and iOS */
'use strict';

export class AdaptiveStreamSaver {
  constructor() {
    this.directoryHandle = null;
    this.swReady = false;
    this.opfsWorker = null;
    this.opfsSupported = Boolean(
      typeof Worker !== 'undefined' &&
      navigator.storage &&
      typeof navigator.storage.getDirectory === 'function'
    );
    this.fsAccessSupported = Boolean(
      typeof window !== 'undefined' &&
      typeof window.showSaveFilePicker === 'function'
    );
    this.dirAccessSupported = Boolean(
      typeof window !== 'undefined' &&
      typeof window.showDirectoryPicker === 'function'
    );
    this._keepaliveTimer = null;
    this._opfsReqId = 1;
    this._opfsPending = new Map();
    this._activeSinks = 0;
  }

  async init() {
    if ('serviceWorker' in navigator && window.isSecureContext) {
      navigator.serviceWorker.addEventListener('controllerchange', () => {
        this.swReady = Boolean(navigator.serviceWorker.controller);
      });
      try {
        const reg = await navigator.serviceWorker.register('/sw.js', { scope: '/' });
        await navigator.serviceWorker.ready;
        if (!navigator.serviceWorker.controller && reg.active) {
          await new Promise((resolve) => setTimeout(resolve, 150));
        }
        this.swReady = Boolean(navigator.serviceWorker.controller);
      } catch {
        this.swReady = false;
      }
    }

    if (this.opfsSupported && window.isSecureContext) {
      try {
        this._ensureOpfsWorker();
        await this._opfsCall({ type: 'CLEANUP_ALL' });
      } catch {
        this.opfsSupported = false;
      }
    } else {
      this.opfsSupported = false;
    }
  }

  getBestAvailableDescription() {
    if (typeof window !== 'undefined' && window.desktopApi?.openDiskSink) return 'tauri-disk';
    if (this.directoryHandle) return 'fs-dir';
    if (this.swReady) return 'sw-stream';
    if (this.opfsSupported) return 'opfs-worker';
    return 'memory-blob';
  }

  async pickSaveDirectory() {
    if (!this.dirAccessSupported) return null;
    const handle = await window.showDirectoryPicker({ mode: 'readwrite' });
    this.directoryHandle = handle;
    return handle;
  }

  clearSaveDirectory() {
    this.directoryHandle = null;
  }

  _ensureOpfsWorker() {
    if (this.opfsWorker) return this.opfsWorker;
    const worker = new Worker('/opfs-worker.js');
    worker.onmessage = (event) => {
      const msg = event.data;
      if (!msg || !msg.reqId) return;
      const pending = this._opfsPending.get(msg.reqId);
      if (!pending) return;
      this._opfsPending.delete(msg.reqId);
      if (msg.type === 'ERROR') {
        pending.reject(new Error(msg.error || 'OPFS error'));
      } else {
        pending.resolve(msg);
      }
    };
    worker.onerror = (err) => {
      for (const [, p] of this._opfsPending) {
        p.reject(err);
      }
      this._opfsPending.clear();
    };
    this.opfsWorker = worker;
    return worker;
  }

  _opfsCall(payload, transferables = []) {
    const worker = this._ensureOpfsWorker();
    const reqId = this._opfsReqId++;
    return new Promise((resolve, reject) => {
      this._opfsPending.set(reqId, { resolve, reject });
      worker.postMessage({ ...payload, reqId }, transferables);
    });
  }

  _startKeepalive() {
    this._activeSinks += 1;
    if (this._keepaliveTimer || !this.swReady) return;
    this._keepaliveTimer = setInterval(() => {
      fetch('/_sw-keepalive', { cache: 'no-store' }).catch(() => {});
    }, 18000);
  }

  _stopKeepalive() {
    this._activeSinks = Math.max(0, this._activeSinks - 1);
    if (this._activeSinks === 0 && this._keepaliveTimer) {
      clearInterval(this._keepaliveTimer);
      this._keepaliveTimer = null;
    }
  }

  async _getUniqueFileHandle(dirHandle, desiredName) {
    const clean = String(desiredName || 'download.bin').replace(/[<>:"/\\|?*\x00-\x1F]/g, '_');
    const dotIdx = clean.lastIndexOf('.');
    const base = dotIdx > 0 ? clean.slice(0, dotIdx) : clean;
    const ext = dotIdx > 0 ? clean.slice(dotIdx) : '';

    for (let attempt = 0; attempt < 100; attempt += 1) {
      const candidate = attempt === 0 ? clean : `${base} (${attempt})${ext}`;
      try {
        await dirHandle.getFileHandle(candidate, { create: false });
        // File exists, try next suffix
      } catch {
        return dirHandle.getFileHandle(candidate, { create: true });
      }
    }
    return dirHandle.getFileHandle(`${base}_${Date.now()}${ext}`, { create: true });
  }

  /**
   * Opens a streaming disk sink for an incoming file.
   * @param {object} meta - { id, name, size, mimeType }
   * @param {object} options - { hasUserGesture, preferSavePicker, onBackpressure, onCancelled }
   */
  async openSink(meta, options = {}) {
    const {
      hasUserGesture = false,
      preferSavePicker = false,
      onBackpressure = () => {},
      onCancelled = () => {}
    } = options;

    // 0. Tauri v2 Native Streaming Disk Sink (zero-RAM straight to Downloads/FileTransfer)
    if (typeof window !== 'undefined' && window.desktopApi?.openDiskSink) {
      try {
        const opened = await window.desktopApi.openDiskSink({
          fileId: meta.id,
          fileName: meta.name
        });
        if (opened && opened.filePath) {
          return {
            kind: 'tauri-disk',
            filePath: opened.filePath,
            write: async (buffer) => {
              const u8 = buffer instanceof Uint8Array
                ? buffer
                : new Uint8Array(buffer);
              await window.desktopApi.writeDiskChunk(meta.id, Array.from(u8));
            },
            close: async () => {
              const finalPath = await window.desktopApi.closeDiskSink(meta.id);
              return { autoSaved: true, filePath: finalPath || opened.filePath, sinkKind: 'tauri-disk' };
            },
            abort: async () => {
              await window.desktopApi.abortDiskSink(meta.id).catch(() => {});
            }
          };
        }
      } catch {
        // Fallback to browser streaming sinks if native disk open fails
      }
    }

    // 1. Pre-selected Save Folder (Desktop Chromium): zero prompt, zero RAM
    if (this.directoryHandle) {
      try {
        const fileHandle = await this._getUniqueFileHandle(this.directoryHandle, meta.name);
        const writable = await fileHandle.createWritable();
        return this._wrapWritableSink(writable, meta, 'fs-dir');
      } catch {
        this.directoryHandle = null;
      }
    }

    // 2. Single-file explicit Save Picker inside user gesture
    if (hasUserGesture && preferSavePicker && this.fsAccessSupported) {
      try {
        const cleanName = String(meta.name || 'download.bin').replace(/[<>:"/\\|?*\x00-\x1F]/g, '_');
        const fileHandle = await window.showSaveFilePicker({ suggestedName: cleanName });
        const writable = await fileHandle.createWritable();
        return this._wrapWritableSink(writable, meta, 'fs-picker');
      } catch (err) {
        if (err && err.name === 'AbortError') {
          throw new Error('USER_CANCELLED_PICKER');
        }
        // Fallback to Service Worker / OPFS if picker unavailable
      }
    }

    // 3. Service Worker Streaming Download (Android Chrome, Desktop Chrome/Firefox, Safari 16.4+)
    const controller = navigator.serviceWorker && navigator.serviceWorker.controller;
    if (controller) {
      const swSink = await this._tryOpenSwSink(controller, meta, onBackpressure, onCancelled);
      if (swSink) return swSink;
    }

    // 4. OPFS Disk-Backed Web Worker (Safari/iOS & universal fallback without gesture restriction)
    if (this.opfsSupported) {
      try {
        await this._opfsCall({ type: 'OPEN', fileId: meta.id });
        return this._wrapOpfsSink(meta);
      } catch {
        // Fall through to memory blob for small files
      }
    }

    // 5. Safe In-Memory Blob fallback (capped at 400 MB to prevent OOM crashes)
    if (meta.size > 400 * 1024 * 1024) {
      throw new Error('Large file (>400 MB) requires HTTPS / secure context for disk streaming.');
    }
    return this._wrapMemorySink(meta);
  }

  _wrapWritableSink(writable, meta, kind) {
    let closed = false;
    return {
      kind,
      autoSavedToDisk: true,
      async write(arrayBuffer) {
        if (closed) return;
        await writable.write(new Uint8Array(arrayBuffer));
      },
      async close() {
        if (closed) return null;
        closed = true;
        await writable.close();
        return { autoSaved: true, file: null };
      },
      async abort() {
        if (closed) return;
        closed = true;
        await writable.abort().catch(() => {});
      }
    };
  }

  async _tryOpenSwSink(controller, meta, onBackpressure, onCancelled) {
    const downloadId = `${meta.id}_${Date.now()}`;
    const channel = new MessageChannel();

    return new Promise((resolve) => {
      let settled = false;
      let fetchStarted = false;
      let closed = false;
      let startTimer = null;

      const finish = (sink) => {
        if (settled) return;
        settled = true;
        clearTimeout(startTimer);
        resolve(sink);
      };

      channel.port1.onmessage = (event) => {
        const msg = event.data;
        if (!msg) return;

        if (msg.type === 'REGISTERED') {
          const url = `/_stream-download/${encodeURIComponent(downloadId)}`;
          const anchor = document.createElement('a');
          anchor.href = url;
          anchor.download = meta.name;
          anchor.style.display = 'none';
          document.body.appendChild(anchor);
          anchor.click();
          setTimeout(() => anchor.remove(), 1000);

          // Wait briefly to confirm browser actually initiated the SW download fetch
          startTimer = setTimeout(() => {
            if (!fetchStarted) {
              channel.port1.postMessage({ type: 'ABORT', reason: 'SW fetch timeout' });
              finish(null);
            }
          }, 1800);
        } else if (msg.type === 'SW_FETCH_STARTED') {
          fetchStarted = true;
          this._startKeepalive();
          const self = this;
          finish({
            kind: 'sw-stream',
            autoSavedToDisk: true,
            async write(arrayBuffer) {
              if (closed) return;
              // Zero-copy transfer ownership directly to Service Worker MessagePort
              channel.port1.postMessage({ type: 'CHUNK', buffer: arrayBuffer }, [arrayBuffer]);
            },
            async close() {
              if (closed) return null;
              closed = true;
              channel.port1.postMessage({ type: 'END' });
              self._stopKeepalive();
              return { autoSaved: true, file: null };
            },
            async abort(reason) {
              if (closed) return;
              closed = true;
              channel.port1.postMessage({ type: 'ABORT', reason });
              self._stopKeepalive();
            }
          });
        } else if (msg.type === 'SW_BACKPRESSURE') {
          onBackpressure(Boolean(msg.pause));
        } else if (msg.type === 'SW_CANCELLED') {
          onCancelled();
        }
      };

      controller.postMessage(
        {
          type: 'REGISTER_DOWNLOAD',
          downloadId,
          filename: meta.name,
          size: meta.size,
          mimeType: meta.mimeType || 'application/octet-stream'
        },
        [channel.port2]
      );
    });
  }

  _wrapOpfsSink(meta) {
    const self = this;
    let closed = false;
    let opfsName = null;
    const inFlight = new Set();

    return {
      kind: 'opfs-worker',
      autoSavedToDisk: false,
      async write(arrayBuffer) {
        if (closed) return;
        if (inFlight.size >= 32) {
          await Promise.race(inFlight);
        }
        const p = self._opfsCall({ type: 'WRITE', fileId: meta.id, buffer: arrayBuffer }, [arrayBuffer])
          .finally(() => {
            inFlight.delete(p);
          });
        inFlight.add(p);
      },
      async close() {
        if (closed) return null;
        closed = true;
        if (inFlight.size > 0) {
          await Promise.all(inFlight);
        }
        const res = await self._opfsCall({ type: 'CLOSE', fileId: meta.id });
        opfsName = res.opfsName;
        return {
          autoSaved: false,
          file: res.file,
          cleanup: () => self._opfsCall({ type: 'REMOVE', fileId: meta.id, opfsName }).catch(() => {})
        };
      },
      async abort() {
        if (closed) return;
        closed = true;
        await Promise.allSettled(inFlight);
        await self._opfsCall({ type: 'ABORT', fileId: meta.id, opfsName }).catch(() => {});
      }
    };
  }

  _wrapMemorySink(meta) {
    const chunks = [];
    let closed = false;
    return {
      kind: 'memory-blob',
      autoSavedToDisk: false,
      async write(arrayBuffer) {
        if (closed) return;
        chunks.push(new Uint8Array(arrayBuffer));
      },
      async close() {
        if (closed) return null;
        closed = true;
        const blob = new Blob(chunks, { type: meta.mimeType || 'application/octet-stream' });
        chunks.length = 0;
        const file = new File([blob], meta.name, { type: blob.type });
        return { autoSaved: false, file, cleanup: () => {} };
      },
      async abort() {
        closed = true;
        chunks.length = 0;
      }
    };
  }
}

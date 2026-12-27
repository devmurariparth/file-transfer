/* Dedicated Web Worker for high-speed OPFS disk writes (Safari/iOS & universal fallback) */
'use strict';

const handles = new Map();
const WRITE_COALESCE_BYTES = 1024 * 1024; // Coalesce small chunks into 1 MB disk writes

function flushEntryBuffer(entry) {
  if (!entry || entry.bufPos === 0) return Promise.resolve();
  const payload = entry.buf.subarray(0, entry.bufPos);
  entry.bufPos = 0;
  if (entry.syncHandle) {
    const written = entry.syncHandle.write(payload, { at: entry.offset });
    entry.offset += written;
    return Promise.resolve();
  }
  if (entry.writable) {
    const copy = payload.slice();
    entry.offset += copy.byteLength;
    return entry.writable.write(copy);
  }
  return Promise.resolve();
}

async function getRoot() {
  if (!self.navigator || !self.navigator.storage || !self.navigator.storage.getDirectory) {
    throw new Error('OPFS not supported in this browser');
  }
  return self.navigator.storage.getDirectory();
}

self.onmessage = async (event) => {
  const msg = event.data;
  if (!msg || typeof msg !== 'object') return;

  try {
    if (msg.type === 'CLEANUP_ALL') {
      const root = await getRoot();
      for await (const [name] of root.entries()) {
        if (name.startsWith('ft_tmp_')) {
          await root.removeEntry(name).catch(() => {});
        }
      }
      self.postMessage({ type: 'CLEANUP_DONE', reqId: msg.reqId });
      return;
    }

    if (msg.type === 'OPEN') {
      const root = await getRoot();
      const opfsName = `ft_tmp_${msg.fileId}`;
      const fileHandle = await root.getFileHandle(opfsName, { create: true });

      let syncHandle = null;
      let writable = null;
      if (typeof fileHandle.createSyncAccessHandle === 'function') {
        syncHandle = await fileHandle.createSyncAccessHandle();
        syncHandle.truncate(0);
      } else if (typeof fileHandle.createWritable === 'function') {
        writable = await fileHandle.createWritable();
      } else {
        throw new Error('No disk write handle available in OPFS worker');
      }

      handles.set(msg.fileId, {
        root,
        opfsName,
        fileHandle,
        syncHandle,
        writable,
        offset: 0,
        buf: new Uint8Array(WRITE_COALESCE_BYTES),
        bufPos: 0
      });

      self.postMessage({ type: 'OPENED', fileId: msg.fileId, reqId: msg.reqId });
      return;
    }

    if (msg.type === 'WRITE') {
      const entry = handles.get(msg.fileId);
      if (!entry) throw new Error('OPFS handle missing for ' + msg.fileId);
      const data = new Uint8Array(msg.buffer);
      if (data.byteLength >= WRITE_COALESCE_BYTES) {
        await flushEntryBuffer(entry);
        if (entry.syncHandle) {
          const written = entry.syncHandle.write(data, { at: entry.offset });
          entry.offset += written;
        } else if (entry.writable) {
          await entry.writable.write(data);
          entry.offset += data.byteLength;
        }
      } else {
        if (entry.bufPos + data.byteLength > WRITE_COALESCE_BYTES) {
          await flushEntryBuffer(entry);
        }
        entry.buf.set(data, entry.bufPos);
        entry.bufPos += data.byteLength;
      }
      self.postMessage({
        type: 'WRITTEN',
        fileId: msg.fileId,
        bytes: data.byteLength,
        offset: entry.offset + entry.bufPos,
        reqId: msg.reqId
      });
      return;
    }

    if (msg.type === 'CLOSE') {
      const entry = handles.get(msg.fileId);
      if (!entry) {
        self.postMessage({ type: 'CLOSED', fileId: msg.fileId, reqId: msg.reqId, file: null });
        return;
      }
      await flushEntryBuffer(entry);
      if (entry.syncHandle) {
        entry.syncHandle.flush();
        entry.syncHandle.close();
      } else if (entry.writable) {
        await entry.writable.close();
      }
      const file = await entry.fileHandle.getFile();
      self.postMessage({ type: 'CLOSED', fileId: msg.fileId, reqId: msg.reqId, file, opfsName: entry.opfsName });
      return;
    }

    if (msg.type === 'ABORT' || msg.type === 'REMOVE') {
      const entry = handles.get(msg.fileId);
      if (entry) {
        try {
          if (entry.syncHandle) entry.syncHandle.close();
          if (entry.writable) await entry.writable.abort();
        } catch {
          // ignore
        }
        await entry.root.removeEntry(entry.opfsName).catch(() => {});
        handles.delete(msg.fileId);
      } else if (msg.opfsName) {
        const root = await getRoot();
        await root.removeEntry(msg.opfsName).catch(() => {});
      }
      self.postMessage({ type: 'REMOVED', fileId: msg.fileId, reqId: msg.reqId });
    }
  } catch (err) {
    self.postMessage({
      type: 'ERROR',
      fileId: msg.fileId,
      reqId: msg.reqId,
      error: err && err.message ? err.message : String(err)
    });
  }
};

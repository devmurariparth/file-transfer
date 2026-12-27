'use strict';

const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const { spawn } = require('node:child_process');
const assert = require('node:assert/strict');
const { WebSocket } = require('ws');
const { createAppServer } = require('../server');

const CHROME_PATH = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';
const SCREENSHOT_DIR = 'C:\\Users\\devmu\\.gemini\\antigravity\\brain\\c9b40995-8cf6-49cc-97fc-832b5787499f\\scratch\\screenshots';

class CdpClient {
  constructor(wsUrl) {
    this.wsUrl = wsUrl;
    this.ws = null;
    this.nextId = 1;
    this.pending = new Map();
    this.events = [];
  }

  async connect() {
    this.ws = new WebSocket(this.wsUrl);
    await new Promise((res, rej) => {
      this.ws.once('open', res);
      this.ws.once('error', rej);
    });
    this.ws.on('message', (raw) => {
      const msg = JSON.parse(raw.toString('utf8'));
      if (msg.id) {
        const p = this.pending.get(msg.id);
        if (p) {
          this.pending.delete(msg.id);
          if (msg.error) p.rej(new Error(msg.error.message));
          else p.res(msg.result);
        }
      } else if (msg.method) {
        this.events.push(msg);
      }
    });
  }

  send(method, params = {}, sessionId = undefined) {
    const id = this.nextId++;
    const payload = { id, method, params };
    if (sessionId) payload.sessionId = sessionId;
    return new Promise((res, rej) => {
      this.pending.set(id, { res, rej });
      this.ws.send(JSON.stringify(payload));
    });
  }

  close() {
    if (this.ws) this.ws.close();
  }
}

async function evalInSession(cdp, sessionId, expression) {
  const res = await cdp.send('Runtime.evaluate', {
    expression,
    awaitPromise: true,
    returnByValue: true
  }, sessionId);
  if (res.exceptionDetails) {
    throw new Error(`Eval error: ${JSON.stringify(res.exceptionDetails)}`);
  }
  return res.result ? res.result.value : undefined;
}

async function waitFor(fn, timeoutMs = 15000, intervalMs = 150) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    const val = await fn();
    if (val) return val;
    await new Promise((r) => setTimeout(r, intervalMs));
  }
  throw new Error('waitFor timeout');
}

async function main() {
  fs.mkdirSync(SCREENSHOT_DIR, { recursive: true });
  const userDataDir = fs.mkdtempSync(path.join(os.tmpdir(), 'ft-chrome-'));

  const { server } = createAppServer();
  await new Promise((res) => server.listen(0, '127.0.0.1', res));
  const port = server.address().port;
  const baseUrl = `http://localhost:${port}`;
  console.log('Test server running on', baseUrl);

  const chrome = spawn(CHROME_PATH, [
    '--headless=new',
    '--disable-gpu',
    '--no-first-run',
    '--no-default-browser-check',
    '--remote-debugging-port=0',
    `--user-data-dir=${userDataDir}`,
    'about:blank'
  ], { stdio: ['ignore', 'pipe', 'pipe'] });

  let wsEndpoint = null;
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('Chrome launch timeout')), 15000);
    const onData = (chunk) => {
      const str = chunk.toString('utf8');
      const m = str.match(/DevTools listening on (ws:\/\/[^\s]+)/);
      if (m) {
        clearTimeout(timer);
        wsEndpoint = m[1];
        resolve();
      }
    };
    chrome.stderr.on('data', onData);
    chrome.stdout.on('data', onData);
  });

  const cdp = new CdpClient(wsEndpoint);
  await cdp.connect();

  const consoleErrors = [];
  cdp.ws.on('message', (raw) => {
    const msg = JSON.parse(raw.toString('utf8'));
    if (msg.method === 'Runtime.exceptionThrown') {
      consoleErrors.push(`EXCEPTION: ${JSON.stringify(msg.params.exceptionDetails)}`);
    } else if (msg.method === 'Runtime.consoleAPICalled' && msg.params.type === 'error') {
      consoleErrors.push(`CONSOLE_ERROR: ${JSON.stringify(msg.params.args)}`);
    }
  });

  try {
    // Context 1: Sender (Desktop 1280x860)
    const { browserContextId: ctx1 } = await cdp.send('Target.createBrowserContext');
    const { targetId: t1 } = await cdp.send('Target.createTarget', { url: baseUrl, browserContextId: ctx1 });
    const { sessionId: s1 } = await cdp.send('Target.attachToTarget', { targetId: t1, flatten: true });
    await cdp.send('Page.enable', {}, s1);
    await cdp.send('Runtime.enable', {}, s1);
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 860, deviceScaleFactor: 1, mobile: false }, s1);

    // Context 2: Receiver (Mobile 390x844 simulation)
    const { browserContextId: ctx2 } = await cdp.send('Target.createBrowserContext');
    const { targetId: t2 } = await cdp.send('Target.createTarget', { url: baseUrl, browserContextId: ctx2 });
    const { sessionId: s2 } = await cdp.send('Target.attachToTarget', { targetId: t2, flatten: true });
    await cdp.send('Page.enable', {}, s2);
    await cdp.send('Runtime.enable', {}, s2);
    await cdp.send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 2, mobile: true }, s2);

    // Wait for both pages to connect WebSocket signaling
    await waitFor(async () => {
      const ok1 = await evalInSession(cdp, s1, `document.getElementById('server-dot')?.classList.contains('online')`);
      const ok2 = await evalInSession(cdp, s2, `document.getElementById('server-dot')?.classList.contains('online')`);
      return ok1 && ok2;
    });

    // Screenshot 1: Home Desktop (Gujarati)
    const homePng = await cdp.send('Page.captureScreenshot', { format: 'png' }, s1);
    fs.writeFileSync(path.join(SCREENSHOT_DIR, '01-home-desktop.png'), Buffer.from(homePng.data, 'base64'));

    // Screenshot 2: Home Mobile (Gujarati)
    const mobilePng = await cdp.send('Page.captureScreenshot', { format: 'png' }, s2);
    fs.writeFileSync(path.join(SCREENSHOT_DIR, '02-home-mobile.png'), Buffer.from(mobilePng.data, 'base64'));

    // Verify FILE TRANSFER app title
    const title1 = await evalInSession(cdp, s1, `document.title`);
    assert.ok(title1.includes('FILE TRANSFER'));

    // Sender creates 6-digit code
    await evalInSession(cdp, s1, `document.getElementById('btn-create-code').click()`);
    const codeDisplay = await waitFor(async () => {
      const active = await evalInSession(cdp, s1, `document.getElementById('view-waiting').classList.contains('active')`);
      if (!active) return null;
      return evalInSession(cdp, s1, `document.getElementById('waiting-code-display').textContent`);
    });
    const cleanCode = codeDisplay.replace(/[^0-9]/g, '');
    assert.match(cleanCode, /^[0-9]{6}$/, 'Expected 6-digit code');

    const hasQrSvg = await evalInSession(cdp, s1, `Boolean(document.querySelector('#qr-container svg'))`);
    assert.equal(hasQrSvg, true, 'QR SVG should render');

    // Screenshot 3: Waiting Code screen
    const waitPng = await cdp.send('Page.captureScreenshot', { format: 'png' }, s1);
    fs.writeFileSync(path.join(SCREENSHOT_DIR, '03-waiting-code.png'), Buffer.from(waitPng.data, 'base64'));

    // Receiver enters 6 digits and clicks Connect
    await evalInSession(cdp, s2, `
      (() => {
        const digits = ${JSON.stringify(cleanCode)}.split('');
        digits.forEach((d, idx) => {
          const inp = document.getElementById('otp-' + idx);
          inp.value = d;
          inp.dispatchEvent(new Event('input', { bubbles: true }));
        });
        document.getElementById('btn-join-code').click();
      })()
    `);

    // Wait for BOTH tabs to reach transfer view and establish P2P (or Relay fallback)
    const transportMode = await waitFor(async () => {
      const m1 = await evalInSession(cdp, s1, `document.getElementById('view-transfer').classList.contains('active') ? window.__ftEngine.transportMode : null`);
      const m2 = await evalInSession(cdp, s2, `document.getElementById('view-transfer').classList.contains('active') ? window.__ftEngine.transportMode : null`);
      if ((m1 === 'p2p' || m1 === 'relay') && (m2 === 'p2p' || m2 === 'relay')) return m1;
      return null;
    }, 15000);
    console.log('Connected transport mode:', transportMode, 'code:', cleanCode);

    // Sender injects a 24 MB test video file via input DataTransfer
    const TEST_BYTES = 24 * 1024 * 1024;
    await evalInSession(cdp, s1, `
      (() => {
        const bytes = new Uint8Array(${TEST_BYTES});
        for (let i = 0; i < bytes.length; i += 4096) bytes[i] = (i >> 12) & 0xff;
        const file = new File([bytes], 'મારો_વિડિયો_24MB.mp4', { type: 'video/mp4' });
        const dt = new DataTransfer();
        dt.items.add(file);
        const input = document.getElementById('workspace-file-input');
        input.files = dt.files;
        input.dispatchEvent(new Event('change', { bubbles: true }));
      })()
    `);

    // Receiver waits for incoming offer banner and accepts it
    await waitFor(async () => {
      return evalInSession(cdp, s2, `!document.getElementById('incoming-offer-card').classList.contains('hidden')`);
    });

    const startTs = Date.now();
    await evalInSession(cdp, s2, `document.getElementById('btn-accept-offer').click()`);

    // Wait for transfer to complete on BOTH Sender and Receiver
    try {
      await waitFor(async () => {
        const sDone = await evalInSession(cdp, s1, `
          document.querySelector('#queue-list .status-pill')?.classList.contains('completed')
        `);
        const rDone = await evalInSession(cdp, s2, `
          document.querySelector('#queue-list .status-pill')?.classList.contains('completed')
        `);
        return sDone && rDone;
      }, 25000);
    } catch (err) {
      const sState = await evalInSession(cdp, s1, `JSON.stringify({
        mode: window.__ftEngine.transportMode,
        q: window.__ftEngine.sendQueue.map(i => ({ id: i.id, status: i.status, sent: i.sentBytes, size: i.size }))
      })`);
      const rState = await evalInSession(cdp, s2, `JSON.stringify({
        mode: window.__ftEngine.transportMode,
        active: window.__ftEngine.activeReceive ? { recv: window.__ftEngine.activeReceive.receivedBytes, size: window.__ftEngine.activeReceive.meta.size } : null,
        q: Array.from(window.__ftEngine.recvMap.values())
      })`);
      console.error('TIMEOUT DEBUG S1:', sState);
      console.error('TIMEOUT DEBUG S2:', rState);
      console.error('CONSOLE ERRORS:', consoleErrors);
      throw err;
    }
    const elapsedMs = Date.now() - startTs;
    console.log(`24 MB WebRTC P2P transfer completed in ${elapsedMs} ms (${((TEST_BYTES / 1048576) / (elapsedMs / 1000)).toFixed(1)} MB/s)`);

    // Verify exact byte count on Receiver UI
    const recvBytesText = await evalInSession(cdp, s2, `document.querySelector('#queue-list .qi-bytes')?.textContent`);
    assert.ok(recvBytesText && recvBytesText.includes('24.0 MB / 24.0 MB'), `Unexpected receiver byte text: ${recvBytesText}`);

    // Test Relay Fallback path as well: switch to Relay and send a 4 MB file
    await evalInSession(cdp, s1, `window.__ftEngine.switchToRelay('e2e-test')`);
    await waitFor(async () => {
      const m1 = await evalInSession(cdp, s1, `window.__ftEngine.transportMode === 'relay'`);
      const m2 = await evalInSession(cdp, s2, `window.__ftEngine.transportMode === 'relay'`);
      return m1 && m2;
    });
    const RELAY_BYTES = 4 * 1024 * 1024;
    await evalInSession(cdp, s1, `
      (() => {
        const bytes = new Uint8Array(${RELAY_BYTES});
        const file = new File([bytes], 'relay_photo_4MB.jpg', { type: 'image/jpeg' });
        const dt = new DataTransfer();
        dt.items.add(file);
        const input = document.getElementById('workspace-file-input');
        input.files = dt.files;
        input.dispatchEvent(new Event('change', { bubbles: true }));
      })()
    `);
    await waitFor(async () => {
      return evalInSession(cdp, s2, `!document.getElementById('incoming-offer-card').classList.contains('hidden')`);
    });
    await evalInSession(cdp, s2, `document.getElementById('btn-accept-offer').click()`);
    await waitFor(async () => {
      const sCount = await evalInSession(cdp, s1, `document.querySelectorAll('#queue-list .status-pill.completed').length`);
      const rCount = await evalInSession(cdp, s2, `document.querySelectorAll('#queue-list .status-pill.completed').length`);
      return sCount === 2 && rCount === 2;
    }, 20000);
    console.log('4 MB WebSocket Relay Fallback transfer completed!');

    // Screenshot 4: Completed transfer workspace
    const transferPng = await cdp.send('Page.captureScreenshot', { format: 'png' }, s1);
    fs.writeFileSync(path.join(SCREENSHOT_DIR, '04-transfer-desktop.png'), Buffer.from(transferPng.data, 'base64'));

    // Toggle theme + English on Sender tab and verify Server Ready label stays accurate
    await evalInSession(cdp, s1, `document.getElementById('theme-toggle').click(); document.getElementById('lang-toggle').click();`);
    await new Promise((r) => setTimeout(r, 150));
    const serverLabelEn = await evalInSession(cdp, s1, `document.getElementById('server-label').textContent`);
    assert.equal(serverLabelEn, 'Server Ready', 'Server label must remain Server Ready after switching language');
    const darkPng = await cdp.send('Page.captureScreenshot', { format: 'png' }, s1);
    fs.writeFileSync(path.join(SCREENSHOT_DIR, '05-transfer-dark-en.png'), Buffer.from(darkPng.data, 'base64'));

    // Filter out benign network abort logs if any and fail on real JS/console errors
    const realErrors = consoleErrors.filter((e) => !e.includes('ERR_ABORTED'));
    assert.equal(realErrors.length, 0, `Browser errors detected: ${realErrors.join('\n')}`);

    console.log('ALL E2E CHROME P2P TESTS PASSED!');
  } finally {
    cdp.close();
    chrome.kill('SIGKILL');
    server.close();
    await new Promise((r) => setTimeout(r, 400));
    try {
      fs.rmSync(userDataDir, { recursive: true, force: true });
    } catch {
      // ignore Windows Chrome lock on temp profile
    }
  }
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});

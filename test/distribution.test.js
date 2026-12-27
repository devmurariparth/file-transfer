'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { pathToFileURL } = require('node:url');
const { createAppServer } = require('../server');

const downloadModUrl = pathToFileURL(path.join(__dirname, '..', 'public', 'js', 'download.js')).href;

test('OS auto-detection handles Android, Windows, iPhone, iPadOS, macOS, and Linux', async () => {
  const { detectClientOs } = await import(downloadModUrl);

  assert.equal(detectClientOs('Mozilla/5.0 (Linux; Android 14; Pixel 8)').id, 'android');
  assert.equal(detectClientOs('Mozilla/5.0 (Windows NT 10.0; Win64; x64)').id, 'windows');
  assert.equal(detectClientOs('Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)').id, 'ios');
  assert.equal(detectClientOs('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)', 'MacIntel', 5).id, 'ios');
  assert.equal(detectClientOs('Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)', 'MacIntel', 0).id, 'macos');
  assert.equal(detectClientOs('Mozilla/5.0 (X11; Linux x86_64)', 'Linux x86_64', 0).id, 'linux');
});

test('GitHub Releases parser extracts tag, .apk, .exe, and rejects unsafe URLs', async () => {
  const { extractReleaseAssets, isValidGithubRepo, fetchLatestRelease } = await import(downloadModUrl);

  assert.equal(isValidGithubRepo('owner/repo'), false);
  assert.equal(isValidGithubRepo(''), false);
  assert.equal(isValidGithubRepo('acme/file-transfer'), true);
  assert.equal(isValidGithubRepo('bad repo/name'), false);

  const parsed = extractReleaseAssets({
    tag_name: 'v1.2.3',
    html_url: 'https://github.com/acme/ft/releases/tag/v1.2.3',
    assets: [
      { name: 'FILE-TRANSFER-Android.apk', browser_download_url: 'https://github.com/acme/ft/releases/download/v1.2.3/FILE-TRANSFER-Android.apk', size: 41 * 1024 * 1024 },
      { name: 'FILE-TRANSFER-Windows-Setup.exe', browser_download_url: 'https://github.com/acme/ft/releases/download/v1.2.3/FILE-TRANSFER-Windows-Setup.exe', size: 8 * 1024 * 1024 },
      { name: 'evil.apk', browser_download_url: 'javascript:alert(1)', size: 100 }
    ]
  });
  assert.equal(parsed.tagName, 'v1.2.3');
  assert.equal(parsed.apk.name, 'FILE-TRANSFER-Android.apk');
  assert.equal(parsed.apk.sizeLabel, '41.0 MB');
  assert.equal(parsed.exe.name, 'FILE-TRANSFER-Windows-Setup.exe');
  assert.equal(parsed.exe.sizeLabel, '8.0 MB');

  // Verify sessionStorage caching prevents duplicate network calls
  let calls = 0;
  const mem = new Map();
  const mockStorage = {
    getItem: (k) => (mem.has(k) ? mem.get(k) : null),
    setItem: (k, v) => { mem.set(k, v); }
  };
  const mockFetch = async () => {
    calls += 1;
    return {
      ok: true,
      json: async () => ({
        tag_name: 'v2.0.0',
        html_url: 'https://github.com/acme/ft/releases/tag/v2.0.0',
        assets: []
      })
    };
  };
  const r1 = await fetchLatestRelease('acme/ft', { storage: mockStorage, fetchFn: mockFetch });
  const r2 = await fetchLatestRelease('acme/ft', { storage: mockStorage, fetchFn: mockFetch });
  assert.equal(calls, 1);
  assert.equal(r1.tagName, 'v2.0.0');
  assert.equal(r2.tagName, 'v2.0.0');
});

test('Express serves /download, /api/config, Apple touch icon, and Cloudflare routing files', async () => {
  const prevRepo = process.env.GITHUB_REPO;
  process.env.GITHUB_REPO = 'demo-user/file-transfer';
  const ctx = createAppServer();
  await new Promise((res) => ctx.server.listen(0, '127.0.0.1', res));
  const baseUrl = `http://127.0.0.1:${ctx.server.address().port}`;

  try {
    const cfgRes = await fetch(`${baseUrl}/api/config`);
    assert.equal(cfgRes.status, 200);
    const cfg = await cfgRes.json();
    assert.equal(cfg.githubRepo, 'demo-user/file-transfer');
    assert.equal(cfg.releasesUrl, 'https://github.com/demo-user/file-transfer/releases');

    const dlRes = await fetch(`${baseUrl}/download`);
    assert.equal(dlRes.status, 200);
    const dlHtml = await dlRes.text();
    assert.ok(dlHtml.includes('Install on iPhone / iPad'));
    assert.ok(dlHtml.includes('apple-mobile-web-app-capable'));
    assert.ok(dlHtml.includes('viewport-fit=cover'));

    const iconRes = await fetch(`${baseUrl}/apple-touch-icon.png`);
    assert.equal(iconRes.status, 200);

    const homeRes = await fetch(`${baseUrl}/`);
    const homeHtml = await homeRes.text();
    assert.ok(homeHtml.includes('href="/download"'));
    assert.ok(homeHtml.includes('Get App'));
    assert.ok(homeHtml.includes('apple-touch-icon.png'));
  } finally {
    if (prevRepo === undefined) delete process.env.GITHUB_REPO;
    else process.env.GITHUB_REPO = prevRepo;
    ctx.server.close();
  }
});

test('Tauri v2 config, GitHub Actions workflow, and Cloudflare Pages _redirects are valid', () => {
  const root = path.join(__dirname, '..');

  const tauriConf = JSON.parse(fs.readFileSync(path.join(root, 'src-tauri', 'tauri.conf.json'), 'utf8'));
  assert.equal(tauriConf.productName, 'FILE TRANSFER');
  assert.ok(tauriConf.bundle.targets.includes('nsis'));
  assert.ok(tauriConf.app.windows.some((w) => w.label === 'bubble-overlay' && w.transparent === true && w.alwaysOnTop === true));

  const redirects = fs.readFileSync(path.join(root, 'public', '_redirects'), 'utf8');
  assert.ok(redirects.includes('/download /download/index.html 200'));
  assert.ok(redirects.includes('/* /index.html 200'));

  const workflow = fs.readFileSync(path.join(root, '.github', 'workflows', 'release.yml'), 'utf8');
  assert.ok(workflow.includes('contents: write'));
  assert.ok(workflow.includes('GRADLE_OPTS'));
  assert.ok(workflow.includes('ANDROID_KEYSTORE_BASE64'));
  assert.ok(workflow.includes('assembleDebug'));
  assert.ok(workflow.includes('windows-latest'));
  assert.ok(workflow.includes('softprops/action-gh-release'));
});

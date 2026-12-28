'use strict';

const fs = require('node:fs');
const path = require('node:path');

const ROOT_DIR = path.resolve(__dirname, '..');
const PUBLIC_DIR = path.join(ROOT_DIR, 'public');
const DIST_DIR = path.join(ROOT_DIR, 'dist');

function readDotEnv(envPath) {
  const vars = {};
  if (!fs.existsSync(envPath)) return vars;
  const lines = fs.readFileSync(envPath, 'utf8').split(/\r?\n/);
  for (const raw of lines) {
    const line = raw.trim();
    if (!line || line.startsWith('#')) continue;
    const eq = line.indexOf('=');
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    let val = line.slice(eq + 1).trim();
    if ((val.startsWith('"') && val.endsWith('"')) || (val.startsWith("'") && val.endsWith("'"))) {
      val = val.slice(1, -1);
    }
    vars[key] = val;
  }
  return vars;
}

function copyDirRecursive(src, dst) {
  fs.mkdirSync(dst, { recursive: true });
  for (const entry of fs.readdirSync(src, { withFileTypes: true })) {
    const srcPath = path.join(src, entry.name);
    const dstPath = path.join(dst, entry.name);
    if (entry.isDirectory()) {
      copyDirRecursive(srcPath, dstPath);
    } else {
      fs.copyFileSync(srcPath, dstPath);
    }
  }
}

function sanitizeRepo(raw) {
  const trimmed = String(raw || '').trim();
  if (!trimmed || trimmed === 'owner/repo') return '';
  return /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(trimmed) ? trimmed : '';
}

function sanitizeSignalingUrl(raw) {
  const fallback = 'https://file-transfer-webrtc.devmurariparth410.workers.dev';
  const trimmed = String(raw || '').trim().replace(/\/+$/, '');
  if (!trimmed) return fallback;
  if (/localhost|127\.0\.0\.1/i.test(trimmed)) return fallback;
  if (!/^https?:\/\/[A-Za-z0-9.-]+(?::\d+)?(?:\/.*)?$/.test(trimmed) && !/^wss?:\/\/[A-Za-z0-9.-]+(?::\d+)?(?:\/.*)?$/.test(trimmed)) {
    return fallback;
  }
  return trimmed.replace(/^wss:\/\//i, 'https://').replace(/^ws:\/\//i, 'http://');
}

function build() {
  const dotEnv = readDotEnv(path.join(ROOT_DIR, '.env'));
  const githubRepo = sanitizeRepo(
    process.env.GITHUB_REPO ||
    process.env.VITE_GITHUB_REPO ||
    dotEnv.GITHUB_REPO ||
    dotEnv.VITE_GITHUB_REPO ||
    'devmurariparth/file-transfer'
  );
  const signalingUrl = sanitizeSignalingUrl(
    process.env.SIGNALING_URL ||
    process.env.VITE_SIGNALING_URL ||
    dotEnv.SIGNALING_URL ||
    dotEnv.VITE_SIGNALING_URL ||
    ''
  );

  fs.rmSync(DIST_DIR, { recursive: true, force: true });
  copyDirRecursive(PUBLIC_DIR, DIST_DIR);

  // Bundle qrcode-generator for static hosts (Cloudflare Pages & Tauri)
  const vendorDir = path.join(DIST_DIR, 'vendor');
  fs.mkdirSync(vendorDir, { recursive: true });
  const qrSrc = require.resolve('qrcode-generator');
  fs.copyFileSync(qrSrc, path.join(vendorDir, 'qrcode.js'));

  // Generate dist/js/config.js directly from public/js/config.js (single source of truth for Tauri bridge)
  const srcConfig = fs.readFileSync(path.join(PUBLIC_DIR, 'js', 'config.js'), 'utf8');
  const configJs = srcConfig
    .replace(/const defaultRepo = '[^']*';/, `const defaultRepo = ${JSON.stringify(githubRepo)};`)
    .replace(/const defaultSignalingUrl = '[^']*';/, `const defaultSignalingUrl = ${JSON.stringify(signalingUrl)};`);
  fs.mkdirSync(path.join(DIST_DIR, 'js'), { recursive: true });
  fs.writeFileSync(path.join(DIST_DIR, 'js', 'config.js'), configJs, 'utf8');

  console.log(`Built dist/ cleanly (githubRepo=${githubRepo || '<unset>'}, signalingUrl=${signalingUrl})`);
}

build();

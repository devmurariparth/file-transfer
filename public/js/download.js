/* Smart OS Auto-Detection + Dynamic GitHub Releases Loader for /download */
'use strict';

const RELEASE_CACHE_TTL_MS = 10 * 60 * 1000;
const REPO_RE = /^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/;

export function isValidGithubRepo(repo) {
  if (typeof repo !== 'string') return false;
  const trimmed = repo.trim();
  return Boolean(trimmed && trimmed !== 'owner/repo' && REPO_RE.test(trimmed));
}

export function isSafeDownloadUrl(url) {
  if (typeof url !== 'string') return false;
  return url.startsWith('https://') || url.startsWith('/') || url.startsWith('http://localhost') || url.startsWith('http://127.0.0.1');
}

export function formatBytes(bytes) {
  const n = Number(bytes) || 0;
  if (n <= 0) return '';
  const units = ['B', 'KB', 'MB', 'GB'];
  let idx = 0;
  let val = n;
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024;
    idx += 1;
  }
  return idx === 0 ? `${Math.round(val)} B` : `${val.toFixed(1)} ${units[idx]}`;
}

export function detectClientOs(userAgent = '', platform = '', maxTouchPoints = 0) {
  const ua = String(userAgent || '');
  const plat = String(platform || '');

  // iPadOS 13+ reports Macintosh / MacIntel with touch points > 1
  if (/iPhone|iPad|iPod/i.test(ua) || (plat === 'MacIntel' && Number(maxTouchPoints) > 1)) {
    return { id: 'ios', label: 'iOS / iPadOS' };
  }
  if (/Android/i.test(ua)) {
    return { id: 'android', label: 'Android' };
  }
  if (/Windows|Win32|Win64|WOW64/i.test(ua) || /Win/i.test(plat)) {
    return { id: 'windows', label: 'Windows' };
  }
  if (/Macintosh|Mac OS X/i.test(ua) || /Mac/i.test(plat)) {
    return { id: 'macos', label: 'macOS' };
  }
  if (/Linux|CrOS/i.test(ua)) {
    return { id: 'linux', label: 'Linux' };
  }
  return { id: 'other', label: 'Web Browser' };
}

export function extractReleaseAssets(releaseJson) {
  if (!releaseJson || typeof releaseJson !== 'object') {
    return { tagName: '', releasesPageUrl: '', apk: null, exe: null };
  }
  const assets = Array.isArray(releaseJson.assets) ? releaseJson.assets : [];
  let apk = null;
  let exe = null;

  for (const asset of assets) {
    if (!asset || typeof asset.name !== 'string') continue;
    const lower = asset.name.toLowerCase();
    const url = isSafeDownloadUrl(asset.browser_download_url) ? asset.browser_download_url : '';
    if (!url) continue;
    const entry = {
      name: asset.name,
      url,
      size: Number(asset.size) || 0,
      sizeLabel: formatBytes(asset.size)
    };
    if (!apk && lower.endsWith('.apk')) apk = entry;
    if (!exe && lower.endsWith('.exe')) exe = entry;
  }

  return {
    tagName: typeof releaseJson.tag_name === 'string' ? releaseJson.tag_name : '',
    releasesPageUrl: isSafeDownloadUrl(releaseJson.html_url) ? releaseJson.html_url : '',
    apk,
    exe
  };
}

export async function fetchLatestRelease(repo, options = {}) {
  if (!isValidGithubRepo(repo)) return null;
  const storage = options.storage !== undefined ? options.storage : (typeof sessionStorage !== 'undefined' ? sessionStorage : null);
  const fetchFn = options.fetchFn || (typeof fetch !== 'undefined' ? fetch : null);
  const cacheKey = `ft_gh_release_${repo}`;

  if (storage) {
    try {
      const raw = storage.getItem(cacheKey);
      if (raw) {
        const parsed = JSON.parse(raw);
        if (parsed && parsed.ts && (Date.now() - parsed.ts < RELEASE_CACHE_TTL_MS) && parsed.data) {
          return parsed.data;
        }
      }
    } catch {
      // ignore storage errors
    }
  }

  if (!fetchFn) return null;
  try {
    const resp = await fetchFn(`https://api.github.com/repos/${repo}/releases/latest`, {
      headers: { Accept: 'application/vnd.github+json' }
    });
    if (!resp.ok) return null;
    const json = await resp.json();
    const parsed = extractReleaseAssets(json);
    if (storage) {
      try {
        storage.setItem(cacheKey, JSON.stringify({ ts: Date.now(), data: parsed }));
      } catch {
        // ignore quota errors
      }
    }
    return parsed;
  } catch {
    return null;
  }
}

async function resolveGithubRepo() {
  const params = new URLSearchParams(window.location.search);
  const fromQuery = params.get('repo');
  if (isValidGithubRepo(fromQuery)) return fromQuery.trim();

  const fromConfig = window.__FT_CONFIG__?.githubRepo || '';
  if (isValidGithubRepo(fromConfig)) return fromConfig.trim();

  try {
    const resp = await fetch('/api/config', { cache: 'no-store' });
    if (resp.ok) {
      const data = await resp.json();
      if (isValidGithubRepo(data?.githubRepo)) return data.githubRepo.trim();
    }
  } catch {
    // static host (Cloudflare Pages) without /api/config
  }
  return '';
}

async function checkLocalHostedBinaries() {
  try {
    const resp = await fetch('/api/health', { cache: 'no-store' });
    if (!resp.ok) return { apk: null, exe: null };
    const data = await resp.json();
    return {
      apk: data.androidApkAvailable ? { name: 'FILE-TRANSFER.apk', url: '/downloads/file-transfer.apk', sizeLabel: 'Local build' } : null,
      exe: data.winExeAvailable ? { name: 'FILE-TRANSFER-Setup.exe', url: '/downloads/file-transfer-win.exe', sizeLabel: 'Local build' } : null
    };
  } catch {
    return { apk: null, exe: null };
  }
}

function renderDownloadQr(targetEl) {
  if (!targetEl || typeof window.qrcode !== 'function') return;
  try {
    const qrUrl = `${window.location.origin}/download`;
    const qr = window.qrcode(0, 'M');
    qr.addData(qrUrl);
    qr.make();
    targetEl.innerHTML = qr.createSvgTag({ cellSize: 4, margin: 2, scalable: true });
  } catch {
    // ignore QR errors
  }
}

function applyTheme(theme) {
  const next = theme === 'dark' ? 'dark' : 'light';
  document.documentElement.setAttribute('data-theme', next);
  try { localStorage.setItem('ft_theme', next); } catch {}
}

function bindDownloadLink(el, asset, fallbackUrl, unavailableLabel) {
  if (!el) return;
  if (asset && isSafeDownloadUrl(asset.url)) {
    el.setAttribute('href', asset.url);
    el.setAttribute('download', asset.name || '');
    el.removeAttribute('aria-disabled');
    return true;
  }
  if (fallbackUrl && isSafeDownloadUrl(fallbackUrl)) {
    el.setAttribute('href', fallbackUrl);
    el.removeAttribute('download');
    el.removeAttribute('aria-disabled');
    el.target = '_blank';
    el.rel = 'noopener noreferrer';
    return false;
  }
  el.setAttribute('href', '/');
  el.removeAttribute('download');
  el.setAttribute('aria-disabled', 'false');
  if (unavailableLabel) el.dataset.fallbackLabel = unavailableLabel;
  return false;
}

async function initDownloadPage() {
  const savedTheme = (typeof localStorage !== 'undefined' && localStorage.getItem('ft_theme'))
    || (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
  applyTheme(savedTheme);

  const themeToggle = document.getElementById('dl-theme-toggle');
  themeToggle?.addEventListener('click', () => {
    const current = document.documentElement.getAttribute('data-theme');
    applyTheme(current === 'dark' ? 'light' : 'dark');
  });

  renderDownloadQr(document.getElementById('dl-qr'));

  // iOS Liquid Glass Install Modal
  const iosModal = document.getElementById('ios-install-modal');
  const openIosModal = () => {
    iosModal?.classList.add('open');
    iosModal?.setAttribute('aria-hidden', 'false');
  };
  const closeIosModal = () => {
    iosModal?.classList.remove('open');
    iosModal?.setAttribute('aria-hidden', 'true');
  };
  document.getElementById('ios-modal-close')?.addEventListener('click', closeIosModal);
  iosModal?.addEventListener('click', (e) => {
    if (e.target === iosModal) closeIosModal();
  });
  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') closeIosModal();
  });
  document.getElementById('card-ios-btn')?.addEventListener('click', openIosModal);

  // Detect OS immediately before network fetch so the hero feels instant
  const osInfo = detectClientOs(navigator.userAgent, navigator.platform, navigator.maxTouchPoints);
  const osBadge = document.getElementById('dl-os-badge');
  const versionBadge = document.getElementById('dl-version-badge');
  const heroTitle = document.getElementById('dl-hero-title');
  const heroDesc = document.getElementById('dl-hero-desc');
  const primaryBtn = document.getElementById('dl-primary-btn');
  const primaryLabel = document.getElementById('dl-primary-label');
  const secondaryBtn = document.getElementById('dl-secondary-btn');
  const secondaryLabel = document.getElementById('dl-secondary-label');
  const metaNote = document.getElementById('dl-meta-note');

  if (osBadge) osBadge.textContent = `Detected: ${osInfo.label}`;
  if (osInfo.id === 'android') document.getElementById('card-android')?.classList.add('dl-card--active');
  if (osInfo.id === 'windows') document.getElementById('card-windows')?.classList.add('dl-card--active');
  if (osInfo.id === 'ios') document.getElementById('card-ios')?.classList.add('dl-card--active');

  const setPrimaryAction = (label, href, onClick) => {
    if (primaryLabel) primaryLabel.textContent = label;
    if (primaryBtn) {
      primaryBtn.href = href || '/';
      primaryBtn.onclick = onClick || null;
    }
  };

  if (osInfo.id === 'android') {
    heroTitle.textContent = 'Get FILE TRANSFER for Android';
    heroDesc.textContent = 'Install the native Android APK for AirDrop-style nearby sharing, Photos Share Sheet integration, and high-speed 500+ km P2P transfers.';
    setPrimaryAction('Download Android APK', '/');
    if (secondaryLabel) secondaryLabel.textContent = 'Open Web App';
    if (secondaryBtn) secondaryBtn.href = '/';
  } else if (osInfo.id === 'windows') {
    heroTitle.textContent = 'Get FILE TRANSFER for Windows';
    heroDesc.textContent = 'Download the lightweight Windows desktop installer with transparent Bubble Share overlay support and instant Downloads folder access.';
    setPrimaryAction('Download for Windows (.exe)', '/');
    if (secondaryLabel) secondaryLabel.textContent = 'Open Web App';
    if (secondaryBtn) secondaryBtn.href = '/';
  } else if (osInfo.id === 'ios') {
    heroTitle.textContent = 'Install on iPhone / iPad';
    heroDesc.textContent = 'Add FILE TRANSFER straight to your Home Screen from Safari for a full-screen Liquid Glass experience with zero App Store delay.';
    setPrimaryAction('Install on iPhone / iPad', '#ios-install', (e) => {
      e.preventDefault();
      openIosModal();
    });
    if (secondaryLabel) secondaryLabel.textContent = 'Continue in Browser';
    if (secondaryBtn) secondaryBtn.href = '/';
  } else {
    heroTitle.textContent = 'FILE TRANSFER Everywhere';
    heroDesc.textContent = 'Run the fast Liquid Glass web app directly in your browser on ' + osInfo.label + ', or grab an installer for Android, Windows, or iPhone below.';
    setPrimaryAction('Open Web App', '/');
    if (secondaryLabel) secondaryLabel.textContent = 'View All Platforms';
    if (secondaryBtn) secondaryBtn.href = '#all-platforms';
  }

  // Fetch GitHub latest release (+ fallback to local Express /downloads/*)
  const repo = await resolveGithubRepo();
  const releasesPage = repo ? `https://github.com/${repo}/releases` : '';
  const [ghRelease, localBins] = await Promise.all([
    repo ? fetchLatestRelease(repo) : Promise.resolve(null),
    checkLocalHostedBinaries()
  ]);

  const apkAsset = ghRelease?.apk || localBins.apk;
  const exeAsset = ghRelease?.exe || localBins.exe;
  const tagName = ghRelease?.tagName || (localBins.apk || localBins.exe ? 'Local Build' : 'Web Ready');

  if (versionBadge) {
    versionBadge.textContent = tagName;
  }

  const apkSizeEl = document.getElementById('card-android-size');
  const exeSizeEl = document.getElementById('card-windows-size');
  const apkBtn = document.getElementById('card-android-btn');
  const exeBtn = document.getElementById('card-windows-btn');

  if (apkSizeEl) apkSizeEl.textContent = apkAsset?.sizeLabel || 'Pending';
  if (exeSizeEl) exeSizeEl.textContent = exeAsset?.sizeLabel || 'Pending';

  const hasDirectApk = bindDownloadLink(apkBtn, apkAsset, releasesPage);
  const hasDirectExe = bindDownloadLink(exeBtn, exeAsset, releasesPage);

  if (!hasDirectApk && apkBtn) {
    apkBtn.textContent = releasesPage ? 'View Releases' : 'Open Web App';
  }
  if (!hasDirectExe && exeBtn) {
    exeBtn.textContent = releasesPage ? 'View Releases' : 'Open Web App';
  }

  // Wire hero button to live release URL when applicable
  if (osInfo.id === 'android') {
    if (apkAsset) {
      primaryBtn.href = apkAsset.url;
      primaryBtn.setAttribute('download', apkAsset.name || 'FILE-TRANSFER-Android.apk');
      if (metaNote) {
        metaNote.textContent = `${tagName} • Android APK${apkAsset.sizeLabel ? ` (${apkAsset.sizeLabel})` : ''} • Direct download`;
      }
    } else if (releasesPage) {
      primaryBtn.href = releasesPage;
      primaryBtn.target = '_blank';
      primaryBtn.rel = 'noopener noreferrer';
      setPrimaryAction('Open GitHub Releases', releasesPage);
      if (metaNote) {
        metaNote.textContent = 'No APK release published yet — opening Web App or GitHub Releases works right away.';
      }
    } else {
      setPrimaryAction('Open Web App', '/');
      if (metaNote) {
        metaNote.textContent = 'Opening Web App — publish a GitHub release and set GITHUB_REPO to enable direct APK downloads.';
      }
    }
  } else if (osInfo.id === 'windows') {
    if (exeAsset) {
      primaryBtn.href = exeAsset.url;
      primaryBtn.setAttribute('download', exeAsset.name || 'FILE-TRANSFER-Windows-Setup.exe');
      if (metaNote) {
        metaNote.textContent = `${tagName} • Windows Installer (.exe)${exeAsset.sizeLabel ? ` (${exeAsset.sizeLabel})` : ''} • Direct download`;
      }
    } else if (releasesPage) {
      primaryBtn.href = releasesPage;
      primaryBtn.target = '_blank';
      primaryBtn.rel = 'noopener noreferrer';
      setPrimaryAction('Open GitHub Releases', releasesPage);
      if (metaNote) {
        metaNote.textContent = 'No Windows release published yet — use the Web App or check GitHub Releases.';
      }
    } else {
      setPrimaryAction('Open Web App', '/');
      if (metaNote) {
        metaNote.textContent = 'Opening Web App — publish a GitHub release and set GITHUB_REPO to enable direct .exe downloads.';
      }
    }
  } else if (osInfo.id === 'ios') {
    if (metaNote) {
      metaNote.textContent = 'Safari PWA • Full-screen Liquid Glass UI • No App Store required';
    }
  } else if (metaNote) {
    metaNote.replaceChildren();
    metaNote.append(document.createTextNode(`${tagName} • Instant browser transfer`));
    if (releasesPage) {
      metaNote.append(document.createTextNode(' • '));
      const a = document.createElement('a');
      a.href = releasesPage;
      a.target = '_blank';
      a.rel = 'noopener noreferrer';
      a.textContent = 'GitHub Releases';
      metaNote.appendChild(a);
    }
  }
}

if (typeof window !== 'undefined' && typeof document !== 'undefined' && document.getElementById('dl-hero-title')) {
  initDownloadPage();
}

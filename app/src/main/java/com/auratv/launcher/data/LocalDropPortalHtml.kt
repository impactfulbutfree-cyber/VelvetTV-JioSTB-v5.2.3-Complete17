package com.auratv.launcher.data

import com.auratv.launcher.model.AppItem

/**
 * Self-contained, offline-LAN mobile-first Warm Obsidian & Champagne Gold Liquid Glass
 * companion web portal for VelvetTV Wi-Fi Drop.
 *
 * Security invariants:
 * - Zero external CDN, font, CSS, or JS references.
 * - Optional CSP nonce emitted on inline <style> and <script> tags.
 * - Never embeds installed app package names or labels in unauthenticated HTML;
 *   apps are fetched via authenticated GET /api/apps after PIN verification.
 * - Reads optional `#pin=XXXXXX` URL fragment from QR scans and immediately scrubs it
 *   via `history.replaceState` so the PIN never lingers in browser history.
 * - Strict `.textContent` / `.value` DOM rendering (zero `innerHTML`).
 */
internal object LocalDropPortalHtml {

    fun build(
        @Suppress("UNUSED_PARAMETER") apps: List<AppItem> = emptyList(),
        nonce: String = ""
    ): String = buildHtml(nonce)

    fun buildHtml(nonce: String = ""): String {
        val safeNonce = nonce.trim().filter {
            it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' || it == '-' || it == '_'
        }
        val nonceAttr = if (safeNonce.isNotEmpty()) " nonce=\"$safeNonce\"" else ""
        return """
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover" />
<meta name="theme-color" content="#0B0D12" />
<title>VelvetTV Companion · Wi-Fi Drop</title>
<style$nonceAttr>
  :root {
    --bg-top: #161A26;
    --bg-bottom: #0B0D12;
    --panel: rgba(16, 20, 30, 0.80);
    --well: rgba(10, 13, 20, 0.88);
    --border: rgba(247, 233, 236, 0.14);
    --specular: rgba(247, 233, 236, 0.17);
    --gold: #efc978;
    --gold-dim: rgba(239, 201, 120, 0.18);
    --gold-border: rgba(239, 201, 120, 0.44);
    --text: #f7f5f2;
    --muted: #c3c8d4;
    --ok: #6ee7b7;
    --err: #fda4af;
  }
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body {
    margin: 0;
    min-height: 100vh;
    background: radial-gradient(circle at 22% 10%, var(--bg-top) 0%, var(--bg-bottom) 66%);
    color: var(--text);
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
    padding: 18px 14px calc(40px + env(safe-area-inset-bottom));
    line-height: 1.45;
  }
  .wrap { max-width: 560px; margin: 0 auto; }
  header { text-align: center; margin-bottom: 18px; }
  .kicker {
    font-size: 11px; letter-spacing: 0.18em; text-transform: uppercase;
    color: var(--gold); font-weight: 700; margin-bottom: 6px;
  }
  h1 { margin: 0; font-size: 24px; font-weight: 700; letter-spacing: -0.02em; color: var(--text); }
  .sub { margin: 6px 0 0; font-size: 13px; color: var(--muted); }
  .card {
    background: var(--panel);
    backdrop-filter: blur(22px) saturate(140%);
    -webkit-backdrop-filter: blur(22px) saturate(140%);
    border: 1px solid var(--border);
    border-radius: 18px;
    padding: 16px;
    margin-bottom: 14px;
    box-shadow: inset 0 1px 0 var(--specular), 0 16px 38px rgba(0, 0, 0, 0.46);
  }
  .card h2 {
    margin: 0 0 10px;
    font-size: 15px;
    font-weight: 700;
    letter-spacing: 0.02em;
    color: var(--gold);
  }
  .conn-bar {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    background: var(--panel);
    backdrop-filter: blur(22px) saturate(140%);
    -webkit-backdrop-filter: blur(22px) saturate(140%);
    border: 1px solid var(--gold-border);
    border-radius: 999px;
    padding: 8px 10px 8px 16px;
    margin-bottom: 14px;
    box-shadow: inset 0 1px 0 var(--specular), 0 10px 26px rgba(0, 0, 0, 0.36);
  }
  .conn-text {
    font-size: 13px;
    font-weight: 600;
    color: var(--ok);
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
  .conn-btn {
    border: 1px solid var(--border);
    background: rgba(255, 245, 228, 0.08);
    color: var(--text);
    border-radius: 999px;
    padding: 7px 12px;
    font-size: 12px;
    font-weight: 700;
    cursor: pointer;
    flex-shrink: 0;
  }
  label { display: block; font-size: 12.5px; color: var(--muted); margin: 12px 0 6px; font-weight: 600; }
  .label-row {
    display: flex;
    align-items: baseline;
    justify-content: space-between;
    margin: 12px 0 6px;
  }
  .label-row label { margin: 0; }
  .char-counter { font-size: 12px; color: var(--muted); font-variant-numeric: tabular-nums; }
  .char-counter.limit { color: var(--gold); font-weight: 700; }
  input[type="text"], input[type="password"], select, textarea {
    width: 100%;
    background: var(--well);
    color: var(--text);
    border: 1px solid var(--border);
    border-radius: 12px;
    padding: 11px 12px;
    font-size: 16px;
    outline: none;
    box-shadow: inset 0 1px 0 rgba(255, 245, 228, 0.05);
  }
  input:focus, select:focus, textarea:focus { border-color: var(--gold); }
  .pin-row { display: flex; gap: 10px; align-items: center; }
  .pin-input {
    font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
    font-size: 20px !important;
    letter-spacing: 0.28em;
    text-align: center;
    font-weight: 700;
  }
  .btn {
    display: inline-flex;
    align-items: center;
    justify-content: center;
    gap: 6px;
    border: 1px solid var(--gold-border);
    background: linear-gradient(135deg, rgba(239, 201, 120, 0.28), rgba(239, 201, 120, 0.10));
    color: var(--text);
    border-radius: 12px;
    padding: 11px 16px;
    font-size: 13.5px;
    font-weight: 700;
    cursor: pointer;
    min-height: 44px;
    box-shadow: inset 0 1px 0 rgba(255, 245, 228, 0.18);
    transition: opacity 0.16s ease, transform 0.12s ease;
  }
  .btn:active { transform: scale(0.98); }
  .btn:disabled { opacity: 0.52; cursor: not-allowed; }
  .btn.secondary {
    border-color: var(--border);
    background: rgba(255, 245, 228, 0.06);
  }
  .btn.danger {
    border-color: rgba(252, 165, 165, 0.45);
    background: rgba(252, 165, 165, 0.14);
    color: #ffe2e2;
  }
  .btn-row { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
  .tabs {
    display: grid;
    grid-template-columns: repeat(4, 1fr);
    gap: 6px;
    margin-bottom: 14px;
  }
  .tab {
    background: rgba(16, 20, 30, 0.72);
    backdrop-filter: blur(18px) saturate(130%);
    -webkit-backdrop-filter: blur(18px) saturate(130%);
    border: 1px solid var(--border);
    color: var(--muted);
    border-radius: 12px;
    padding: 10px 6px;
    font-size: 12.5px;
    font-weight: 700;
    cursor: pointer;
    text-align: center;
    min-height: 44px;
    box-shadow: inset 0 1px 0 rgba(255, 245, 228, 0.08);
  }
  .tab.active {
    background: var(--gold-dim);
    border-color: var(--gold);
    color: var(--gold);
    box-shadow: inset 0 1px 0 rgba(255, 245, 228, 0.20);
  }
  .pane { display: none; }
  .pane.active { display: block; }
  .dropzone {
    border: 1.5px dashed var(--gold-border);
    border-radius: 14px;
    padding: 20px 14px;
    text-align: center;
    background: var(--well);
    color: var(--text);
    font-size: 13.5px;
    cursor: pointer;
    margin-top: 10px;
    box-shadow: inset 0 1px 0 rgba(255, 245, 228, 0.07);
    transition: border-color 0.15s ease, background 0.15s ease;
  }
  .dropzone.compact {
    padding: 14px 12px;
    margin-top: 4px;
    font-size: 13px;
  }
  .dropzone-sub {
    display: block;
    font-size: 12px;
    color: var(--muted);
    margin-top: 4px;
  }
  .dropzone.drag { border-color: var(--gold); background: rgba(239, 201, 120, 0.11); }
  .preview-wrap {
    position: relative;
    width: 100%;
    aspect-ratio: 16 / 9;
    margin-top: 12px;
    border-radius: 12px;
    overflow: hidden;
    border: 1px solid var(--border);
    background: var(--bg-bottom);
    display: none;
  }
  .dropzone > *:not(input) { pointer-events: none; }
  @media (max-width: 380px) { .tabs { grid-template-columns: repeat(2, 1fr); } }
  .preview {
    width: 100%;
    height: 100%;
    aspect-ratio: 16 / 9;
    object-fit: cover;
    display: block;
  }
  .overscan-frame {
    position: absolute;
    inset: 5%;
    border: 1px dashed rgba(239, 201, 120, 0.55);
    border-radius: 8px;
    pointer-events: none;
    box-shadow: 0 0 0 1px rgba(0, 0, 0, 0.35);
  }
  .overscan-tag {
    position: absolute;
    right: 8px;
    bottom: 6px;
    font-size: 10px;
    letter-spacing: 0.06em;
    text-transform: uppercase;
    color: var(--gold);
    background: rgba(11, 9, 7, 0.72);
    padding: 2px 6px;
    border-radius: 6px;
  }
  .progress-track {
    width: 100%;
    height: 6px;
    border-radius: 999px;
    background: rgba(255, 245, 228, 0.10);
    overflow: hidden;
    margin-top: 10px;
    display: none;
  }
  .progress-fill {
    height: 100%;
    width: 0%;
    border-radius: 999px;
    background: linear-gradient(90deg, #d7a64d, var(--gold));
    transition: width 0.12s linear;
  }
  .status {
    margin-top: 10px;
    padding: 10px 12px;
    border-radius: 10px;
    font-size: 13px;
    background: rgba(255, 245, 228, 0.04);
    border: 1px solid var(--border);
    color: var(--muted);
    word-break: break-word;
  }
  .status.ok { border-color: rgba(110, 231, 183, 0.45); color: var(--ok); }
  .status.err { border-color: rgba(252, 165, 165, 0.45); color: var(--err); }
  .list-item {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 10px;
    background: var(--well);
    border: 1px solid var(--border);
    border-radius: 12px;
    padding: 10px 12px;
    margin-top: 8px;
  }
  .list-meta { font-size: 12px; color: var(--muted); word-break: break-all; }
  pre {
    background: var(--well);
    border: 1px solid var(--border);
    border-radius: 12px;
    padding: 10px;
    font-size: 11.5px;
    overflow: auto;
    max-height: 220px;
    color: #e6dfd2;
    margin: 10px 0 0;
  }
  .hidden { display: none !important; }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div class="kicker">VELVETTV COMPANION · LOCAL LAN</div>
    <h1>Wi-Fi Drop Studio</h1>
    <p class="sub">100% offline LAN transfer · Wallpapers, Banners, Backups, Shortcuts &amp; Diagnostics</p>
  </header>

  <div id="connectedBar" class="conn-bar hidden">
    <span id="connectedBarText" class="conn-text">● Connected to VelvetTV</span>
    <button id="switchPinBtn" class="conn-btn" type="button">Switch PIN</button>
  </div>

  <section id="pinCard" class="card">
    <h2>1. TV Session PIN</h2>
    <div class="pin-row">
      <input id="pinInput" class="pin-input" type="text" inputmode="numeric" maxlength="6" autocomplete="off" placeholder="000000" />
      <button id="connectBtn" class="btn" type="button">Connect</button>
    </div>
    <div id="globalStatus" class="status">Enter the 6-digit PIN shown on your TV (auto-filled when scanning the QR code).</div>
  </section>

  <div id="portalBody" class="hidden">
    <nav class="tabs">
      <button class="tab active" data-pane="mediaPane" type="button">Media</button>
      <button class="tab" data-pane="shortcutsPane" type="button">Shortcuts</button>
      <button class="tab" data-pane="backupPane" type="button">Backup</button>
      <button class="tab" data-pane="diagPane" type="button">Note &amp; Diag</button>
    </nav>

    <section id="mediaPane" class="card pane active">
      <h2>Wallpaper &amp; App Banner Upload</h2>
      <label for="uploadTarget">Destination</label>
      <select id="uploadTarget">
        <option value="wallpaper">Cinema Wallpaper (16:9 · up to 8 MB)</option>
        <option value="banner">Custom App Banner (16:9)</option>
      </select>
      <div id="appSelectWrap" class="hidden">
        <label for="appSelect">Target App</label>
        <select id="appSelect"></select>
      </div>
      <div id="dropzone" class="dropzone">
        <div>Tap to choose or drag &amp; drop a JPEG / PNG / WebP image</div>
        <span class="dropzone-sub">16:9 TV crop preview with 5% overscan safe frame</span>
        <input id="fileInput" type="file" accept="image/jpeg,image/png,image/webp" class="hidden" />
      </div>
      <div id="previewWrap" class="preview-wrap">
        <img id="previewImg" class="preview" alt="Selected image preview" />
        <div class="overscan-frame"><span class="overscan-tag">5% Safe Area</span></div>
      </div>
      <div id="uploadProgressTrack" class="progress-track">
        <div id="uploadProgressFill" class="progress-fill"></div>
      </div>
      <div class="btn-row">
        <button id="uploadBtn" class="btn" type="button">Send to TV</button>
      </div>
      <div id="uploadStatus" class="status">Select an image to preview before sending.</div>
    </section>

    <section id="shortcutsPane" class="card pane">
      <h2>Custom Shortcuts</h2>
      <label for="scLabel">Tile Label</label>
      <input id="scLabel" type="text" maxlength="32" placeholder="e.g. YouTube Channel or Web Dashboard" />
      <div id="uriFields">
        <label for="scUri">Target URI (https:// or app deep link)</label>
        <input id="scUri" type="text" placeholder="https://example.com" />
      </div>
      <div class="btn-row">
        <button id="addShortcutBtn" class="btn" type="button">Add Tile to TV</button>
        <button id="refreshShortcutsBtn" class="btn secondary" type="button">Refresh</button>
      </div>
      <div id="shortcutStatus" class="status">Ready to manage custom tiles.</div>
      <div id="shortcutList"></div>
    </section>

    <section id="backupPane" class="card pane">
      <h2>Backup, Restore &amp; .auratheme</h2>
      <div class="btn-row">
        <button id="downloadBackupBtn" class="btn" type="button">Download Backup JSON</button>
        <button id="downloadThemeBtn" class="btn secondary" type="button">Export .auratheme</button>
      </div>
      <label for="restoreFileInput">Restore Backup JSON (max 256 KB)</label>
      <div id="restoreDropzone" class="dropzone compact">
        <div id="restoreDropLabel">Tap to choose or drop velvettv-backup.json</div>
        <span class="dropzone-sub">Validated locally before applying on TV</span>
        <input id="restoreFileInput" type="file" accept="application/json,.json" class="hidden" />
      </div>
      <pre id="restorePreview" class="hidden"></pre>
      <div class="btn-row">
        <button id="confirmRestoreBtn" class="btn hidden" type="button">Confirm Restore on TV</button>
      </div>
      <label for="themeFileInput">Import .auratheme Preset (max 32 KB)</label>
      <div id="themeDropzone" class="dropzone compact">
        <div id="themeDropLabel">Tap to choose or drop preset.auratheme</div>
        <span class="dropzone-sub">Applies Glass Lab palette and blur settings immediately</span>
        <input id="themeFileInput" type="file" accept="application/json,.auratheme,.json" class="hidden" />
      </div>
      <div id="backupStatus" class="status">Backups stay strictly on your local network.</div>
    </section>

    <section id="diagPane" class="card pane">
      <h2>Living-Room Note &amp; Diagnostics</h2>
      <div class="label-row">
        <label for="noteInput">Living-Room Note (shown on TV)</label>
        <span id="noteCounter" class="char-counter">0 / 120</span>
      </div>
      <textarea id="noteInput" rows="2" maxlength="120" placeholder="Family message, movie night plan, or reminder..."></textarea>
      <div class="btn-row">
        <button id="saveNoteBtn" class="btn" type="button">Save Note</button>
        <button id="loadDiagBtn" class="btn secondary" type="button">Load Diagnostics</button>
        <button id="copyDiagBtn" class="btn secondary" type="button">Copy JSON</button>
        <button id="downloadDiagBtn" class="btn secondary" type="button">Download JSON</button>
      </div>
      <div id="diagStatus" class="status">Diagnostics are anonymized before export.</div>
      <pre id="diagOutput" class="hidden"></pre>
    </section>
  </div>
</div>
<script$nonceAttr>
(function() {
  const $ = (id) => document.getElementById(id);
  const pinInput = $('pinInput');
  const pinCard = $('pinCard');
  const connectedBar = $('connectedBar');
  const connectedBarText = $('connectedBarText');
  const globalStatus = $('globalStatus');
  const portalBody = $('portalBody');
  let selectedFile = null;
  let pendingRestoreText = null;
  let lastDiagJson = null;
  let isUploading = false;

  function clearChildren(el) {
    while (el.firstChild) el.removeChild(el.firstChild);
  }

  function setStatus(el, msg, cls) {
    el.textContent = msg;
    el.className = 'status' + (cls ? ' ' + cls : '');
  }

  function currentPin() {
    return (pinInput.value || '').replace(/\D+/g, '').slice(0, 6);
  }

  function authHeaders(extra) {
    return Object.assign({ 'X-Aura-Pin': currentPin() }, extra || {});
  }

  function showPinExpanded(clearPortal) {
    connectedBar.classList.add('hidden');
    pinCard.classList.remove('hidden');
    if (clearPortal) portalBody.classList.add('hidden');
  }

  function showConnectedCompact(appCount) {
    connectedBarText.textContent = '● Connected to VelvetTV · ' + appCount + ' apps';
    connectedBar.classList.remove('hidden');
    pinCard.classList.add('hidden');
    portalBody.classList.remove('hidden');
  }

  $('switchPinBtn').addEventListener('click', () => {
    showPinExpanded(false);
    pinInput.focus();
    pinInput.select();
  });

  async function connectWithPin() {
    const pin = currentPin();
    pinInput.value = pin;
    if (pin.length !== 6) {
      setStatus(globalStatus, 'Enter the 6-digit PIN displayed on your TV.', 'err');
      showPinExpanded(true);
      return;
    }
    setStatus(globalStatus, 'Verifying PIN with TV…', '');
    try {
      const res = await fetch('/api/apps', { headers: authHeaders() });
      if (!res.ok) {
        const err = await res.text();
        setStatus(globalStatus, err || ('Rejected (' + res.status + ')'), 'err');
        showPinExpanded(true);
        return;
      }
      const apps = await res.json();
      const sel = $('appSelect');
      clearChildren(sel);
      apps.forEach((a) => {
        const opt = document.createElement('option');
        opt.value = a.packageName;
        opt.textContent = a.label + ' (' + a.packageName + ')';
        sel.appendChild(opt);
      });
      setStatus(globalStatus, 'Connected to VelvetTV · ' + apps.length + ' apps indexed.', 'ok');
      showConnectedCompact(apps.length);
      loadShortcuts();
      loadNote();
    } catch (e) {
      setStatus(globalStatus, 'Connection failed: ' + e.message, 'err');
      showPinExpanded(true);
    }
  }

  document.querySelectorAll('.tab').forEach((btn) => {
    btn.addEventListener('click', () => {
      document.querySelectorAll('.tab').forEach((b) => b.classList.remove('active'));
      document.querySelectorAll('.pane').forEach((p) => p.classList.remove('active'));
      btn.classList.add('active');
      $(btn.dataset.pane).classList.add('active');
    });
  });

  $('connectBtn').addEventListener('click', connectWithPin);
  pinInput.addEventListener('keydown', (e) => { if (e.key === 'Enter') connectWithPin(); });

  $('uploadTarget').addEventListener('change', (e) => {
    const isBanner = e.target.value === 'banner';
    $('appSelectWrap').classList.toggle('hidden', !isBanner);
    const frame = document.querySelector('.overscan-frame');
    if (frame) frame.style.display = isBanner ? 'none' : 'block';
  });
  window.addEventListener('dragover', (e) => e.preventDefault());
  window.addEventListener('drop', (e) => e.preventDefault());

  const dropzone = $('dropzone');
  const fileInput = $('fileInput');
  const previewWrap = $('previewWrap');
  const previewImg = $('previewImg');
  const progressTrack = $('uploadProgressTrack');
  const progressFill = $('uploadProgressFill');
  const uploadBtn = $('uploadBtn');
  let previewUrl = null;

  function wireDropzone(zoneEl, inputEl, onFile) {
    zoneEl.addEventListener('click', (e) => {
      if (e.target !== inputEl) inputEl.click();
    });
    inputEl.addEventListener('click', (e) => e.stopPropagation());
    inputEl.addEventListener('change', (e) => {
      if (e.target.files && e.target.files[0]) onFile(e.target.files[0]);
      inputEl.value = '';
    });
    zoneEl.addEventListener('dragover', (e) => {
      e.preventDefault();
      if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy';
      zoneEl.classList.add('drag');
    });
    zoneEl.addEventListener('dragleave', () => zoneEl.classList.remove('drag'));
    zoneEl.addEventListener('drop', (e) => {
      e.preventDefault();
      zoneEl.classList.remove('drag');
      if (e.dataTransfer && e.dataTransfer.files.length) onFile(e.dataTransfer.files[0]);
    });
  }

  const ALLOWED_IMAGE_TYPES = ['image/jpeg', 'image/png', 'image/webp'];
  previewImg.onerror = () => {
    previewWrap.style.display = 'none';
    selectedFile = null;
    setStatus($('uploadStatus'), 'Could not decode image preview. Choose a JPG, PNG, or WebP file.', 'err');
  };
  function pickFile(file) {
    if (!file) return;
    if (file.type && !ALLOWED_IMAGE_TYPES.includes(file.type.toLowerCase())) {
      selectedFile = null;
      previewWrap.style.display = 'none';
      setStatus($('uploadStatus'), 'Unsupported format. Please select JPG, PNG, or WebP.', 'err');
      return;
    }
    if (file.size > 8 * 1024 * 1024) {
      selectedFile = null;
      previewWrap.style.display = 'none';
      setStatus($('uploadStatus'), 'Image exceeds 8 MB upload limit (' + (file.size / (1024 * 1024)).toFixed(1) + ' MB).', 'err');
      return;
    }
    selectedFile = file;
    if (previewUrl) URL.revokeObjectURL(previewUrl);
    previewUrl = URL.createObjectURL(file);
    previewImg.src = previewUrl;
    previewWrap.style.display = 'block';
    progressTrack.style.display = 'none';
    progressFill.style.width = '0%';
    setStatus($('uploadStatus'), 'Ready: ' + file.name + ' (' + Math.round(file.size / 1024) + ' KB)', '');
  }

  wireDropzone(dropzone, fileInput, pickFile);

  uploadBtn.addEventListener('click', () => {
    if (isUploading) return;
    if (!selectedFile) {
      setStatus($('uploadStatus'), 'Choose an image first.', 'err');
      return;
    }
    if (selectedFile.size > 8 * 1024 * 1024) {
      setStatus($('uploadStatus'), 'Image exceeds 8 MB upload limit.', 'err');
      return;
    }
    const target = $('uploadTarget').value;
    const pkg = target === 'banner' ? $('appSelect').value : '';
    if (target === 'banner' && !pkg) {
      setStatus($('uploadStatus'), 'Select a target app for the banner.', 'err');
      return;
    }
    const fd = new FormData();
    fd.append('target', target);
    if (pkg) fd.append('pkg', pkg);
    fd.append('file', selectedFile);

    isUploading = true;
    uploadBtn.disabled = true;
    uploadBtn.textContent = 'Sending…';
    progressTrack.style.display = 'block';
    progressFill.style.width = '0%';
    setStatus($('uploadStatus'), 'Uploading to TV… 0%', '');

    const xhr = new XMLHttpRequest();
    xhr.open('POST', '/upload', true);
    xhr.timeout = 35000;
    xhr.setRequestHeader('X-Aura-Pin', currentPin());
    xhr.ontimeout = () => {
      finishUpload();
      progressTrack.style.display = 'none';
      setStatus($('uploadStatus'), 'Upload timed out. Check TV Wi-Fi connection and retry.', 'err');
    };

    xhr.upload.onprogress = (ev) => {
      if (ev.lengthComputable && ev.total > 0) {
        const pct = Math.min(100, Math.round((ev.loaded / ev.total) * 100));
        progressFill.style.width = pct + '%';
        setStatus($('uploadStatus'), 'Uploading to TV… ' + pct + '%', '');
      }
    };

    const finishUpload = () => {
      isUploading = false;
      uploadBtn.disabled = false;
      uploadBtn.textContent = 'Send to TV';
    };

    xhr.onload = () => {
      finishUpload();
      const ok = xhr.status >= 200 && xhr.status < 300;
      progressFill.style.width = ok ? '100%' : '0%';
      setStatus($('uploadStatus'), xhr.responseText || (ok ? 'Uploaded' : 'Failed (' + xhr.status + ')'), ok ? 'ok' : 'err');
    };
    xhr.onerror = () => {
      finishUpload();
      progressTrack.style.display = 'none';
      setStatus($('uploadStatus'), 'Upload error: network request failed.', 'err');
    };
    xhr.onabort = () => {
      finishUpload();
      progressTrack.style.display = 'none';
      setStatus($('uploadStatus'), 'Upload cancelled.', 'err');
    };
    xhr.send(fd);
  });

  async function loadShortcuts() {
    try {
      const res = await fetch('/api/shortcuts', { headers: authHeaders() });
      if (!res.ok) return;
      const items = await res.json();
      const box = $('shortcutList');
      clearChildren(box);
      if (!items.length) {
        const empty = document.createElement('div');
        empty.className = 'list-meta';
        empty.style.marginTop = '8px';
        empty.textContent = 'No custom tiles yet.';
        box.appendChild(empty);
        return;
      }
      items.forEach((sc) => {
        const row = document.createElement('div');
        row.className = 'list-item';
        const info = document.createElement('div');
        const title = document.createElement('div');
        title.textContent = (sc.iconGlyph ? sc.iconGlyph + ' ' : '') + sc.label;
        const meta = document.createElement('div');
        meta.className = 'list-meta';
        meta.textContent = sc.uri;
        info.appendChild(title);
        info.appendChild(meta);
        const del = document.createElement('button');
        del.className = 'btn danger';
        del.type = 'button';
        del.textContent = 'Remove';
        del.addEventListener('click', async () => {
          try {
            const r = await fetch('/api/shortcuts?id=' + encodeURIComponent(sc.id), {
              method: 'DELETE',
              headers: authHeaders()
            });
            setStatus($('shortcutStatus'), await r.text(), r.ok ? 'ok' : 'err');
            loadShortcuts();
          } catch (e) {
            setStatus($('shortcutStatus'), 'Failed to remove tile: ' + e.message, 'err');
          }
        });
        row.appendChild(info);
        row.appendChild(del);
        box.appendChild(row);
      });
    } catch (_) {}
  }

  $('refreshShortcutsBtn').addEventListener('click', loadShortcuts);
  $('addShortcutBtn').addEventListener('click', async () => {
    const label = $('scLabel').value.trim();
    if (!label) { setStatus($('shortcutStatus'), 'Enter a tile label.', 'err'); return; }
    const uri = $('scUri').value.trim();
    if (!uri) { setStatus($('shortcutStatus'), 'Enter a target URI.', 'err'); return; }
    try {
      const res = await fetch('/api/shortcuts', {
        method: 'POST',
        headers: authHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ label: label, uri: uri })
      });
      const text = await res.text();
      setStatus($('shortcutStatus'), res.ok ? 'Saved tile on TV.' : text, res.ok ? 'ok' : 'err');
      if (res.ok) { $('scLabel').value = ''; $('scUri').value = ''; loadShortcuts(); }
    } catch (e) {
      setStatus($('shortcutStatus'), 'Failed: ' + e.message, 'err');
    }
  });

  async function downloadEndpoint(path, filename, statusEl) {
    try {
      const res = await fetch(path, { headers: authHeaders() });
      if (!res.ok) { setStatus(statusEl, await res.text(), 'err'); return; }
      const blob = await res.blob();
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = filename;
      document.body.appendChild(a);
      a.click();
      a.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      setStatus(statusEl, 'Downloaded ' + filename, 'ok');
    } catch (e) {
      setStatus(statusEl, 'Download failed: ' + e.message, 'err');
    }
  }

  $('downloadBackupBtn').addEventListener('click', () => downloadEndpoint('/api/backup', 'velvettv-backup.json', $('backupStatus')));
  $('downloadThemeBtn').addEventListener('click', () => downloadEndpoint('/api/theme', 'preset.auratheme', $('backupStatus')));

  async function handleRestoreFile(f) {
    if (!f) return;
    $('restoreDropLabel').textContent = 'Selected: ' + f.name;
    if (f.size > 256 * 1024) {
      pendingRestoreText = null;
      $('restorePreview').classList.add('hidden');
      $('confirmRestoreBtn').classList.add('hidden');
      setStatus($('backupStatus'), 'Backup file exceeds 256 KB limit.', 'err');
      return;
    }
    try {
      const text = await f.text();
      const parsed = JSON.parse(text);
      if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
        throw new Error('Expected JSON object');
      }
      pendingRestoreText = text;
      const summary = {
        schemaVersion: parsed.schemaVersion || parsed.version || 1,
        keys: Object.keys(parsed).slice(0, 12)
      };
      $('restorePreview').textContent = 'Preview:\n' + JSON.stringify(summary, null, 2);
      $('restorePreview').classList.remove('hidden');
      $('confirmRestoreBtn').classList.remove('hidden');
      setStatus($('backupStatus'), 'Backup validated locally. Tap Confirm Restore to apply on TV.', '');
    } catch (_) {
      pendingRestoreText = null;
      $('restorePreview').classList.add('hidden');
      $('confirmRestoreBtn').classList.add('hidden');
      setStatus($('backupStatus'), 'Selected file is not a valid JSON object.', 'err');
    }
  }

  wireDropzone($('restoreDropzone'), $('restoreFileInput'), handleRestoreFile);

  $('confirmRestoreBtn').addEventListener('click', async () => {
    if (!pendingRestoreText) return;
    try {
      const res = await fetch('/api/restore', {
        method: 'POST',
        headers: authHeaders({ 'Content-Type': 'application/json' }),
        body: pendingRestoreText
      });
      setStatus($('backupStatus'), await res.text(), res.ok ? 'ok' : 'err');
      if (res.ok) {
        pendingRestoreText = null;
        $('restorePreview').classList.add('hidden');
        $('confirmRestoreBtn').classList.add('hidden');
        $('restoreFileInput').value = '';
        $('restoreDropLabel').textContent = 'Tap to choose or drop velvettv-backup.json';
      }
    } catch (e) {
      setStatus($('backupStatus'), 'Restore failed: ' + e.message, 'err');
    }
  });

  async function handleThemeFile(f) {
    if (!f) return;
    $('themeDropLabel').textContent = 'Importing: ' + f.name;
    if (f.size > 32 * 1024) {
      setStatus($('backupStatus'), 'Theme file exceeds 32 KB limit.', 'err');
      $('themeFileInput').value = '';
      $('themeDropLabel').textContent = 'Tap to choose or drop preset.auratheme';
      return;
    }
    try {
      const text = await f.text();
      const res = await fetch('/api/theme', {
        method: 'POST',
        headers: authHeaders({ 'Content-Type': 'application/json' }),
        body: text
      });
      setStatus($('backupStatus'), await res.text(), res.ok ? 'ok' : 'err');
    } catch (err) {
      setStatus($('backupStatus'), 'Theme import failed: ' + err.message, 'err');
    } finally {
      $('themeFileInput').value = '';
      $('themeDropLabel').textContent = 'Tap to choose or drop preset.auratheme';
    }
  }

  wireDropzone($('themeDropzone'), $('themeFileInput'), handleThemeFile);

  function updateNoteCounter() {
    const len = ($('noteInput').value || '').length;
    const counter = $('noteCounter');
    counter.textContent = len + ' / 120';
    counter.classList.toggle('limit', len >= 110);
  }

  $('noteInput').addEventListener('input', updateNoteCounter);

  async function loadNote() {
    try {
      const res = await fetch('/api/note', { headers: authHeaders() });
      if (res.ok) {
        const j = await res.json();
        $('noteInput').value = j.note || '';
        updateNoteCounter();
      }
    } catch (_) {}
  }

  $('saveNoteBtn').addEventListener('click', async () => {
    try {
      const res = await fetch('/api/note', {
        method: 'POST',
        headers: authHeaders({ 'Content-Type': 'application/json' }),
        body: JSON.stringify({ note: $('noteInput').value })
      });
      setStatus($('diagStatus'), await res.text(), res.ok ? 'ok' : 'err');
    } catch (e) {
      setStatus($('diagStatus'), 'Failed to save note: ' + e.message, 'err');
    }
  });

  async function fetchDiagnosticsText() {
    if (lastDiagJson) return lastDiagJson;
    const res = await fetch('/api/diagnostics', { headers: authHeaders() });
    if (!res.ok) throw new Error((await res.text()) || ('HTTP ' + res.status));
    lastDiagJson = await res.text();
    $('diagOutput').textContent = lastDiagJson;
    $('diagOutput').classList.remove('hidden');
    return lastDiagJson;
  }

  $('loadDiagBtn').addEventListener('click', async () => {
    try {
      lastDiagJson = null;
      await fetchDiagnosticsText();
      setStatus($('diagStatus'), 'Loaded anonymized diagnostics report.', 'ok');
    } catch (e) {
      setStatus($('diagStatus'), 'Diagnostics load failed: ' + e.message, 'err');
    }
  });

  $('copyDiagBtn').addEventListener('click', async () => {
    try {
      const json = await fetchDiagnosticsText();
      if (navigator.clipboard && navigator.clipboard.writeText) {
        await navigator.clipboard.writeText(json);
      } else {
        const ta = document.createElement('textarea');
        ta.value = json;
        ta.style.position = 'fixed';
        ta.style.opacity = '0';
        document.body.appendChild(ta);
        ta.select();
        document.execCommand('copy');
        ta.remove();
      }
      setStatus($('diagStatus'), 'Copied diagnostics JSON to clipboard.', 'ok');
    } catch (e) {
      setStatus($('diagStatus'), 'Copy failed: ' + e.message, 'err');
    }
  });

  $('downloadDiagBtn').addEventListener('click', () => downloadEndpoint('/api/diagnostics', 'velvettv-diagnostics.json', $('diagStatus')));

  // Auto-fill PIN from QR URL fragment (#pin=XXXXXX) and scrub fragment immediately from browser history
  try {
    const hash = window.location.hash || '';
    const m = /pin=([0-9]{6})/i.exec(hash);
    if (m && m[1]) {
      pinInput.value = m[1];
      if (window.history && window.history.replaceState) {
        window.history.replaceState(null, '', window.location.pathname + window.location.search);
      }
      connectWithPin();
    }
  } catch (_) {}
})();
</script>
</body>
</html>
        """.trimIndent()
    }
}

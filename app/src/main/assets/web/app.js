/* DartLens 3.0 web dashboard - offline single page app served by the Android host. No external resources. */
(function () {
  'use strict';

  var C = window.DartLensCore;
  function $(id) { return document.getElementById(id); }
  function esc(s) { return C.escapeHtml(s); }

  var S = null;                 // latest state from /ws or /api/status
  var ws = null, wsConnected = false, wsRetry = 0, wsRetryAt = 0, pingTimer = null, rtt = null;
  var lastScanEvent = '';
  var audio = { ctx: null, unlocked: false };
  var snapBusy = false;

  var me = { token: null, role: null, name: localStorage.getItem('dl_name') || '' };
  if (!me.name) {
    me.name = 'Device-' + Math.random().toString(36).slice(2, 6).toUpperCase();
    try { localStorage.setItem('dl_name', me.name); } catch (e) { }
  }
  try { me.token = localStorage.getItem('dl_token') || null; me.role = localStorage.getItem('dl_role') || null; } catch (e) { }

  var ui = {
    activeTab: 'dashboard',
    editingDash: false,
    dashOrder: C.DEFAULT_WIDGET_ORDER.slice(),
    dashHidden: [],
    eventLog: [],
    pickCb: null,
    confirmCb: null,
    calPoints: [],
    calProfiles: [],
    calLoaded: false,
    dashData: { games: null, stats: null, loadedAt: 0, loading: false },
    statsData: null,
    statsSelected: [],
    statsLoading: false,
    games: [],
    evals: [],
    historyDetailId: null,
    historyDetail: null,
    bench: null,
    benchLoadedAt: 0,
    selfTest: null,
    selfTestRunning: false,
    restoreText: null,
    restoreName: '',
    lastScores: {},
    lastQrUrl: '',
    previews: {},
    statsOptionsKey: '',
    lastSpokenTurn: null
  };

  // ---------------------------------------------------------------- basics
  function isAdmin() { return !!me.token && me.role === 'admin'; }
  function hostInfo() { return (S && S.host) || {}; }
  function canControl() {
    if (isAdmin()) return true;
    if (S && S.host && S.host.adminPinSet !== true) return true;
    return !!(S && S.host && S.host.guestPermission === 'control');
  }
  function soundEnabled() { return hostInfo().soundEnabled !== false; }
  function animationsEnabled() { return hostInfo().animationsEnabled !== false; }
  function isErrorText(msg) { return /not |required|view only|unknown|wrong|cannot|failed|error|no active|no camera|missing|invalid|too low|before/i.test(String(msg || '')); }

  function toast(msg, kind) {
    var host = $('toastHost');
    if (!host) return;
    var el = document.createElement('div');
    el.className = 'toast ' + (kind || '');
    el.textContent = String(msg == null ? '' : msg);
    host.appendChild(el);
    setTimeout(function () { if (el.parentNode) el.parentNode.removeChild(el); }, 3400);
  }
  function setMsg(id, text, kind) {
    var el = $(id);
    if (!el) return;
    el.className = 'msg ' + (kind || '');
    el.textContent = text || '';
  }
  function cssVar(name) { try { return getComputedStyle(document.documentElement).getPropertyValue(name).trim(); } catch (e) { return ''; } }

  function kvRow(k, v) { return '<div class="kv"><span class="k">' + esc(k) + '</span><span class="v">' + esc(v) + '</span></div>'; }
  function chip(text, kind, sm) { return '<span class="chip ' + (kind || '') + (sm ? ' sm' : '') + '">' + esc(text) + '</span>'; }
  function kpi(label, value, sub, kind) {
    return '<div class="kpi ' + (kind || '') + '"><div class="kpi-k">' + esc(label) + '</div><div class="kpi-v">' + esc(value) + '</div>' + (sub ? '<div class="kpi-sub">' + esc(sub) + '</div>' : '') + '</div>';
  }
  function boolChip(ok, textOk, textBad) {
    return '<span class="chip ' + (ok ? 'ok' : 'bad') + ' sm">' + esc(ok ? (textOk || 'yes') : (textBad || 'no')) + '</span>';
  }

  // ---------------------------------------------------------------- audio feedback
  function unlockAudio() {
    try {
      if (!audio.ctx) {
        var AC = window.AudioContext || window.webkitAudioContext;
        if (AC) audio.ctx = new AC();
      }
      if (audio.ctx && audio.ctx.state === 'suspended') audio.ctx.resume();
      audio.unlocked = true;
    } catch (e) { audio.unlocked = false; }
  }
  function beep(freq, at, dur, type, level) {
    try {
      var ctx = audio.ctx;
      var osc = ctx.createOscillator();
      var gain = ctx.createGain();
      osc.type = type || 'sine';
      osc.frequency.value = freq;
      gain.gain.setValueAtTime(0.0001, at);
      gain.gain.exponentialRampToValueAtTime(level || 0.06, at + 0.012);
      gain.gain.exponentialRampToValueAtTime(0.0001, at + dur);
      osc.connect(gain); gain.connect(ctx.destination);
      osc.start(at); osc.stop(at + dur + 0.02);
    } catch (e) { }
  }
  function playSound(kind) {
    if (!soundEnabled() || !audio.unlocked || !audio.ctx) return;
    try {
      var t = audio.ctx.currentTime;
      if (kind === 'dart') { beep(880, t, 0.07, 'sine', 0.05); }
      else if (kind === 'pending') { beep(440, t, 0.06, 'sine', 0.04); }
      else if (kind === 'score') { beep(660, t, 0.06, 'sine', 0.04); }
      else if (kind === 'bust') { beep(170, t, 0.24, 'sawtooth', 0.06); }
      else if (kind === 'leg') { beep(523, t, 0.08); beep(659, t + 0.09, 0.08); beep(784, t + 0.18, 0.13); }
      else if (kind === 'checkout') { beep(659, t, 0.09); beep(880, t + 0.1, 0.15); }
      else if (kind === 'win') { beep(523, t, 0.1); beep(659, t + 0.11, 0.1); beep(784, t + 0.22, 0.1); beep(1047, t + 0.33, 0.22); }
    } catch (e) { }
  }

  // ---------------------------------------------------------------- voice caller
  function voiceCallerEnabled() { return hostInfo().voiceCaller === true; }
  function speak(text) {
    if (!voiceCallerEnabled() || !text) return;
    try {
      if (!window.speechSynthesis || typeof SpeechSynthesisUtterance === 'undefined') return;
      var u = new SpeechSynthesisUtterance(text);
      u.lang = 'en-GB'; u.rate = 0.95; u.pitch = 1;
      window.speechSynthesis.speak(u);
    } catch (e) { }
  }

  // ---------------------------------------------------------------- theme, accent, density
  function applyVisuals(host) {
    var h = host || hostInfo();
    var root = document.documentElement;
    var theme = C.THEMES.indexOf(h.theme) >= 0 ? h.theme : (localStorage.getItem('dl_theme') || 'dark');
    var accent = C.ACCENTS[h.accent] ? h.accent : (localStorage.getItem('dl_accent') || 'red');
    var density = C.DENSITIES.indexOf(h.density) >= 0 ? h.density : (localStorage.getItem('dl_density') || 'comfortable');
    var resolved = theme;
    if (theme === 'system') {
      try { resolved = window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark'; } catch (e) { resolved = 'dark'; }
    }
    root.setAttribute('data-theme', resolved);
    root.setAttribute('data-accent', accent);
    root.setAttribute('data-density', density);
    root.setAttribute('data-anim', h.animationsEnabled === false ? 'off' : 'on');
    try {
      localStorage.setItem('dl_theme', theme);
      localStorage.setItem('dl_accent', accent);
      localStorage.setItem('dl_density', density);
    } catch (e) { }
    var meta = document.querySelector('meta[name="theme-color"]');
    if (meta) meta.setAttribute('content', resolved === 'light' ? '#f3f4f6' : '#111214');
    syncSettingsUi(h);
  }

  function markActive(list, attr, value) {
    if (!list) return;
    Array.prototype.forEach.call(list.querySelectorAll('[' + attr + ']'), function (el) {
      el.classList.toggle('active', el.getAttribute(attr) === value);
    });
  }
  function setIfIdle(id, value) {
    var el = $(id);
    if (el && document.activeElement !== el) el.value = value;
  }
  function syncSettingsUi(h) {
    var host = h || {};
    markActive($('setThemeGroup'), 'data-value', C.THEMES.indexOf(host.theme) >= 0 ? host.theme : (localStorage.getItem('dl_theme') || 'dark'));
    markActive($('setAccentGroup'), 'data-value', C.ACCENTS[host.accent] ? host.accent : (localStorage.getItem('dl_accent') || 'red'));
    var dens = C.DENSITIES.indexOf(host.density) >= 0 ? host.density : (localStorage.getItem('dl_density') || 'comfortable');
    var densBtns = document.querySelectorAll('[data-action="set-density"]');
    Array.prototype.forEach.call(densBtns, function (b) { b.classList.toggle('active', b.getAttribute('data-value') === dens); });
    if ($('setSound')) $('setSound').checked = host.soundEnabled !== false;
    if ($('setVoiceCaller') && document.activeElement !== $('setVoiceCaller')) $('setVoiceCaller').checked = host.voiceCaller === true;
    if ($('setFavouriteDouble') && document.activeElement !== $('setFavouriteDouble')) $('setFavouriteDouble').value = String(Number(host.favouriteDouble) || 0);
    if ($('setAnimations')) $('setAnimations').checked = host.animationsEnabled !== false;
    if ($('setStoreEval')) $('setStoreEval').checked = host.storeEvaluations !== false;
    if (!host || Object.keys(host).length === 0) return;
    if ($('setShowGuide') && document.activeElement !== $('setShowGuide')) $('setShowGuide').checked = host.showGuide !== false;
    if ($('setAutoDetect') && document.activeElement !== $('setAutoDetect')) $('setAutoDetect').checked = host.autoDetect !== false;
    setIfIdle('setCameraLens', host.cameraLens === 'front' ? 'front' : 'back');
    setIfIdle('setWidth', String(host.processingWidth || 640));
    var sens = Math.round((Number(host.scannerSensitivity) || 1) * 100);
    setIfIdle('setSensitivity', String(sens)); if ($('setSensitivityVal')) $('setSensitivityVal').textContent = sens + ' %';
    var conf = Math.round((Number(host.acceptConfidence) || 0.7) * 100);
    setIfIdle('setConfidence', String(conf)); if ($('setConfidenceVal')) $('setConfidenceVal').textContent = conf + ' %';
    var guard = Number(host.boundaryGuardMm) || 2.5;
    setIfIdle('setGuard', String(guard)); if ($('setGuardVal')) $('setGuardVal').textContent = guard.toFixed(1) + ' mm';
    var shift = Math.round((Number(host.cameraShiftThreshold) || 0.92) * 100);
    setIfIdle('setShift', String(shift)); if ($('setShiftVal')) $('setShiftVal').textContent = shift + ' %';
    setIfIdle('setHostName', host.name || host.hostName || '');
    setIfIdle('setGuestPerm', host.guestPermission === 'view' ? 'view' : 'control');
    setIfIdle('netGuestPerm', host.guestPermission === 'view' ? 'view' : 'control');
    if ($('joinName') && document.activeElement !== $('joinName') && !$('joinName').value) $('joinName').value = me.name;
    renderAdminState();
  }
  function renderAdminState() {
    var h = hostInfo();
    var admin = isAdmin();
    if ($('adminState')) $('adminState').textContent = admin ? 'Admin unlocked' : 'Guest';
    if ($('adminHint')) {
      $('adminHint').textContent = h.adminPinSet === true
        ? (admin ? 'Admin rights are active on this device. Leave admin to return to guest permissions.' : 'A PIN is set on the host. Enter it to change scanner, calibration and host settings.')
        : 'No PIN is set on the host: every device can control scoring and settings. Set a PIN in Settings to restrict admin actions.';
    }
    if ($('chipRole')) {
      var role = admin ? 'admin' : 'guest';
      $('chipRole').className = 'chip ' + (admin ? 'ok' : 'info');
      $('chipRole').textContent = admin ? 'admin' : 'guest \u00b7 ' + (h.guestPermission === 'view' ? 'view only' : 'can score');
    }
    if ($('btnAdmin')) $('btnAdmin').textContent = admin ? 'Admin: on' : 'Admin';
    if ($('adminForm')) {
      var input = $('adminPinInput');
      if (input) input.disabled = admin || h.adminPinSet !== true;
    }
  }

  // ---------------------------------------------------------------- API and websocket
  function authHeaders(extra) {
    var h = extra || {};
    if (me.token) h['X-DartLens-Token'] = me.token;
    return h;
  }
  function api(method, path, body) {
    var opts = { method: method, headers: authHeaders(body ? { 'Content-Type': 'application/json' } : {}) };
    if (body) opts.body = JSON.stringify(body);
    return fetch(path, opts).then(function (r) {
      return r.text().then(function (txt) {
        var j = null;
        try { j = JSON.parse(txt); } catch (e) { j = { error: txt ? txt.slice(0, 200) : ('HTTP ' + r.status) }; }
        return { ok: r.ok && !(j && j.ok === false), status: r.status, json: j || {} };
      });
    }).catch(function (e) { return { ok: false, status: 0, json: { error: 'Network error: ' + String(e && e.message ? e.message : e) } }; });
  }
  function apiMessage(res, fallback) {
    var j = (res && res.json) || {};
    return j.message || j.error || fallback || 'Done';
  }
  function postAction(path, body, okFallback) {
    return api('POST', path, body || {}).then(function (res) {
      var msg = apiMessage(res, okFallback);
      var failed = !res.ok;
      toast(msg, failed ? 'err' : 'ok');
      if (!failed) onCommandDone(path);
      return res;
    });
  }
  function onCommandDone(path) {
    if (/calibrate|calibrations/.test(path)) { ui.calLoaded = false; if (ui.activeTab === 'calibration') loadCalibrations(); }
    if (/game\/new|game\/rematch|resume/.test(path)) { scheduleDashboardReload(); }
    if (/game\/end|game\/undo|game\/redo|game\/correct|game\/throw/.test(path)) { if (ui.activeTab === 'history') loadHistory(); }
    if (/restore/.test(path)) { ui.statsData = null; ui.calLoaded = false; ui.dashData.loadedAt = 0; ui.benchLoadedAt = 0; loadDashboardData(); if (ui.activeTab === 'calibration') loadCalibrations(); if (ui.activeTab === 'history') loadHistory(); }
    if (/settings/.test(path)) { /* state broadcast follows */ }
  }
  function sendCmd(cmd, extra) {
    if (!wsConnected || !ws || ws.readyState !== 1) { toast('Not connected to the host. Reconnecting...', 'err'); return false; }
    var msg = { cmd: cmd, token: me.token || undefined };
    if (extra) for (var k in extra) msg[k] = extra[k];
    try { ws.send(JSON.stringify(msg)); return true; } catch (e) { toast('Could not send the command', 'err'); return false; }
  }

  function setConnUi(online, reason) {
    var chipEl = $('chipConn');
    if (chipEl) {
      chipEl.className = 'chip ' + (online ? 'ok' : 'bad');
      chipEl.innerHTML = '<span class="dot"></span><span id="connText">' + (online ? 'live' : 'offline') + '</span>';
    }
    if (online) { hideBanner(); }
    else {
      var q = $('chipQuality'); if (q) { q.className = 'chip'; q.textContent = '-- ms'; }
      rtt = null;
      if (reason) showBanner('warn', reason + '. Trying to reconnect...');
    }
  }
  function showBanner(kind, text) {
    var b = $('connBanner');
    if (!b) return;
    b.className = 'conn-banner' + (kind === 'bad' ? ' bad' : '') + (kind === 'error' ? ' bad' : '');
    b.textContent = text;
    b.classList.remove('hidden');
  }
  function hideBanner() { var b = $('connBanner'); if (b) b.classList.add('hidden'); }

  function updateQualityChip() {
    var q = C.connectionQuality(wsConnected ? rtt : null);
    var el = $('chipQuality');
    if (el) {
      var kind = q.key === 'excellent' || q.key === 'good' ? 'ok' : q.key === 'fair' ? 'warn' : q.key === 'poor' ? 'bad' : '';
      el.className = 'chip ' + kind;
      el.textContent = wsConnected && rtt != null ? Math.round(rtt) + ' ms \u00b7 ' + q.label : (wsConnected ? 'measuring...' : 'offline');
    }
  }
  function sendPing() {
    if (wsConnected && ws && ws.readyState === 1) {
      try { ws.send(JSON.stringify({ cmd: 'ping', t: performance.now() })); } catch (e) { }
    }
  }
  function startPing() {
    if (pingTimer) clearInterval(pingTimer);
    sendPing();
    setTimeout(sendPing, 350);
    pingTimer = setInterval(sendPing, 2500);
  }
  function stopPing() { if (pingTimer) { clearInterval(pingTimer); pingTimer = null; } }

  function connect() {
    if (ws && (ws.readyState === 0 || ws.readyState === 1)) return;
    var proto = location.protocol === 'https:' ? 'wss' : 'ws';
    var sock;
    try { sock = new WebSocket(proto + '://' + location.host + '/ws'); }
    catch (e) { scheduleReconnect('Could not open a connection to the host'); return; }
    ws = sock;
    sock.onopen = function () {
      if (ws !== sock) return;
      wsConnected = true; wsRetry = 0; wsRetryAt = 0;
      try { sock.send(JSON.stringify({ cmd: 'hello', name: me.name, token: me.token || undefined })); } catch (e) { }
      setConnUi(true);
      updateQualityChip();
      startPing();
      refreshStatusFallback();
    };
    sock.onmessage = function (ev) {
      var msg;
      try { msg = JSON.parse(ev.data); } catch (e) { return; }
      handleWsMessage(msg);
    };
    sock.onclose = function () {
      if (ws !== sock) return;
      wsConnected = false; stopPing();
      setConnUi(false, 'Connection lost');
      updateQualityChip();
      renderNetwork();
      scheduleReconnect('Connection to the host was closed');
    };
    sock.onerror = function () { try { sock.close(); } catch (e) { } };
  }
  function scheduleReconnect(reason) {
    if (wsRetryAt) return;
    wsRetry = Math.min(wsRetry + 1, 4);
    var delay = Math.min(1000 * Math.pow(2, wsRetry - 1), 8000);
    wsRetryAt = Date.now() + delay;
    showBanner('warn', reason + '. Reconnecting in ' + Math.round(delay / 1000) + ' s (attempt ' + wsRetry + ' of 4).');
    var chipEl = $('chipConn');
    if (chipEl) { chipEl.className = 'chip bad'; chipEl.innerHTML = '<span class="dot"></span><span id="connText">reconnecting</span>'; }
    if (ui.activeTab === 'network') renderNetwork();
    setTimeout(function () { wsRetryAt = 0; connect(); }, delay);
  }
  function refreshStatusFallback() {
    api('GET', '/api/status').then(function (res) { if (res.ok && res.json && res.json.scan && !S) onState(res.json); });
  }

  function handleWsMessage(msg) {
    if (!msg || typeof msg !== 'object') return;
    if (msg.type === 'state') { onState(msg); return; }
    if (msg.type === 'pong') {
      if (typeof msg.t === 'number') {
        var sample = performance.now() - msg.t;
        if (isFinite(sample) && sample >= 0) { rtt = sample; updateQualityChip(); if (ui.activeTab === 'network') renderNetwork(); }
      }
      return;
    }
    if (msg.type === 'result') {
      if (msg.message) toast(msg.message, isErrorText(msg.message) ? 'err' : 'ok');
      if (msg.cmd) onCommandDone(String(msg.cmd));
    }
  }

  // ---------------------------------------------------------------- state handling
  function onState(st) {
    var prev = S;
    S = st;
    applyHostHeader(st);
    applyVisuals(st.host || {});
    syncDashPrefsFromHost(st.host || {});
    trackEvents(st);
    runFeedback(prev, st);
    if (!hadState) { hadState = true; onEnterTab(ui.activeTab); }
    updatePreviewsForState();
    renderActive();
  }
  var hadState = false;

  function applyHostHeader(st) {
    if (!st) return;
    var sc = st.scan || {};
    var cs = $('chipScan');
    if (cs) {
      if (sc.scanning) { cs.className = 'chip ok'; cs.textContent = 'scanning ' + C.formatNum(sc.fps, 1) + ' fps'; }
      else { cs.className = 'chip'; cs.textContent = 'camera off'; }
    }
    var cc = $('chipCal');
    if (cc) {
      if (sc.calibrated) {
        var low = (Number(sc.calibrationQuality) || 0) < 0.55;
        cc.className = 'chip ' + (low ? 'warn' : 'ok');
        cc.textContent = 'calibrated ' + C.formatPct(sc.calibrationQuality);
      } else { cc.className = 'chip warn'; cc.textContent = 'not calibrated'; }
    }
    renderAdminState();
  }

  function trackEvents(st) {
    var sc = st.scan || {};
    if (sc.lastEvent && sc.lastEvent !== lastScanEvent) {
      lastScanEvent = sc.lastEvent;
      ui.eventLog.unshift({ t: Date.now(), text: lastScanEvent });
      if (ui.eventLog.length > 30) ui.eventLog.pop();
    }
  }

  function runFeedback(prev, next) {
    var psc = (prev && prev.scan) || {};
    var nsc = next.scan || {};
    var prevIds = {};
    (psc.activeDarts || []).forEach(function (d) { prevIds[d.id] = 1; });
    var newDarts = (nsc.activeDarts || []).filter(function (d) { return !prevIds[d.id]; });
    if (newDarts.length) playSound('dart');
    if ((nsc.pending || []).length > (psc.pending || []).length) playSound('pending');
    var pg = prev && prev.game, ng = next.game;
    if (pg && ng && pg.id === ng.id) {
      if (ng.lastEvent && ng.lastEvent !== pg.lastEvent) {
        var ev = ng.lastEvent;
        if (ev === 'BUST') playSound('bust');
        else if (ev === 'CHECKOUT' || ev === 'WIN') playSound(ng.finished ? 'win' : 'checkout');
        else if (ev === 'LEG' || ev === 'SET') playSound('leg');
      } else if ((ng.throws || []).length > (pg.throws || []).length) {
        playSound('score');
      }
    }
    // Voice caller: say each newly completed turn once (human and bot).
    if (ng && ng.lastTurn) {
      var turnKey = ng.id + ':' + ng.lastTurn.index;
      if (pg && pg.id === ng.id && ui.lastSpokenTurn !== turnKey) speak(C.callerLine(ng.lastTurn));
      ui.lastSpokenTurn = turnKey;
    } else if (ng) {
      ui.lastSpokenTurn = null;
    }
  }

  // ---------------------------------------------------------------- previews and overlay
  function mountPreview(key, container, opts) {
    if (!container) return;
    opts = opts || {};
    var old = ui.previews[key];
    if (old && old.url) { try { URL.revokeObjectURL(old.url); } catch (e) { } }
    container.innerHTML =
      '<div class="preview' + (opts.clickable ? ' clickable' : '') + '" data-preview-wrap="' + key + '">' +
      '<img alt="Live camera preview" data-preview-img="' + key + '">' +
      '<canvas data-preview-canvas="' + key + '"></canvas>' +
      '<div class="preview-empty" data-preview-empty="' + key + '">Camera is off. Start the scanner on the phone.</div>' +
      '<span class="preview-badge" data-preview-badge="' + key + '">waiting for frames</span>' +
      (opts.clickable ? '' : '<span class="preview-badge guide" data-preview-guide="' + key + '">camera off</span>') +
      '</div>';
    var wrapEl = container.querySelector('[data-preview-wrap]');
    ui.previews[key] = {
      key: key, container: container, node: wrapEl, wrap: wrapEl, img: container.querySelector('img'),
      canvas: container.querySelector('canvas'), empty: container.querySelector('[data-preview-empty]'),
      badge: container.querySelector('[data-preview-badge]'), guide: container.querySelector('[data-preview-guide]'),
      url: null, hasFrame: false, clickable: !!opts.clickable
    };
    if (opts.clickable) wrapEl.addEventListener('click', function (ev) { onCalPreviewClick(ev); drawOverlay(key); });
    resizeOverlay(key);
  }
  function previewVisible(key) {
    if (key === 'dash') return ui.activeTab === 'dashboard';
    if (key === 'live') return ui.activeTab === 'live';
    if (key === 'cal') return ui.activeTab === 'calibration';
    return false;
  }
  function resizeOverlay(key) {
    var p = ui.previews[key];
    if (!p || !p.canvas) return;
    var dpr = window.devicePixelRatio || 1;
    var cw = p.wrap.clientWidth || 0, ch = p.wrap.clientHeight || 0;
    if (cw < 2 || ch < 2) return;
    var tw = Math.round(cw * dpr), th = Math.round(ch * dpr);
    if (p.canvas.width !== tw || p.canvas.height !== th) { p.canvas.width = tw; p.canvas.height = th; }
  }
  function updatePreviewsForState() {
    var sc = (S && S.scan) || {};
    Object.keys(ui.previews).forEach(function (key) {
      var p = ui.previews[key];
      if (!p) return;
      if (p.empty) {
        if (!sc.scanning) {
          p.empty.textContent = 'Camera is off. Start the scanner on the phone to see the live preview.';
          p.empty.classList.remove('hidden');
        } else if (!p.hasFrame) {
          p.empty.textContent = 'Waiting for camera frames...';
          p.empty.classList.remove('hidden');
        } else p.empty.classList.add('hidden');
      }
      if (p.badge) {
        p.badge.textContent = sc.scanning ? ('live \u00b7 ' + C.formatNum(sc.fps, 1) + ' fps') : 'camera off';
        p.badge.className = 'preview-badge ' + (sc.scanning ? 'ok' : '');
      }
      if (p.guide) {
        p.guide.textContent = sc.scanning ? (sc.guideMessage || '') : 'camera off';
        p.guide.className = 'preview-badge guide ' + (!sc.scanning ? '' : sc.guideOk ? 'ok' : 'bad');
      }
      drawOverlay(key);
    });
  }
  function pollSnapshots() {
    var sc = (S && S.scan) || {};
    if (!sc.scanning) return;
    var keys = Object.keys(ui.previews).filter(previewVisible);
    if (!keys.length || snapBusy) return;
    snapBusy = true;
    fetch('/api/snapshot.jpg?t=' + Date.now(), { cache: 'no-store' })
      .then(function (r) { if (!r.ok) throw new Error('no frame'); return r.blob(); })
      .then(function (blob) {
        keys.forEach(function (key) {
          var p = ui.previews[key];
          if (!p) return;
          var url = URL.createObjectURL(blob);
          var im = new Image();
          im.onload = function () {
            if (p.url) { try { URL.revokeObjectURL(p.url); } catch (e) { } }
            p.url = url; p.img.src = url; p.hasFrame = true;
            if (p.empty) p.empty.classList.add('hidden');
            drawOverlay(key);
          };
          im.onerror = function () { try { URL.revokeObjectURL(url); } catch (e) { } };
          im.src = url;
        });
      })
      .catch(function () { })
      .then(function () { snapBusy = false; });
  }

  function drawOverlay(key) {
    var p = ui.previews[key];
    if (!p || !p.canvas) return;
    resizeOverlay(key);
    var dpr = window.devicePixelRatio || 1;
    var ctx = p.canvas.getContext('2d');
    var W = p.canvas.width / dpr, H = p.canvas.height / dpr;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, W, H);
    if (!S || !S.scan || W < 2 || H < 2) return;
    var sc = S.scan;
    var accent = cssVar('--accent') || '#e5484d';
    var warn = cssVar('--warn') || '#e8a33d';
    var bad = cssVar('--bad') || '#e5484d';
    var info = cssVar('--info') || '#5b9cf6';

    // Auto-fitted guide ring: follows the detected board wherever it is in the view.
    if (sc.scanning && hostInfo().showGuide !== false) {
      var gx = (C.clamp(Number(sc.guideCenterX) || 0.5, 0, 1)) * W;
      var gy = (C.clamp(Number(sc.guideCenterY) || 0.5, 0, 1)) * H;
      var fitted = sc.guideFitted && Number(sc.guideRadiusX) > 0 && Number(sc.guideRadiusY) > 0;
      var rx = fitted ? Number(sc.guideRadiusX) * W : Math.min(W, H) * 0.36;
      var ry = fitted ? Number(sc.guideRadiusY) * H : rx;
      ctx.save();
      ctx.lineWidth = 3;
      ctx.strokeStyle = sc.guideOk ? accent : bad;
      ctx.globalAlpha = sc.guideOk ? 0.85 : 0.55 + 0.35 * Math.abs(Math.sin(Date.now() / 520));
      ctx.beginPath();
      if (fitted && ctx.ellipse) ctx.ellipse(gx, gy, rx, ry, 0, 0, Math.PI * 2); else ctx.arc(gx, gy, rx, 0, Math.PI * 2);
      ctx.stroke();
      ctx.restore();
    }

    // Calibration candidate outline.
    var cand = sc.calCandidate;
    if (cand) {
      var oc = cand.acceptable ? accent : warn;
      function poly(list, color, width, dash) {
        if (!list || !list.length) return;
        ctx.save();
        ctx.strokeStyle = color; ctx.lineWidth = width;
        if (dash) ctx.setLineDash(dash);
        ctx.beginPath();
        list.forEach(function (pt, i) {
          var x = pt[0] * W, y = pt[1] * H;
          if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
        });
        ctx.closePath(); ctx.stroke();
        ctx.restore();
      }
      poly(cand.boardOutline, 'rgba(255,255,255,0.62)', 1.4);
      poly(cand.outline, oc, 2.6);
      if (cand.center && cand.top20) {
        var cxx = cand.center[0] * W, cyy = cand.center[1] * H, tx = cand.top20[0] * W, ty = cand.top20[1] * H;
        ctx.save();
        ctx.strokeStyle = oc; ctx.lineWidth = 2;
        ctx.beginPath(); ctx.moveTo(cxx, cyy); ctx.lineTo(tx, ty); ctx.stroke();
        ctx.beginPath(); ctx.arc(cxx, cyy, 4.5, 0, Math.PI * 2); ctx.stroke();
        ctx.beginPath(); ctx.arc(tx, ty, 6.5, 0, Math.PI * 2); ctx.stroke();
        ctx.fillStyle = '#ffffff'; ctx.font = '600 13px -apple-system, Segoe UI, Roboto, sans-serif';
        ctx.fillText('20', tx + 9, ty + 5);
        ctx.restore();
      }
    }

    // Manual calibration points on the calibration preview.
    if (key === 'cal' && ui.calPoints.length) {
      ctx.save();
      ctx.font = '600 11px -apple-system, Segoe UI, Roboto, sans-serif';
      var names = ['bull', 'D20', 'D6', 'D3', 'D11'];
      ui.calPoints.forEach(function (pt, i) {
        var x = pt.x * W, y = pt.y * H;
        ctx.strokeStyle = warn; ctx.lineWidth = 2;
        ctx.beginPath(); ctx.arc(x, y, 7, 0, Math.PI * 2); ctx.stroke();
        ctx.fillStyle = warn;
        ctx.beginPath(); ctx.arc(x, y, 2.5, 0, Math.PI * 2); ctx.fill();
        ctx.fillStyle = '#ffffff';
        ctx.fillText((i + 1) + ' ' + names[i], x + 10, y - 8);
      });
      ctx.restore();
    }

    // Darts (active + pending).
    var all = (sc.activeDarts || []).concat(sc.pending || []);
    ctx.save();
    ctx.font = '650 11.5px -apple-system, Segoe UI, Roboto, sans-serif';
    all.forEach(function (d) {
      var tx = (Number(d.tipNormX) || 0) * W, ty = (Number(d.tipNormY) || 0) * H;
      var fx = (Number(d.flightNormX) || 0) * W, fy = (Number(d.flightNormY) || 0) * H;
      var color = d.autoAccepted ? accent : d.recovered ? info : warn;
      ctx.strokeStyle = color; ctx.lineWidth = 2;
      ctx.beginPath(); ctx.moveTo(fx, fy); ctx.lineTo(tx, ty); ctx.stroke();
      ctx.beginPath(); ctx.arc(tx, ty, 6, 0, Math.PI * 2); ctx.stroke();
      ctx.fillStyle = color;
      ctx.beginPath(); ctx.arc(tx, ty, 2, 0, Math.PI * 2); ctx.fill();
      ctx.lineWidth = 1.2;
      ctx.beginPath(); ctx.moveTo(tx - 9, ty); ctx.lineTo(tx + 9, ty); ctx.moveTo(tx, ty - 9); ctx.lineTo(tx, ty + 9); ctx.stroke();
      var label = String(d.label || '') + ' ' + Math.round((Number(d.confidence) || 0) * 100) + '%';
      var tw = ctx.measureText(label).width + 12;
      var bx = Math.min(Math.max(tx + 10, 2), W - tw - 2), by = Math.max(ty - 24, 2);
      ctx.fillStyle = 'rgba(10,11,13,0.82)';
      if (ctx.roundRect) { ctx.beginPath(); ctx.roundRect(bx, by, tw, 18, 5); ctx.fill(); }
      else ctx.fillRect(bx, by, tw, 18);
      ctx.fillStyle = '#ffffff';
      ctx.fillText(label, bx + 6, by + 13);
    });
    ctx.restore();
  }

  function setPreviewsEmpty() { updatePreviewsForState(); }

  // ---------------------------------------------------------------- charts
  function prepCanvas(canvas) {
    var dpr = window.devicePixelRatio || 1;
    var w = canvas.clientWidth || (canvas.parentNode && canvas.parentNode.clientWidth) || 320;
    var h = canvas.clientHeight || 180;
    var tw = Math.max(2, Math.round(w * dpr)), th = Math.max(2, Math.round(h * dpr));
    if (canvas.width !== tw || canvas.height !== th) { canvas.width = tw; canvas.height = th; }
    var ctx = canvas.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    return { ctx: ctx, w: w, h: h };
  }
  function drawLineChart(canvas, points, opts) {
    opts = opts || {};
    var c = prepCanvas(canvas);
    var ctx = c.ctx, w = c.w, h = c.h;
    var muted = cssVar('--muted') || '#9aa1ab';
    var line = cssVar('--line') || '#2a2e34';
    var accent = opts.color || cssVar('--accent') || '#e5484d';
    var vals = (points || []).filter(function (v) { return typeof v === 'number' && isFinite(v); });
    if (vals.length < 2) {
      ctx.strokeStyle = line; ctx.lineWidth = 1;
      ctx.beginPath(); ctx.moveTo(8, h - 12); ctx.lineTo(w - 8, h - 12); ctx.stroke();
      ctx.fillStyle = muted; ctx.font = '12px -apple-system, Segoe UI, Roboto, sans-serif'; ctx.textAlign = 'center';
      ctx.fillText(vals.length === 1 ? 'One recorded match so far' : 'Not enough history yet', w / 2, h / 2);
      ctx.textAlign = 'left';
      return;
    }
    var min = opts.min != null ? opts.min : Math.min.apply(null, vals);
    var max = opts.max != null ? opts.max : Math.max.apply(null, vals);
    if (opts.min == null && opts.max == null) {
      var pad = Math.max(1, (max - min) * 0.18);
      min -= pad; max += pad;
    }
    if (max <= min) max = min + 1;
    var padL = 34, padR = 10, padT = 10, padB = 20;
    var iw = Math.max(10, w - padL - padR), ih = Math.max(10, h - padT - padB);
    function px(i) { return padL + (vals.length === 1 ? iw / 2 : i * iw / (vals.length - 1)); }
    function py(v) { return padT + ih - ((v - min) / (max - min)) * ih; }
    ctx.strokeStyle = line; ctx.lineWidth = 1;
    ctx.fillStyle = muted; ctx.font = '10.5px -apple-system, Segoe UI, Roboto, sans-serif';
    for (var g = 0; g <= 3; g++) {
      var gy = padT + ih * g / 3;
      ctx.beginPath(); ctx.moveTo(padL, gy); ctx.lineTo(w - padR, gy); ctx.stroke();
      var gv = max - (max - min) * g / 3;
      ctx.fillText(gv.toFixed(Math.abs(max - min) < 12 ? 1 : 0), 2, gy + 3);
    }
    ctx.beginPath();
    vals.forEach(function (v, i) { var x = px(i), y = py(v); if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y); });
    ctx.strokeStyle = accent; ctx.lineWidth = 2; ctx.lineJoin = 'round'; ctx.stroke();
    if (opts.fill !== false) {
      ctx.lineTo(px(vals.length - 1), padT + ih); ctx.lineTo(px(0), padT + ih); ctx.closePath();
      ctx.save(); ctx.globalAlpha = 0.12; ctx.fillStyle = accent; ctx.fill(); ctx.restore();
    }
    if (vals.length <= 28) {
      vals.forEach(function (v, i) {
        ctx.beginPath(); ctx.arc(px(i), py(v), 2.2, 0, Math.PI * 2);
        ctx.fillStyle = accent; ctx.fill();
      });
    }
    if (opts.labels && opts.labels.length >= vals.length) {
      ctx.fillStyle = muted;
      ctx.fillText(String(opts.labels[0]), padL, h - 4);
      ctx.textAlign = 'right';
      ctx.fillText(String(opts.labels[vals.length - 1]), w - padR, h - 4);
      ctx.textAlign = 'left';
    }
  }
  function drawSparkline(canvas, points) {
    var c = prepCanvas(canvas);
    var ctx = c.ctx, w = c.w, h = c.h;
    var vals = (points || []).filter(function (v) { return typeof v === 'number' && isFinite(v); });
    var accent = cssVar('--accent') || '#e5484d';
    var line = cssVar('--line') || '#2a2e34';
    if (vals.length < 2) {
      ctx.strokeStyle = line; ctx.lineWidth = 1; ctx.beginPath(); ctx.moveTo(0, h - 4); ctx.lineTo(w, h - 4); ctx.stroke();
      return;
    }
    var min = Math.min.apply(null, vals), max = Math.max.apply(null, vals);
    if (max <= min) { max = min + 1; }
    var pad = 4;
    ctx.beginPath();
    vals.forEach(function (v, i) {
      var x = pad + i * (w - pad * 2) / (vals.length - 1);
      var y = h - pad - ((v - min) / (max - min)) * (h - pad * 2);
      if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y);
    });
    ctx.strokeStyle = accent; ctx.lineWidth = 1.8; ctx.lineJoin = 'round'; ctx.stroke();
  }

  // ---------------------------------------------------------------- modal
  function openModal(html) {
    $('modalRoot').innerHTML = '<div class="modal-back" data-action="modal-close"><div class="modal">' + html + '</div></div>';
  }
  function closeModal() { $('modalRoot').innerHTML = ''; ui.pickCb = null; ui.confirmCb = null; }
  function confirmModal(title, text, onConfirm) {
    ui.confirmCb = onConfirm;
    openModal('<h3>' + esc(title) + '</h3><p class="small">' + esc(text) + '</p><div class="modal-actions"><button type="button" class="btn" data-action="modal-close">Cancel</button><button type="button" class="btn danger" data-action="confirm-yes">Confirm</button></div>');
  }
  function segmentPicker(title, currentLabel, cb) {
    ui.pickCb = cb;
    var labels = C.segmentLabels();
    var html = '<h3>' + esc(title) + '</h3>' + (currentLabel ? '<p class="small muted">Current: <b>' + esc(currentLabel) + '</b></p>' : '') + '<div class="seg-grid">';
    labels.forEach(function (l) { html += '<button type="button" class="btn" data-action="seg-pick" data-seg="' + l + '">' + l + '</button>'; });
    html += '</div><div class="modal-actions"><button type="button" class="btn" data-action="modal-close">Cancel</button></div>';
    openModal(html);
  }
  function adminModal() {
    if (isAdmin()) {
      confirmModal('Leave admin?', 'This device returns to guest permissions until the PIN is entered again.', function () { leaveAdmin(); });
      return;
    }
    openModal('<h3>Admin access</h3><p class="small">Enter the host PIN to unlock scanner, calibration and host settings on this device.</p>' +
      '<form data-form="admin" autocomplete="off" class="mt10"><label class="field"><span>Admin PIN</span><input type="password" inputmode="numeric" name="pin" maxlength="8" autocomplete="off"></label>' +
      '<div class="modal-actions"><button type="button" class="btn" data-action="modal-close">Cancel</button><button type="submit" class="btn primary">Unlock</button></div></form>');
  }
  function leaveAdmin() {
    me.token = null; me.role = null;
    try { localStorage.removeItem('dl_token'); localStorage.removeItem('dl_role'); } catch (e) { }
    renderAdminState();
    toast('Admin rights removed on this device', 'ok');
    if (wsConnected && ws && ws.readyState === 1) { try { ws.send(JSON.stringify({ cmd: 'hello', name: me.name })); } catch (e) { } }
    if (ui.activeTab === 'network') renderNetwork();
  }
  function loginWithPin(pin) {
    api('POST', '/api/auth', { pin: pin }).then(function (res) {
      if (res.ok && res.json && res.json.ok !== false && res.json.token) {
        me.token = res.json.token;
        me.role = res.json.role || 'admin';
        try { localStorage.setItem('dl_token', me.token); localStorage.setItem('dl_role', me.role); } catch (e) { }
        renderAdminState();
        toast('Admin unlocked', 'ok');
        closeModal();
        if (wsConnected && ws && ws.readyState === 1) { try { ws.send(JSON.stringify({ cmd: 'hello', name: me.name, token: me.token })); } catch (e) { } }
        if (ui.activeTab === 'network') renderNetwork();
      } else {
        toast((res.json && res.json.error) || 'Wrong PIN', 'err');
      }
    });
  }

  // ---------------------------------------------------------------- router
  var TITLES = {
    dashboard: ['Dashboard', 'Match night overview'],
    live: ['Live scanner', 'Camera preview, detected darts and quick scoring'],
    game: ['Game', 'Scoreboard, manual scoring and match controls'],
    stats: ['Statistics', 'Career numbers from recorded matches'],
    history: ['History', 'Saved matches and reviewed darts'],
    calibration: ['Calibration', 'Board calibration wizard and profiles'],
    network: ['Network', 'Lobby, devices and permissions'],
    diagnostics: ['Diagnostics', 'Scanner health, performance and self-test'],
    benchmark: ['Benchmark', 'Measured pipeline accuracy on synthetic frames'],
    settings: ['Settings', 'Appearance, camera, privacy and host options']
  };
  function switchTab(name) {
    if (!TITLES[name]) name = 'dashboard';
    ui.activeTab = name;
    Array.prototype.forEach.call(document.querySelectorAll('.nav-btn'), function (b) {
      b.classList.toggle('active', b.getAttribute('data-tab') === name);
    });
    Array.prototype.forEach.call(document.querySelectorAll('.screen'), function (s) {
      s.classList.toggle('hidden', s.getAttribute('data-screen') !== name);
    });
    var t = TITLES[name];
    if ($('pageTitle')) $('pageTitle').textContent = t[0];
    if ($('pageSub')) $('pageSub').textContent = t[1];
    try { if (history.replaceState) history.replaceState(null, '', '#' + name); } catch (e) { }
    onEnterTab(name);
    if (S) renderActive();
  }
  function onEnterTab(name) {
    if (name === 'dashboard') { loadDashboardData(); }
    else if (name === 'live') { ensureLivePreview(); renderLive(); }
    else if (name === 'game') { renderGame(); }
    else if (name === 'stats') { loadStats(); }
    else if (name === 'history') { loadHistory(); }
    else if (name === 'calibration') { ensureCalPreview(); loadCalibrations(); renderCalibration(); }
    else if (name === 'network') { renderNetwork(); }
    else if (name === 'diagnostics') { renderDiagnostics(); }
    else if (name === 'benchmark') { loadBenchmark(); }
    else if (name === 'settings') { syncSettingsUi(hostInfo()); }
    setTimeout(function () { Object.keys(ui.previews).forEach(function (k) { if (previewVisible(k)) drawOverlay(k); }); redrawCharts(); }, 30);
  }
  function renderActive() {
    if (!S) return;
    switch (ui.activeTab) {
      case 'dashboard': renderDashboard(); break;
      case 'live': renderLive(); break;
      case 'game': renderGame(); break;
      case 'calibration': renderCalibration(); break;
      case 'network': renderNetwork(); break;
      case 'diagnostics': renderDiagnostics(); break;
      case 'benchmark': if (ui.bench) renderBenchmark(ui.bench); break;
      default: break;
    }
  }
  function redrawCharts() {
    if (ui.activeTab === 'dashboard') drawDashboardSparks();
    else if (ui.activeTab === 'stats') drawStatCharts();
    else if (ui.activeTab === 'diagnostics') drawDiagGraph();
  }
  function debounce(fn, ms) {
    var t = null;
    return function () { var args = arguments, self = this; if (t) clearTimeout(t); t = setTimeout(function () { t = null; fn.apply(self, args); }, ms); };
  }

  // ---------------------------------------------------------------- dashboard
  var lastDashPrefsSig = '';
  function loadDashboardPrefs() {
    var o = '', h = '';
    try { o = localStorage.getItem('dl_dash_order') || ''; h = localStorage.getItem('dl_dash_hidden') || ''; } catch (e) { }
    var st = C.widgetState(o, h);
    ui.dashOrder = st.order; ui.dashHidden = st.hidden;
  }
  function syncDashPrefsFromHost(host) {
    if (!host) return;
    var sig = String(host.dashboardWidgets || '') + '|' + String(host.dashboardHidden || '');
    if (sig === '|' || sig === lastDashPrefsSig) return;
    lastDashPrefsSig = sig;
    var st = C.widgetState(host.dashboardWidgets || '', host.dashboardHidden || '');
    ui.dashOrder = st.order; ui.dashHidden = st.hidden;
    try { localStorage.setItem('dl_dash_order', st.order.join(',')); localStorage.setItem('dl_dash_hidden', st.hidden.join(',')); } catch (e) { }
  }
  function saveDashPrefs() {
    var o = ui.dashOrder.join(','), h = ui.dashHidden.join(',');
    lastDashPrefsSig = o + '|' + h;
    try { localStorage.setItem('dl_dash_order', o); localStorage.setItem('dl_dash_hidden', h); } catch (e) { }
    api('POST', '/api/settings', { dashboardWidgets: o, dashboardHidden: h }).then(function (res) {
      if (!res.ok && isAdmin()) toast(apiMessage(res, 'Could not save the dashboard layout'), 'err');
    });
    if (ui.activeTab === 'dashboard') renderDashboard();
  }
  function loadDashboardData() {
    if (!S || ui.dashData.loading) return;
    if (ui.dashData.games && Date.now() - ui.dashData.loadedAt < 5000) return;
    ui.dashData.loading = true;
    Promise.all([api('GET', '/api/games'), api('GET', '/api/stats')]).then(function (rs) {
      ui.dashData.loading = false;
      if (rs[0].ok && Array.isArray(rs[0].json)) ui.dashData.games = rs[0].json;
      if (rs[1].ok && rs[1].json && Array.isArray(rs[1].json.players)) ui.dashData.stats = rs[1].json;
      ui.dashData.loadedAt = Date.now();
      if (ui.activeTab === 'dashboard') renderDashboard();
    });
  }
  function scheduleDashboardReload() {
    ui.dashData.loadedAt = 0;
    if (ui.activeTab === 'dashboard') loadDashboardData();
  }

  function widgetTools(id) {
    return '<button type="button" class="btn xs" data-action="widget-move" data-widget="' + id + '" data-dir="-1" title="Move up" aria-label="Move up">\u2191</button>' +
      '<button type="button" class="btn xs" data-action="widget-move" data-widget="' + id + '" data-dir="1" title="Move down" aria-label="Move down">\u2193</button>' +
      '<button type="button" class="btn xs" data-action="widget-hide" data-widget="' + id + '">Hide</button>';
  }
  function widgetShell(id, title, body, extraClass) {
    var size = C.WIDGET_SIZES[id] || 'md';
    return '<section class="card widget ' + (extraClass || '') + '" data-size="' + size + '" data-widget="' + id + '">' +
      '<div class="widget-head"><span class="widget-title">' + esc(title) + '</span><span class="widget-tools">' + widgetTools(id) + '</span></div>' + body + '</section>';
  }

  function newGameFormHtml(formName, modeDefault) {
    var modeOpts = C.MODES.map(function (m) {
      return '<option value="' + m.id + '"' + (m.id === (modeDefault || 'X01_501') ? ' selected' : '') + '>' + esc(m.label) + '</option>';
    }).join('');
    var drillOpts = C.DRILLS.map(function (d) { return '<option value="' + d.id + '">' + esc(d.label) + '</option>'; }).join('');
    function numOpts(from, to, sel, suffix) {
      var out = '';
      for (var i = from; i <= to; i++) out += '<option value="' + i + '"' + (i === sel ? ' selected' : '') + '>' + i + suffix + '</option>';
      return out;
    }
    return '<form class="quick-form" data-form="' + formName + '" autocomplete="off">' +
      '<div class="qf-row">' +
        '<label class="field"><span>Game mode</span><select name="mode">' + modeOpts + '</select></label>' +
        '<label class="field"><span>Players (comma separated, 1-4)</span><input type="text" name="players" value="Player 1, Player 2" maxlength="80"></label>' +
      '</div>' +
      '<div class="qf-group" data-group="x01">' +
        '<div class="qf-row">' +
          '<label class="field"><span>Finish rule</span><select name="finish"><option value="double">Double out</option><option value="master">Master out (double or triple)</option><option value="any">Straight out (any dart)</option></select></label>' +
          '<div class="two-col">' +
            '<label class="field"><span>Legs to win</span><select name="legs">' + numOpts(1, 7, 1, '') + '</select></label>' +
            '<label class="field"><span>Sets to win</span><select name="sets">' + numOpts(1, 5, 1, '') + '</select></label>' +
          '</div>' +
        '</div>' +
        '<div class="qf-row">' +
          '<label class="field" data-group="custom"><span>Starting score (2-2000)</span><input type="number" name="startScore" min="2" max="2000" value="501"></label>' +
          '<div class="qf-checks"><label class="inline-check"><input type="checkbox" name="doubleIn"> Double in (open on a double)</label></div>' +
        '</div>' +
        '<div class="qf-row">' +
          '<div class="qf-checks"><label class="inline-check"><input type="checkbox" name="botOn"> Play against a bot (DartBot)</label></div>' +
          '<label class="field"><span>Bot level (3-dart average)</span><select name="botAvg">' +
            [40, 50, 60, 70, 80, 90, 100].map(function (a) { return '<option value="' + a + '"' + (a === 60 ? ' selected' : '') + '>' + a + ' avg</option>'; }).join('') +
          '</select></label>' +
        '</div>' +
      '</div>' +
      '<div class="qf-group" data-group="countup"><label class="field"><span>Rounds</span><input type="number" name="countRounds" min="1" max="50" value="8"></label></div>' +
      '<div class="qf-group" data-group="atc">' +
        '<div class="qf-row"><label class="field"><span>Cycles (1-20)</span><input type="number" name="atcRounds" min="1" max="20" value="1"></label>' +
        '<div class="qf-checks"><label class="inline-check"><input type="checkbox" name="atcBull" checked> Bull last</label></div></div>' +
      '</div>' +
      '<div class="qf-group" data-group="practice">' +
        '<div class="qf-row">' +
          '<label class="field"><span>Practice drill</span><select name="drill">' + drillOpts + '</select></label>' +
          '<label class="field" data-group="target"><span>Target (D20 / T20)</span><input type="text" name="target" value="D20" maxlength="4"></label>' +
          '<label class="field"><span>Rounds (1-50)</span><input type="number" name="practiceRounds" min="1" max="50" value="5"></label>' +
        '</div>' +
        '<div class="qf-row"><label class="field" data-group="seed"><span>Random seed</span><input type="number" name="seed" value="1"></label></div>' +
      '</div>' +
      '<div class="qf-group" data-group="checkout"><label class="field"><span>Attempts (1-20)</span><input type="number" name="checkoutRounds" min="1" max="20" value="5"></label></div>' +
      '<div class="qf-group" data-group="bobs"><div class="qf-checks"><label class="inline-check"><input type="checkbox" name="bobBull" checked> Include bull as the last round</label></div></div>' +
      '<div class="row wrap gap8"><button type="submit" class="btn primary">Start match</button><span class="hint" data-role="mode-desc"></span></div>' +
      '</form>';
  }
  function syncNewGameForm(form) {
    if (!form) return;
    var modeEl = form.querySelector('[name="mode"]');
    if (!modeEl) return;
    var mode = modeEl.value;
    var info = C.modeInfo(mode);
    function show(sel, on) { var el = form.querySelector(sel); if (el) el.classList.toggle('hidden', !on); }
    show('[data-group="x01"]', info.isX01);
    show('[data-group="custom"]', mode === 'X01_CUSTOM');
    show('[data-group="countup"]', mode === 'COUNT_UP');
    show('[data-group="atc"]', mode === 'AROUND_THE_CLOCK');
    show('[data-group="practice"]', mode === 'PRACTICE');
    show('[data-group="checkout"]', mode === 'CHECKOUT_PRACTICE');
    show('[data-group="bobs"]', mode === 'BOBS_27');
    var drillEl = form.querySelector('[name="drill"]');
    var drill = drillEl ? drillEl.value : '';
    show('[data-group="target"]', drill === 'DOUBLES' || drill === 'TRIPLES');
    show('[data-group="seed"]', drill === 'RANDOM_TARGET');
    var targetInput = form.querySelector('[data-group="target"] input');
    if (targetInput) {
      var want = drill === 'TRIPLES' ? 'T' : 'D';
      if (targetInput.value.charAt(0).toUpperCase() !== want) targetInput.value = want + '20';
    }
    var desc = form.querySelector('[data-role="mode-desc"]');
    if (desc) desc.textContent = info.description;
  }
  function readNewGameConfig(form) {
    function val(name) { var el = form.querySelector('[name="' + name + '"]'); return el ? String(el.value) : ''; }
    function chk(name) { var el = form.querySelector('[name="' + name + '"]'); return !!(el && el.checked); }
    var mode = val('mode') || 'X01_501';
    var info = C.modeInfo(mode);
    var players = C.parseCsv(val('players')).slice(0, 4);
    if (!players.length) players = ['Player 1'];
    var body = { mode: info.id, players: players };
    if (info.isX01) {
      var finish = val('finish') || 'double';
      body.doubleOut = finish === 'double';
      body.masterOut = finish === 'master';
      body.doubleIn = chk('doubleIn');
      body.legsToWin = parseInt(val('legs'), 10) || 1;
      body.setsToWin = parseInt(val('sets'), 10) || 1;
      if (mode === 'X01_CUSTOM') body.startScore = parseInt(val('startScore'), 10) || 501;
      if (chk('botOn')) body.botAverage = parseInt(val('botAvg'), 10) || 60;
    } else if (mode === 'COUNT_UP') {
      body.countUpRounds = parseInt(val('countRounds'), 10) || 8;
    } else if (mode === 'AROUND_THE_CLOCK') {
      body.atcIncludeBull = chk('atcBull');
      body.practiceRounds = parseInt(val('atcRounds'), 10) || 1;
    } else if (mode === 'PRACTICE') {
      var drill = val('drill') || 'AROUND_THE_CLOCK';
      body.practiceDrill = drill;
      body.practiceRounds = parseInt(val('practiceRounds'), 10) || 5;
      if (drill === 'DOUBLES' || drill === 'TRIPLES') {
        var t = C.normalizeSegment(val('target'));
        var want = drill === 'DOUBLES' ? 'D' : 'T';
        if (!t || t.charAt(0) !== want) t = want + '20';
        body.practiceTarget = t;
      }
      if (drill === 'RANDOM_TARGET') body.practiceSeed = parseInt(val('seed'), 10) || 1;
    } else if (mode === 'CHECKOUT_PRACTICE') {
      body.practiceRounds = parseInt(val('checkoutRounds'), 10) || 5;
    } else if (mode === 'BOBS_27') {
      body.bobIncludesBull = chk('bobBull');
    }
    return body;
  }
  function startNewGameFromForm(form) {
    var body = readNewGameConfig(form);
    if (body.mode === 'X01_CUSTOM' && (!isFinite(body.startScore) || body.startScore < 2 || body.startScore > 2000)) {
      toast('Starting score must be between 2 and 2000', 'err');
      return;
    }
    api('POST', '/api/game/new', body).then(function (res) {
      toast(apiMessage(res, 'Game started'), res.ok ? 'ok' : 'err');
      if (res.ok) {
        ui.lastScores = {};
        onCommandDone('/api/game/new');
        switchTab('game');
      }
    });
  }

  function buildWidget(id, sc) {
    var h = hostInfo();
    var g = S.game;
    if (id === 'health') {
      var health = C.scannerHealth(sc);
      var color = health.key === 'healthy' ? 'var(--ok)' : health.key === 'attention' ? 'var(--warn)' : health.key === 'critical' ? 'var(--bad)' : 'var(--faint)';
      var body = '<div class="hero-status"><div class="hero-ring" style="background: conic-gradient(' + color + ' ' + health.score + '%, var(--panel-3) 0)"><span>' + health.score + '</span></div>' +
        '<div><div class="hero-title">' + esc(health.label) + '</div><div class="hero-sub">Scanner health score out of 100</div></div></div>' +
        '<ul class="reasons">' + health.reasons.map(function (r) { return '<li>' + esc(r) + '</li>'; }).join('') + '</ul>';
      return widgetShell(id, 'Scanner health', body);
    }
    if (id === 'quickstart') {
      return widgetShell(id, 'Quick start match', newGameFormHtml('quickstart'));
    }
    if (id === 'resume') {
      var body = '';
      if (g && !g.finished) {
        body = '<div class="ri-title">' + esc(C.modeLabel(g.mode)) + ' · ' + esc((g.players || []).map(function (p) { return p.name; }).join(' vs ')) + '</div>' +
          '<div class="ri-sub">In progress · turn ' + esc(String(g.turnNumber || 1)) + '</div>' +
          '<div class="row wrap gap8 mt10"><button type="button" class="btn primary sm" data-action="open-tab" data-tab="game">Continue match</button></div>';
      } else {
        var unfinished = (ui.dashData.games || []).filter(function (x) { return !x.finished; })[0];
        if (unfinished) {
          body = '<div class="ri-title">' + esc(C.modeLabel(unfinished.mode)) + ' · ' + esc((unfinished.players || []).join(' vs ')) + '</div>' +
            '<div class="ri-sub">' + esc(C.formatTime(unfinished.createdAtMs)) + ' · ' + esc(String(unfinished.throws || 0)) + ' throws</div>' +
            '<div class="row wrap gap8 mt10"><button type="button" class="btn primary sm" data-action="resume-game">Resume match</button></div>';
        } else {
          body = '<div class="empty">No unfinished match. Start one from Quick start.</div>';
        }
      }
      return widgetShell(id, 'Resume match', body);
    }
    if (id === 'preview') {
      var body = '<div data-preview-host="dash"></div>';
      return widgetShell(id, 'Camera preview', body, 'preview-widget');
    }
    if (id === 'scanner') {
      var body = kvRow('Camera', sc.scanning ? 'Scanning' : 'Off') +
        kvRow('Frame rate', sc.scanning ? C.formatNum(sc.fps, 1) + ' fps' : '-') +
        kvRow('Processing', sc.scanning ? C.formatMs(sc.lastProcessMs) : '-') +
        kvRow('Resolution', sc.frameWidth && sc.frameHeight ? sc.frameWidth + ' x ' + sc.frameHeight : '-') +
        kvRow('Calibration', sc.calibrated ? (sc.calibrationName || 'Calibrated') + ' (' + C.formatPct(sc.calibrationQuality) + ')' : 'Not calibrated') +
        kvRow('Auto-detect', sc.autoDetect === false ? 'Off' : (sc.calibrated ? 'On' : (sc.autoDetecting ? 'Searching for the board' : 'On'))) +
        kvRow('Last event', sc.lastEvent || '-');
      if (sc.cameraMoved) body += '<div class="warning-row mt10">Camera moved: detections are paused until the view is restored, or the board is found again automatically.</div>';
      return widgetShell(id, 'Scanner status', body);
    }
    if (id === 'calibration') {
      var q = Number(sc.calibrationQuality) || 0;
      var body = '<div class="row wrap gap8">' + (sc.calibrated ? chip('Calibrated', 'ok', true) : chip('Not calibrated', 'warn', true)) +
        chip('Quality ' + C.formatPct(q), q >= 0.55 ? 'ok' : 'warn', true) +
        (sc.calibrationAuto ? chip('auto', 'info', true) : chip('manual', '', true)) + '</div>' +
        '<div class="bar mt10"><i style="width:' + Math.round(C.clamp(q, 0, 1) * 100) + '%"></i></div>' +
        '<div class="mt10">' + kvRow('Profile', sc.calibrationName || '-') +
        kvRow('Lens distortion', 'k1 ' + C.formatNum(sc.distortionK1, 2) + ' \u00b7 k2 ' + C.formatNum(sc.distortionK2, 2)) +
        kvRow('Camera match', C.formatPct(sc.cameraCorrelation)) + '</div>';
      if (sc.cameraMoved) body += '<div class="warning-row mt10">Camera moved. Put the camera back or wait: the board is found and fitted again automatically.</div>';
      if (!sc.calibrated && sc.autoDetect !== false && sc.autoDetecting) body += '<div class="warning-row mt10">Searching for the board automatically (no centring needed).</div>';
      if (sc.calCandidate) body += '<div class="warning-row mt10">Detected board waiting for confirmation (quality ' + C.formatPct(sc.calCandidate.quality) + ').</div>';
      body += '<div class="row wrap gap8 mt10"><button type="button" class="btn sm" data-action="open-tab" data-tab="calibration">Open calibration</button></div>';
      return widgetShell(id, 'Calibration status', body);
    }
    if (id === 'server') {
      var running = h.serverRunning === true || (h.serverRunning === undefined && wsConnected);
      var urls = S.urls || [];
      var body = '<div class="row wrap gap8">' + (running ? chip('LAN server online', 'ok', true) : chip('LAN server offline', 'bad', true)) +
        chip('Port ' + (h.port || location.port || '8080'), '', true) + '</div>' +
        '<div class="mt10">' + kvRow('Host', h.name || 'Android') + kvRow('URLs', urls.length ? urls.length + ' address' + (urls.length === 1 ? '' : 'es') : 'Not connected to Wi-Fi') + '</div>';
      if (urls.length) body += '<div class="url-list mt10">' + urls.map(function (u) { return '<div class="url-item"><span>' + esc(u) + '</span></div>'; }).join('') + '</div>';
      body += '<div class="row wrap gap8 mt10"><button type="button" class="btn sm" data-action="open-tab" data-tab="network">Open network</button></div>';
      return widgetShell(id, 'Server status', body);
    }
    if (id === 'devices') {
      var devs = S.devices || [];
      var body = devs.length ? devs.slice(0, 5).map(function (d) {
        return '<div class="row-item"><div class="ri-main"><div class="ri-title">' + esc(d.name || 'Device') + '</div><div class="ri-sub">' + esc(d.address || '') + '</div></div><div class="ri-side">' +
          (d.admin ? chip('admin', 'ok', true) : chip(d.permission || 'guest', '', true)) + '</div></div>';
      }).join('') : '<div class="empty">No devices connected yet.</div>';
      return widgetShell(id, 'Connected devices', body + '<div class="row wrap gap8 mt10"><button type="button" class="btn sm" data-action="open-tab" data-tab="network">Manage devices</button></div>');
    }
    if (id === 'recent') {
      var games = (ui.dashData.games || []).slice(0, 5);
      var body = games.length ? games.map(function (gm) {
        return '<button type="button" class="row-btn" data-action="open-game" data-id="' + esc(gm.id) + '"><span class="ri-main"><span class="ri-title">' +
          esc(C.modeLabel(gm.mode)) + ' \u00b7 ' + esc((gm.players || []).join(' vs ')) + '</span><span class="ri-sub">' + esc(C.formatTime(gm.createdAtMs)) + ' \u00b7 ' + esc(String(gm.throws || 0)) + ' throws</span></span>' +
          '<span class="ri-side">' + (gm.finished ? chip('finished', 'ok', true) : chip('in progress', 'warn', true)) + '</span></button>';
      }).join('') : '<div class="empty">No matches recorded yet.</div>';
      return widgetShell(id, 'Recent matches', body + '<div class="row wrap gap8 mt10"><button type="button" class="btn sm" data-action="open-tab" data-tab="history">Open history</button></div>');
    }
    if (id === 'stats') {
      var st = ui.dashData.stats;
      var players = st && st.players ? st.players.filter(function (p) { return (p.matchesPlayed || 0) > 0 || (p.dartsThrown || 0) > 0; }) : [];
      players = players.slice().sort(function (a, b) { return (Number(b.threeDartAverage) || 0) - (Number(a.threeDartAverage) || 0); }).slice(0, 3);
      ui.dashPlayers = players;
      var body = players.length ? players.map(function (p, idx) {
        var hist = (p.history || []).slice(-5).reverse();
        var dots = hist.map(function (pt) { return '<i class="form-dot ' + (pt.won || pt.win ? 'w' : 'l') + '"></i>'; }).join('');
        return '<div class="player-mini"><div class="player-mini-head"><span class="player-mini-name">' + esc(p.name) + '</span><span class="player-mini-avg">' + C.formatNum(p.threeDartAverage, 1) + '</span></div>' +
          '<div class="player-mini-meta"><span>3-dart average</span><span>Highest checkout ' + esc(C.formatInt(p.highestCheckout)) + '</span><span>' + esc(String(p.matchesPlayed || 0)) + ' matches \u00b7 ' + C.formatPct(p.winRate) + ' wins</span>' +
          (dots ? '<span class="form-dots" title="Recent form">' + dots + '</span>' : '') + '</div>' +
          '<canvas class="spark" data-spark-idx="' + idx + '"></canvas></div>';
      }).join('') : '<div class="empty">No recorded matches yet. Player statistics appear after your first match.</div>';
      return widgetShell(id, 'Player statistics', body + '<div class="row wrap gap8 mt10"><button type="button" class="btn sm" data-action="open-tab" data-tab="stats">Open statistics</button></div>');
    }
    return '';
  }

  var lastDashSig = '';
  function captureQuickForm(root) {
    var form = root.querySelector('form[data-form="quickstart"]');
    if (!form || !form.elements) return null;
    var state = {};
    Array.prototype.forEach.call(form.elements, function (el) {
      if (!el.name) return;
      state[el.name] = el.type === 'checkbox' ? el.checked : el.value;
    });
    return state;
  }
  function restoreQuickForm(root, state) {
    if (!state) return;
    var form = root.querySelector('form[data-form="quickstart"]');
    if (!form || !form.elements) return;
    Array.prototype.forEach.call(form.elements, function (el) {
      if (!el.name || !(el.name in state)) return;
      if (el.type === 'checkbox') el.checked = state[el.name]; else el.value = state[el.name];
    });
    syncNewGameForm(form);
  }
  function dashSignature(sc) {
    var h = hostInfo();
    var g = S.game;
    var gs = g ? [g.id, g.currentPlayer, g.turnNumber, g.finished, (g.throws || []).length, (g.players || []).map(function (p) { return p.score + '/' + p.points + '/' + p.practiceHits; }).join(',')].join(':') : 'none';
    return [
      document.documentElement.getAttribute('data-theme'), document.documentElement.getAttribute('data-accent'),
      ui.editingDash ? '1' : '0', ui.dashOrder.join(','), ui.dashHidden.join(','),
      sc.scanning ? '1' : '0', sc.calibrated ? '1' : '0', Math.round((Number(sc.calibrationQuality) || 0) * 100),
      sc.calibrationName || '', sc.calibrationAuto ? '1' : '0', sc.cameraMoved ? '1' : '0', Math.round((Number(sc.cameraCorrelation) || 0) * 100),
      Math.floor(Number(sc.fps) || 0), Math.round(Number(sc.lastProcessMs) || 0), sc.frameWidth, sc.frameHeight,
      (sc.activeDarts || []).length, (sc.pending || []).length, sc.lastEvent || '', (sc.warnings || []).length,
      sc.calCandidate ? Math.round((sc.calCandidate.quality || 0) * 100) + (sc.calCandidate.acceptable ? 'a' : 'b') : '-',
      Math.round((Number(sc.distortionK1) || 0) * 100), Math.round((Number(sc.distortionK2) || 0) * 100),
      gs, (S.devices || []).length, (S.urls || []).length, h.name || h.hostName || '', h.port || '', h.serverRunning ? '1' : '0',
      h.guestPermission || '', h.adminPinSet ? '1' : '0', String(ui.dashData.loadedAt)
    ].join('|');
  }
  function renderDashboard() {
    if (!S) return;
    var root = $('dashRoot');
    if (!root) return;
    var sc = S.scan || {};
    var sig = dashSignature(sc);
    var active = document.activeElement;
    var typing = active && root.contains(active) && (active.tagName === 'INPUT' || active.tagName === 'SELECT' || active.tagName === 'TEXTAREA');
    var orderChanged = ui.dashOrder.join(',') + '|' + ui.dashHidden.join(',') + '|' + (ui.editingDash ? '1' : '0') !== lastDashOrderSig;
    if (typing && !orderChanged) return;
    if (sig === lastDashSig) return;
    lastDashSig = sig;
    lastDashOrderSig = ui.dashOrder.join(',') + '|' + ui.dashHidden.join(',') + '|' + (ui.editingDash ? '1' : '0');
    var parts = [];
    ui.dashOrder.forEach(function (id) {
      if (ui.dashHidden.indexOf(id) >= 0) return;
      parts.push(buildWidget(id, sc));
    });
    var bar = $('dashEditBar');
    if (bar) {
      if (ui.editingDash) {
        var hiddenChips = ui.dashHidden.map(function (id) {
          return '<button type="button" class="btn sm" data-action="widget-show" data-widget="' + id + '">+ ' + esc(C.widgetLabel(id)) + '</button>';
        }).join('');
        bar.innerHTML = '<div class="eb-row"><b class="small">Hidden widgets</b>' + (hiddenChips || '<span class="hint">All widgets are visible.</span>') +
          '<span class="grow"></span><button type="button" class="btn sm" data-action="widget-reset">Reset layout</button><button type="button" class="btn sm primary" data-action="widget-done">Done</button></div>' +
          '<p class="hint">Use \u2191 \u2193 on a widget to move it, or hide it. The layout is saved to the host settings and remembered in this browser.</p>';
        bar.classList.remove('hidden');
      } else { bar.classList.add('hidden'); bar.innerHTML = ''; }
    }
    document.body.classList.toggle('dash-editing', !!ui.editingDash);
    if ($('btnDashEdit')) $('btnDashEdit').textContent = ui.editingDash ? 'Done' : 'Customize';
    var quickState = captureQuickForm(root);
    root.innerHTML = parts.join('');
    restoreQuickForm(root, quickState);
    var hostEl = root.querySelector('[data-preview-host="dash"]');
    if (hostEl) {
      var existing = ui.previews.dash;
      if (existing && existing.node) {
        // Re-attach the live preview element so the image does not flicker on state updates.
        hostEl.appendChild(existing.node);
        existing.container = hostEl;
      } else {
        mountPreview('dash', hostEl, { clickable: false });
      }
      updatePreviewsForState();
    }
    drawDashboardSparks();
  }
  var lastDashOrderSig = '';
  function drawDashboardSparks() {
    var root = $('dashRoot');
    if (!root) return;
    var players = ui.dashPlayers || [];
    Array.prototype.forEach.call(root.querySelectorAll('canvas[data-spark-idx]'), function (cv) {
      var idx = Number(cv.getAttribute('data-spark-idx'));
      var p = players[idx];
      if (!p) return;
      var series = (p.history || []).slice(-10).map(C.histAvg).filter(function (v) { return v != null; });
      drawSparkline(cv, series);
    });
  }

  // ---------------------------------------------------------------- live screen
  function ensureLivePreview() {
    var host = $('livePreview');
    if (!host) return;
    if (!ui.previews.live || ui.previews.live.container !== host || !host.firstChild) mountPreview('live', host, { clickable: false });
  }
  function initLiveQuick() {
    var el = $('liveQuick');
    if (!el) return;
    var labels = ['T20', 'S20', 'D20', 'T19', 'S19', 'D16', '25', 'BULL', 'MISS'];
    el.innerHTML = labels.map(function (l) { return '<button type="button" class="btn" data-action="throw-label" data-label="' + l + '">' + l + '</button>'; }).join('');
  }
  function confPct(v) { return Math.round((Number(v) || 0) * 100) + '%'; }
  function dartRowHtml(d, pending) {
    var color = pending ? 'var(--warn)' : d.autoAccepted ? 'var(--accent)' : d.recovered ? 'var(--info)' : 'var(--warn)';
    var tags = '';
    if (pending) tags += chip('needs review', 'warn', true);
    else if (d.autoAccepted) tags += chip('auto accepted', 'ok', true);
    else tags += chip('reviewed', 'warn', true);
    if (d.recovered) tags += chip('recovered', 'info', true);
    if (d.occluded) tags += chip('partly hidden', 'warn', true);
    if (d.inGame) tags += chip('scored', 'accent', true);
    var html = '<div class="dart-row"><div class="dart-top"><span class="dart-label">' + esc(d.label) + '</span>' +
      chip(String(d.score) + ' pts', '', true) + tags +
      '<span class="dart-conf" style="color:' + color + '">' + confPct(d.confidence) + '</span></div>' +
      '<div class="dart-sub">detection ' + confPct(d.detectionConfidence) + ' \u00b7 tip ' + confPct(d.tipConfidence) + ' \u00b7 calibration ' + confPct(d.calibrationConfidence) + ' \u00b7 score ' + confPct(d.scoreConfidence) + '</div>' +
      '<div class="dart-sub">x ' + C.formatNum(d.boardXmm, 1) + ' mm \u00b7 y ' + C.formatNum(d.boardYmm, 1) + ' mm' +
      (d.boundaryDistanceMm != null ? ' \u00b7 boundary ' + C.formatMm(d.boundaryDistanceMm) : '') + ' \u00b7 ' + esc(d.calibrationStatus || '') + '</div>';
    if (pending) {
      html += '<div class="row wrap gap8 mt6"><button type="button" class="btn sm primary" data-action="accept-pending" data-id="' + esc(d.id) + '">Accept</button>' +
        '<button type="button" class="btn sm" data-action="correct-pending" data-id="' + esc(d.id) + '" data-label="' + esc(d.label) + '">Correct...</button>' +
        '<button type="button" class="btn sm ghost" data-action="reject-pending" data-id="' + esc(d.id) + '">Reject</button></div>';
    }
    return html + '</div>';
  }
  function checkoutBoxHtml(g) {
    var routes = (g && g.checkoutRoutes && g.checkoutRoutes.length) ? g.checkoutRoutes : (g && g.checkout && g.checkout.length ? [g.checkout] : []);
    if (!g || !routes.length) return '';
    var cur = g.players && g.players[g.currentPlayer] ? g.players[g.currentPlayer] : null;
    var alt = routes.slice(1).map(function (r) { return C.checkoutText(r); }).join('  \u00b7  ');
    return '<div class="checkout-box"><div><div class="co-label">Checkout opportunity</div><div class="co-route">' + esc(C.checkoutText(routes[0])) + '</div>' +
      (alt ? '<div class="co-alt">Also: ' + esc(alt) + '</div>' : '') + '</div>' +
      '<div class="co-score">' + esc(cur ? cur.name : '') + ' \u00b7 ' + esc(cur ? String(cur.score) : '') + ' left</div></div>';
  }
  function checkoutTableHtml(g) {
    var rows = g.checkoutTable || [];
    if (!rows.length) return '';
    return '<details class="checkout-table mt10"><summary>Checkout table (2-170)</summary><div class="ct-grid">' +
      rows.map(function (r) { return '<div class="ct-row"><b>' + esc(String(r.score)) + '</b> ' + esc(r.route || '-') + '</div>'; }).join('') +
      '</div></details>';
  }
  function gameMiniHtml() {
    var g = S.game;
    if (!g) return '<div class="card-head"><h2>Active match</h2></div><div class="empty">No active game. Start a match from the Dashboard or the Game tab.</div>';
    var html = '<div class="card-head"><h2>Active match</h2><span class="chip accent">' + esc(C.modeLabel(g.mode)) + '</span></div><div class="scoreboard">';
    (g.players || []).forEach(function (p, i) {
      var active = i === g.currentPlayer && !g.finished;
      var won = g.finished && g.winner === i;
      html += '<div class="player-row' + (active ? ' active' : '') + (won ? ' winner' : '') + '"><div class="pl-mark"></div><div class="pl-main"><div class="pl-name">' + esc(p.name) + (won ? ' ' + chip('winner', 'warn', true) : '') + '</div><div class="pl-sub">' + esc(C.playerSubText(g, p)) + '</div></div><div class="pl-big">' + esc(C.playerBigText(g, p)) + '</div></div>';
    });
    html += '</div>';
    if (!g.finished) html += checkoutBoxHtml(g);
    if (g.practiceTarget) html += '<div class="hint mt10">Target: <b>' + esc(g.practiceTarget) + '</b></div>';
    html += '<div class="row wrap gap8 mt10"><button type="button" class="btn sm primary" data-action="open-tab" data-tab="game">Open game</button></div>';
    return html;
  }
  function renderLive() {
    if (!S) return;
    ensureLivePreview();
    var sc = S.scan || {};
    var warnBox = $('liveWarnings');
    if (warnBox) {
      var warns = (sc.warnings || []).slice();
      if (sc.cameraMoved) warns.unshift('Camera moved: detections are paused. Restore the camera or recalibrate.');
      if (!sc.calibrated) warns.unshift(sc.autoDetect !== false && sc.autoDetecting ? 'Auto-detect is on: the board is found and fitted automatically wherever it is in the view.' : 'No calibration yet. Use the Calibration tab, or score manually.');
      warnBox.innerHTML = warns.map(function (w) { return '<div class="warning-row">' + esc(w) + '</div>'; }).join('');
    }
    var active = sc.activeDarts || [];
    var pending = sc.pending || [];
    if ($('liveDartCount')) $('liveDartCount').textContent = String(active.length);
    if ($('activeList')) $('activeList').innerHTML = active.length ? active.map(function (d) { return dartRowHtml(d, false); }).join('') : '<div class="empty">No darts on the board.</div>';
    if ($('pendingCard')) $('pendingCard').classList.toggle('hidden', pending.length === 0);
    if ($('pendingList')) $('pendingList').innerHTML = pending.map(function (d) { return dartRowHtml(d, true); }).join('');
    if ($('liveGameCard')) $('liveGameCard').innerHTML = gameMiniHtml();
    if ($('liveStatus')) {
      var rows = kvRow('Camera', sc.scanning ? 'Scanning at ' + C.formatNum(sc.fps, 1) + ' fps' : 'Off') +
        kvRow('Processing', C.formatMs(sc.lastProcessMs)) +
        kvRow('Camera FPS', sc.cameraFps != null ? C.formatNum(sc.cameraFps, 1) : '-') +
        kvRow('Resolution', sc.frameWidth && sc.frameHeight ? sc.frameWidth + ' x ' + sc.frameHeight : '-') +
        kvRow('Calibration', sc.calibrated ? (sc.calibrationName || 'Calibrated') + ' \u00b7 ' + C.formatPct(sc.calibrationQuality) : 'Not calibrated') +
        kvRow('Auto-detect', sc.autoDetect === false ? 'Off' : (sc.calibrated ? 'On' : (sc.autoDetecting ? 'Searching for the board...' : 'On'))) +
        kvRow('Camera match', C.formatPct(sc.cameraCorrelation)) +
        kvRow('Guide', sc.scanning ? (sc.guideMessage || '-') : 'Camera off') +
        kvRow('Last event', sc.lastEvent || '-');
      $('liveStatus').innerHTML = rows;
    }
    if ($('liveEvents')) {
      $('liveEvents').innerHTML = ui.eventLog.length ? ui.eventLog.slice(0, 12).map(function (e) {
        return '<div class="kv"><span class="k">' + C.formatClock(e.t) + '</span><span class="v">' + esc(e.text) + '</span></div>';
      }).join('') : '<div class="empty">No events yet.</div>';
    }
    drawOverlay('live');
  }

  // ---------------------------------------------------------------- game screen
  function eventBadgeHtml(g) {
    var ev = g.lastEvent;
    if (!ev) return '';
    var cls = "", text = ev;
    if (ev === 'BUST') { cls = 'bust'; text = 'BUST'; }
    else if (ev === 'CHECKOUT') { cls = 'checkout'; text = g.finished ? 'MATCH WON' : 'CHECKOUT'; }
    else if (ev === 'LEG') { cls = 'leg'; text = 'LEG WON'; }
    else if (ev === 'SET') { cls = 'set'; text = 'SET WON'; }
    else if (ev === 'WIN') { cls = 'win'; text = 'MATCH WON'; }
    return '<span class="event-badge ' + cls + '">' + esc(text) + '</span>';
  }
  function modeProgressHtml(g) {
    if (!g) return '';
    var mode = g.mode;
    if (mode === 'PRACTICE' || mode === 'CHECKOUT_PRACTICE') {
      var goal = Number(g.practiceGoal) || 0;
      var html = '<div class="practice-box"><div class="practice-target"><span class="pt-label">' + (mode === 'CHECKOUT_PRACTICE' ? 'Checkout target' : 'Current target') + '</span><span class="pt-val">' + esc(g.practiceTarget || '-') + '</span></div>';
      (g.players || []).forEach(function (p) {
        var att = Number(p.practiceAttempts) || 0;
        var hits = Number(p.practiceHits) || 0;
        var pct = goal > 0 ? C.clamp(att / goal, 0, 1) * 100 : 0;
        html += '<div class="bar-row"><span class="bl">' + esc(p.name) + '</span><span class="bar"><i style="width:' + Math.round(pct) + '%"></i></span><span class="bv">' + hits + '/' + att + '</span></div>';
      });
      return html + '</div>';
    }
    if (mode === 'BOBS_27') {
      return '<div class="practice-box"><div class="practice-target"><span class="pt-label">Current double</span><span class="pt-val">' + esc(g.practiceTarget || '-') + '</span></div></div>';
    }
    if (mode === 'SHANGHAI') {
      return '<div class="practice-box"><div class="practice-target"><span class="pt-label">Target</span><span class="pt-val">' + esc(g.practiceTarget || ('Round ' + (g.turnNumber || 1) + ' of 20')) + '</span></div></div>';
    }
    if (mode === 'AROUND_THE_CLOCK') {
      var total = C.atcTargetCount(g.config);
      var html = '<div class="practice-box">';
      (g.players || []).forEach(function (p) {
        var prog = Number(p.atcProgress) || 0;
        html += '<div class="bar-row"><span class="bl">' + esc(p.name) + '</span><span class="bar"><i style="width:' + Math.round(C.clamp(prog / total, 0, 1) * 100) + '%"></i></span><span class="bv">' + prog + '/' + total + '</span></div>';
      });
      return html + '</div>';
    }
    return '';
  }
  function cricketTableHtml(g) {
    var targets = ['20', '19', '18', '17', '16', '15', '25'];
    var marks = ['', '/', 'X', '\u2297'];
    var html = '<div class="cricket-wrap"><table class="cricket"><thead><tr><th class="name">Player</th>' + targets.map(function (t) { return '<th>' + t + '</th>'; }).join('') + '<th>Pts</th></tr></thead><tbody>';
    (g.players || []).forEach(function (p) {
      var mk = p.marks || [];
      html += '<tr><td class="name">' + esc(p.name) + '</td>';
      for (var i = 0; i < 7; i++) {
        var v = Math.round(Number(mk[i]) || 0);
        v = C.clamp(v, 0, 3);
        html += '<td class="mk' + v + '">' + (v === 0 ? '\u00b7' : marks[v]) + '</td>';
      }
      html += '<td><b>' + esc(String(Number(p.points) || 0)) + '</b></td></tr>';
    });
    return html + '</tbody></table></div>';
  }
  function matchSummaryHtml(g) {
    if (!g || !g.finished || !C.modeIsX01(g.mode)) return '';
    var rows = g.matchSummary || [];
    if (!rows.length) return '';
    var html = '<div class="match-summary mt10"><div class="section-title">Match summary</div><div class="table-wrap"><table class="tbl"><thead><tr><th>Player</th><th class="num">3-dart avg</th><th class="num">Checkout</th><th class="num">High</th><th class="num">180s</th><th class="num">Shortest leg</th></tr></thead><tbody>';
    rows.forEach(function (r) {
      html += '<tr><td><b>' + esc(r.name) + '</b>' + (r.won ? ' ' + chip('winner', 'warn', true) : '') + (r.bot ? ' ' + chip('bot', '', true) : '') + '</td>' +
        '<td class="num">' + esc(C.formatNum(r.average, 1)) + '</td>' +
        '<td class="num">' + esc(C.formatInt(r.checkouts) + '/' + C.formatInt(r.checkoutAttempts)) + ' (' + esc(C.formatPct((Number(r.checkoutPercent) || 0) / 100)) + ')</td>' +
        '<td class="num">' + esc(C.formatInt(r.highestCheckout)) + '</td>' +
        '<td class="num">' + esc(C.formatInt(r.count180s)) + '</td>' +
        '<td class="num">' + (r.bestLegDarts > 0 ? esc(C.formatInt(r.bestLegDarts)) + ' darts' : '-') + '</td></tr>';
    });
    return html + '</tbody></table></div></div>';
  }
  function renderGame() {
    if (!S) return;
    var root = $('gameRoot');
    if (!root) return;
    var g = S.game;
    if (!g) {
      // Keep the form (and anything the user typed) while state updates arrive.
      if (root.querySelector('form[data-form="newgame"]')) return;
      root.innerHTML = '<div class="card"><div class="card-head"><h2>New game</h2><span class="hint">Every mode runs on the real game engine</span></div>' + newGameFormHtml('newgame') + '</div>';
      syncNewGameForm(root.querySelector('form[data-form="newgame"]'));
      if ($('gameKeypad')) $('gameKeypad').innerHTML = '<div class="empty">Start a game to use manual scoring.</div>';
      if ($('gameThrows')) $('gameThrows').innerHTML = '<div class="empty">No throws yet.</div>';
      if ($('gameThrowCount')) $('gameThrowCount').textContent = '0';
      return;
    }
    var cfg = g.config || {};
    var html = '<div class="card">';
    html += '<div class="turn-banner"><div class="tb-left">' + chip(C.modeLabel(g.mode), 'accent') + chip('Turn ' + (g.turnNumber || 1), '', true) +
      ((Number(cfg.legsToWin) || 1) > 1 || (Number(cfg.setsToWin) || 1) > 1 ? chip('Leg ' + (g.legNumber || 1) + ' \u00b7 Set ' + (g.setNumber || 1), '', true) : '') +
      ((Number(cfg.legsToWin) || 1) > 1 ? chip('First to ' + cfg.legsToWin + ' legs', '', true) : '') +
      ((Number(cfg.setsToWin) || 1) > 1 ? chip('First to ' + cfg.setsToWin + ' sets', '', true) : '') +
      (cfg.doubleIn ? chip('Double in', 'info', true) : '') +
      (g.finished ? chip('Finished', 'warn', true) : '') + '</div><div class="tb-left">' + eventBadgeHtml(g) + '</div></div>';
    if (g.finished && g.winner != null && g.players && g.players[g.winner]) {
      html += '<div class="checkout-box"><div><div class="co-label">Match result</div><div class="co-route">' + esc(g.players[g.winner].name) + ' wins</div></div><div class="co-score">' + esc(C.modeLabel(g.mode)) + '</div></div>';
    }
    html += matchSummaryHtml(g);
    html += '<div class="scoreboard mt10">';
    (g.players || []).forEach(function (p, i) {
      var active = i === g.currentPlayer && !g.finished;
      var won = g.finished && g.winner === i;
      var scoreKey = g.id + ':' + i + ':' + (g.legNumber || 1) + ':' + (g.setNumber || 1);
      var big = C.playerBigText(g, p);
      var prev = ui.lastScores[scoreKey];
      var bump = prev !== undefined && prev !== big && animationsEnabled();
      ui.lastScores[scoreKey] = big;
      html += '<div class="player-row' + (active ? ' active' : '') + (won ? ' winner' : '') + '"><div class="pl-mark"></div><div class="pl-main"><div class="pl-name">' + esc(p.name) +
        (active ? ' ' + chip('throwing', 'accent', true) : '') + (won ? ' ' + chip('winner', 'warn', true) : '') + (p.eliminated ? ' ' + chip('eliminated', 'bad', true) : '') +
        (cfg.doubleIn && cfg.mode && C.modeIsX01(g.mode) && p.opened === false ? ' ' + chip('needs double in', 'info', true) : '') + '</div>' +
        '<div class="pl-sub">' + esc(C.playerSubText(g, p)) + '</div></div><div class="pl-big' + (bump ? ' score-bump' : '') + '">' + esc(big) + '</div></div>';
    });
    html += '</div>';
    if (g.mode === 'CRICKET') html += cricketTableHtml(g);
    if (!g.finished) html += checkoutBoxHtml(g);
    if (C.modeIsX01(g.mode)) html += checkoutTableHtml(g);
    html += modeProgressHtml(g);
    html += '<div class="row wrap gap8 mt10">' +
      '<button type="button" class="btn sm" data-action="game-undo"' + (g.canUndo === false ? ' disabled' : '') + '>Undo</button>' +
      '<button type="button" class="btn sm" data-action="game-redo"' + (g.canRedo === false ? ' disabled' : '') + '>Redo</button>' +
      '<button type="button" class="btn sm" data-action="correct-last"' + ((g.throws || []).length ? '' : ' disabled') + '>Correct last</button>' +
      (g.finished ? '<button type="button" class="btn sm primary" data-action="game-rematch">Rematch</button>' : '') +
      '<button type="button" class="btn sm ' + (g.finished ? '' : 'ghost') + '" data-action="game-end">' + (g.finished ? 'Close match' : 'End match') + '</button>' +
      '</div></div>';
    root.innerHTML = html;
    renderGameKeypad(g);
    renderThrows(g);
  }
  function renderGameKeypad(g) {
    var host = $('gameKeypad');
    if (!host) return;
    var usable = !!g && !g.finished;
    var labels = [];
    var n;
    for (n = 20; n >= 1; n--) labels.push('T' + n);
    for (n = 20; n >= 1; n--) labels.push('S' + n);
    for (n = 20; n >= 1; n--) labels.push('D' + n);
    labels.push('25'); labels.push('BULL'); labels.push('MISS');
    var html = usable ? '' : '<p class="hint mb6">' + (g && g.finished ? 'The match is finished. Close it to start a new one.' : 'Manual scoring is available while a game is active.') + '</p>';
    html += '<div class="keypad">';
    labels.forEach(function (l) {
      var cls = l === 'MISS' ? ' miss' : (l === '25' || l === 'BULL' ? ' bull' : '');
      html += '<button type="button" class="btn' + cls + '" data-action="throw-label" data-label="' + l + '"' + (usable ? '' : ' disabled') + '>' + l + '</button>';
    });
    host.innerHTML = html + '</div>';
  }
  function renderThrows(g) {
    var list = $('gameThrows');
    if ($('gameThrowCount')) $('gameThrowCount').textContent = String((g.throws || []).length);
    if (!list) return;
    var ts = g.throws || [];
    if (!ts.length) { list.innerHTML = '<div class="empty">No throws yet.</div>'; return; }
    var rows = ts.map(function (t, i) {
      var src = String(t.source || 'MANUAL').toLowerCase();
      var cls = src === 'scanner' ? 'scanner' : src === 'corrected' ? 'corrected' : 'manual';
      var meta = src + ' \u00b7 ' + Math.round((Number(t.confidence) || 0) * 100) + '%' + (t.originalLabel ? ' \u00b7 was ' + t.originalLabel : '') + (t.recovered ? ' \u00b7 recovered' : '');
      return '<div class="throw-item ' + cls + '"><span class="ti-n">' + (i + 1) + '.</span><span class="ti-label">' + esc(t.label) + '</span><span class="ti-score">' + esc(String(t.score)) + '</span><span class="ti-meta">' + esc(meta) + '</span></div>';
    });
    list.innerHTML = rows.reverse().join('');
  }

  // ---------------------------------------------------------------- stats screen
  function syncStatsFilterOptions() {
    var d = ui.statsData;
    if (!d) return;
    var playerSel = $('statsPlayer');
    if (playerSel) {
      var cur = playerSel.value;
      var names = d.playersAvailable || [];
      var opts = '<option value="">All players</option>' + names.map(function (n) { return '<option value="' + esc(n) + '">' + esc(n) + '</option>'; }).join('');
      if (playerSel.getAttribute('data-opts') !== opts) {
        playerSel.innerHTML = opts;
        playerSel.setAttribute('data-opts', opts);
      }
      playerSel.value = names.indexOf(cur) >= 0 ? cur : '';
    }
    var matchSel = $('statsMatch');
    if (matchSel) {
      var curM = matchSel.value;
      var sums = d.summaries || [];
      var mopts = '<option value="">All matches</option>' + sums.map(function (s) {
        return '<option value="' + esc(s.matchId != null ? s.matchId : s.id) + '">#' + esc(s.matchId != null ? s.matchId : s.id) + ' \u00b7 ' + esc(C.modeLabel(s.mode)) + ' \u00b7 ' + esc((s.playerNames || []).join(' vs ')) + ' \u00b7 ' + esc(C.formatDate(s.createdAtMs)) + '</option>';
      }).join('');
      if (matchSel.getAttribute('data-opts') !== mopts) {
        matchSel.innerHTML = mopts;
        matchSel.setAttribute('data-opts', mopts);
      }
      matchSel.value = sums.some(function (s) { return String(s.matchId != null ? s.matchId : s.id) === curM; }) ? curM : '';
    }
  }
  function loadStats() {
    if (!S) return;
    var filters = {
      from: $('statsFrom') ? $('statsFrom').value : '',
      to: $('statsTo') ? $('statsTo').value : '',
      mode: $('statsMode') ? $('statsMode').value : '',
      player: $('statsPlayer') ? $('statsPlayer').value : '',
      matchId: $('statsMatch') ? $('statsMatch').value : ''
    };
    ui.statsLoading = true;
    api('GET', '/api/stats' + C.filterQuery(filters)).then(function (res) {
      ui.statsLoading = false;
      if (!res.ok || !res.json || res.json.error) { setMsg('statsNote', apiMessage(res, 'Could not load statistics'), 'err'); return; }
      ui.statsData = res.json;
      var avail = (res.json.players || []).map(function (p) { return p.name; });
      ui.statsSelected = (ui.statsSelected || []).filter(function (n) { return avail.indexOf(n) >= 0; });
      if (ui.statsSelected.length === 0 && avail.length >= 2) ui.statsSelected = avail.slice(0, 2);
      syncStatsFilterOptions();
      if (ui.activeTab === 'stats') renderStats();
    });
  }
  function statTile(k, v, sub) {
    return '<div class="stat-tile"><div class="st-k">' + esc(k) + '</div><div class="st-v">' + esc(v) + '</div>' + (sub ? '<div class="st-s">' + esc(sub) + '</div>' : '') + '</div>';
  }
  function distributionHtml(dist) {
    var arr = [];
    for (var i = 0; i < C.DISTRIBUTION_BANDS.length; i++) arr.push(Number((dist || [])[i]) || 0);
    var max = 1;
    arr.forEach(function (v) { if (v > max) max = v; });
    return arr.map(function (v, i) {
      return '<div class="bar-row"><span class="bl">' + esc(C.DISTRIBUTION_BANDS[i]) + '</span><span class="bar"><i style="width:' + Math.round(v / max * 100) + '%"></i></span><span class="bv">' + v + '</span></div>';
    }).join('');
  }
  function doublesSummaryHtml(targets) {
    if (!targets || !targets.length) return '';
    var lead = C.doubleLeaders(targets, 2);
    function line(d) { return C.doubleLabel(d.target) + ' ' + C.formatNum(d.percent, 0) + '% (' + C.formatInt(d.hits) + '/' + C.formatInt(d.attempts) + ')'; }
    return '<div class="doubles-summary mt10"><div class="section-title">Doubles by target</div>' +
      '<div class="hint">Best: <b>' + esc(lead.best.map(line).join(' \u00b7 ')) + '</b></div>' +
      (lead.worst.length > 1 ? '<div class="hint">Worst: <b>' + esc(lead.worst.map(line).join(' \u00b7 ')) + '</b></div>' : '') + '</div>';
  }
  function heatmapHtml(segments) {
    var m = C.segmentMatrix(segments);
    if (!m || !(m.total > 0)) return '';
    function cell(n) {
      var a = n > 0 ? (0.2 + 0.72 * n / m.max) : 0;
      return '<td class="heat-cell"><span style="opacity:' + a.toFixed(2) + '"></span><b>' + (n > 0 ? esc(C.formatInt(n)) : '') + '</b></td>';
    }
    function row(letter, key) {
      return '<tr><th>' + letter + '</th>' + m.columns.map(function (c) { return cell(c[key]); }).join('') + '</tr>';
    }
    var head = m.columns.map(function (c) { return '<th>' + c.number + '</th>'; }).join('');
    return '<div class="heatmap mt10"><div class="section-title">Hit map (darts by target)</div>' +
      '<div class="heat-scroll"><table class="heat-tbl"><thead><tr><th></th>' + head + '</tr></thead><tbody>' +
      row('T', 't') + row('D', 'd') + row('S', 's') + '</tbody></table></div>' +
      '<div class="hint">Rows: T triple, D double, S single. Bull ' + esc(C.formatInt(m.bull)) + ' \u00b7 25 ' + esc(C.formatInt(m.outerBull)) + ' \u00b7 Miss ' + esc(C.formatInt(m.miss)) + ' \u00b7 ' + esc(C.formatInt(m.total)) + ' darts</div></div>';
  }
  function renderCompare() {
    var host = $('statsCompare');
    if (!host) return;
    var d = ui.statsData || {};
    var players = d.players || [];
    var checks = players.map(function (p) {
      var on = ui.statsSelected.indexOf(p.name) >= 0;
      return '<label class="compare-check' + (on ? ' on' : '') + '"><input type="checkbox" data-change="compare" data-player="' + esc(p.name) + '"' + (on ? ' checked' : '') + '>' + esc(p.name) + '</label>';
    }).join('');
    var html = '<div class="compare-checks">' + (checks || '<span class="hint">No players in this selection.</span>') + '</div>';
    var sel = players.filter(function (p) { return ui.statsSelected.indexOf(p.name) >= 0; }).slice(0, 4);
    if (sel.length < 2) {
      html += '<div class="empty">' + (players.length < 2 ? 'At least two players with recorded matches are needed for a comparison.' : 'Select two or more players to compare them.') + '</div>';
    } else if (sel.length === 2) {
      var rows = C.compareStats(sel[0], sel[1]);
      html += '<div class="table-wrap"><table class="tbl"><thead><tr><th>Metric</th><th class="num">' + esc(sel[0].name) + '</th><th class="num">' + esc(sel[1].name) + '</th></tr></thead><tbody>';
      rows.forEach(function (r) {
        html += '<tr><td>' + esc(r.label) + '</td><td class="num' + (r.winner === 'a' ? ' best' : '') + '">' + esc(C.formatMetric(r.a, r.format)) + '</td><td class="num' + (r.winner === 'b' ? ' best' : '') + '">' + esc(C.formatMetric(r.b, r.format)) + '</td></tr>';
      });
      html += '</tbody></table></div>';
    } else {
      html += '<div class="table-wrap"><table class="tbl"><thead><tr><th>Metric</th>' + sel.map(function (p) { return '<th class="num">' + esc(p.name) + '</th>'; }).join('') + '</tr></thead><tbody>';
      C.PLAYER_METRICS.forEach(function (m) {
        var nums = sel.map(function (p) { var n = Number(p[m.key]); return isFinite(n) && p[m.key] != null ? n : null; });
        var best = null;
        nums.forEach(function (n) { if (n != null && (best == null || n > best)) best = n; });
        html += '<tr><td>' + esc(m.label) + '</td>' + nums.map(function (n) {
          var cls = n != null && best != null && n === best ? ' best' : '';
          return '<td class="num' + cls + '">' + esc(C.formatMetric(n, m.format)) + '</td>';
        }).join('') + '</tr>';
      });
      html += '</tbody></table></div>';
    }
    host.innerHTML = html;
  }
  function renderStats() {
    var d = ui.statsData;
    var summary = $('statsSummary');
    if (!summary) return;
    if (!d) {
      summary.innerHTML = '';
      if (ui.statsLoading) setMsg('statsNote', 'Loading statistics...', '');
      return;
    }
    summary.innerHTML = kpi('Matches recorded', C.formatInt(d.gamesRecorded), C.formatInt(d.finishedGames) + ' finished') +
      kpi('Throws recorded', C.formatInt(d.throwsRecorded), C.formatInt(d.scannerThrows) + ' scanner \u00b7 ' + C.formatInt(d.manualThrows) + ' manual') +
      kpi('Corrected throws', C.formatInt(d.correctedThrows), 'scanner detections corrected') +
      kpi('Reviewed darts', C.formatInt((Number(d.acceptedLowConfidence) || 0) + (Number(d.rejected) || 0)), C.formatInt(d.acceptedLowConfidence) + ' accepted \u00b7 ' + C.formatInt(d.rejected) + ' rejected') +
      kpi('Scanner corrections', C.formatInt(d.corrections), 'evaluation log entries');
    setMsg('statsNote', 'Statistics come from the game engine replaying recorded matches only. Nothing is estimated.', '');
    renderCompare();
    var players = d.players || [];
    var listHost = $('statsPlayers');
    var withData = players.filter(function (p) { return (p.matchesPlayed || 0) > 0 || (p.dartsThrown || 0) > 0; });
    if (!withData.length) {
      listHost.innerHTML = '<div class="card"><div class="empty">No recorded matches for these filters. Statistics appear after you play and finish a match.</div></div>';
    } else {
      listHost.innerHTML = players.map(function (p) {
        var html = '<div class="card"><div class="player-card-head"><span class="player-card-name">' + esc(p.name) + '</span><span class="hint">' + C.formatInt(p.matchesPlayed) + ' matches \u00b7 ' + C.formatInt(p.matchesFinished) + ' finished \u00b7 ' + C.formatInt(p.wins) + ' wins \u00b7 ' + C.formatPct(p.winRate) + ' win rate</span></div>';
        html += '<div class="stats-grid">' +
          statTile('Three-dart average', C.formatNum(p.threeDartAverage, 1), C.formatInt(p.dartsThrown) + ' darts \u00b7 ' + C.formatInt(p.scored) + ' points') +
          statTile('First-nine average', C.formatNum(p.firstNineAverage, 1), 'first 3 visits per match') +
          statTile('Checkout %', C.formatPct(p.checkoutPercent), C.formatInt(p.checkouts) + ' / ' + C.formatInt(p.checkoutAttempts)) +
          statTile('Highest checkout', C.formatInt(p.highestCheckout), 'recorded finish') +
          statTile('180s', C.formatInt(p.count180s), C.formatInt(p.count140Plus) + ' visits 140+') +
          statTile('100+ visits', C.formatInt(p.count100Plus), '3-dart visits') +
          statTile('Double accuracy', C.formatPct(p.doubleAccuracy), C.formatInt(p.doubleHits) + ' / ' + C.formatInt(p.doubleAttempts)) +
          statTile('Practice accuracy', C.formatPct(p.practiceAccuracy), C.formatInt(p.practiceHits) + ' / ' + C.formatInt(p.practiceAttempts)) +
          statTile('Legs won', C.formatInt(p.legsWon), 'sets ' + C.formatInt(p.setsWon) + ' \u00b7 bulls ' + C.formatInt(p.bulls)) +
          statTile('Shortest leg', p.bestLegDarts > 0 ? C.formatInt(p.bestLegDarts) + ' darts' : '-', 'fewest darts in a won leg') +
          '</div>';
        html += doublesSummaryHtml(p.doubleTargets);
        html += heatmapHtml(p.segments);
        html += '<div class="grid cols-2 mt10"><div><div class="section-title">Scoring distribution</div><div class="bars">' + distributionHtml(p.distribution) + '</div></div>' +
          '<div><div class="section-title">Performance history</div><canvas class="chart sm" data-hist-player="' + esc(p.name) + '"></canvas></div></div>';
        var modes = p.byMode || [];
        html += '<div class="section-title">By game mode</div>';
        if (modes.length) {
          html += '<div class="table-wrap"><table class="tbl"><thead><tr><th>Mode</th><th class="num">Matches</th><th class="num">Wins</th><th class="num">3-dart avg</th><th class="num">Checkout %</th></tr></thead><tbody>' +
            modes.map(function (m) {
              return '<tr><td>' + esc(C.modeLabel(m.mode)) + '</td><td class="num">' + C.formatInt(m.matches) + '</td><td class="num">' + C.formatInt(m.wins) + '</td><td class="num">' + C.formatNum(m.average != null ? m.average : m.threeDartAverage, 1) + '</td><td class="num">' + C.formatPct(m.checkoutPercent != null ? m.checkoutPercent : (m.checkoutAttempts > 0 ? m.checkouts / m.checkoutAttempts : 0)) + '</td></tr>';
            }).join('') + '</tbody></table></div>';
        } else html += '<div class="hint">No per-mode data.</div>';
        return html + '</div>';
      }).join('');
    }
    var sums = d.summaries || [];
    var sumHost = $('statsSummaries');
    sumHost.innerHTML = sums.length ? '<table class="tbl"><thead><tr><th>#</th><th>Date</th><th>Mode</th><th>Players</th><th>Winner</th><th class="num">Throws</th><th class="num">3-dart avg</th><th class="num">180s</th><th class="num">Checkout %</th><th></th></tr></thead><tbody>' +
      sums.map(function (s) {
        var id = s.matchId != null ? s.matchId : s.id;
        return '<tr><td>' + esc(String(id)) + '</td><td class="nowrap">' + esc(C.formatDate(s.createdAtMs)) + '</td><td>' + esc(C.modeLabel(s.mode)) + '</td><td>' + esc((s.playerNames || []).join(' vs ')) + '</td><td>' + esc(s.winnerName || '-') + '</td><td class="num">' + C.formatInt(s.throws != null ? s.throws : s.throwCount) + '</td><td class="num">' + C.formatNum(s.threeDartAverage, 1) + '</td><td class="num">' + C.formatInt(s.count180s) + '</td><td class="num">' + C.formatPct(s.checkoutPercent) + '</td><td><button type="button" class="btn xs" data-action="open-game" data-id="' + esc(String(id)) + '">Open</button></td></tr>';
      }).join('') + '</tbody></table>' : '<div class="empty">No matches recorded for these filters.</div>';
    setTimeout(drawStatCharts, 10);
  }
  function drawStatCharts() {
    var d = ui.statsData;
    if (!d) return;
    var players = d.players || [];
    Array.prototype.forEach.call(document.querySelectorAll('canvas[data-hist-player]'), function (cv) {
      var name = cv.getAttribute('data-hist-player');
      var p = null;
      players.forEach(function (x) { if (x.name === name) p = x; });
      if (!p) return;
      var hist = p.history || [];
      drawLineChart(cv, hist.map(C.histAvg), { labels: hist.map(function (pt) { return C.formatDate(C.histAt(pt)); }) });
    });
  }

  // ---------------------------------------------------------------- history screen
  function loadHistory() {
    Promise.all([api('GET', '/api/games'), api('GET', '/api/eval')]).then(function (rs) {
      if (rs[0].ok && Array.isArray(rs[0].json)) ui.games = rs[0].json;
      if (rs[1].ok && rs[1].json && Array.isArray(rs[1].json.items)) ui.evals = rs[1].json.items;
      if (ui.activeTab === 'history') renderHistory();
    });
  }
  function renderHistory() {
    var list = $('historyList');
    if (list) {
      list.innerHTML = ui.games.length ? ui.games.map(function (gm) {
        return '<button type="button" class="row-btn" data-action="open-game" data-id="' + esc(gm.id) + '"><span class="ri-main"><span class="ri-title">' +
          esc(C.modeLabel(gm.mode)) + ' \u00b7 ' + esc((gm.players || []).join(' vs ')) + '</span><span class="ri-sub">' + esc(C.formatTime(gm.createdAtMs)) + ' \u00b7 ' + esc(String(gm.throws || 0)) + ' throws</span></span>' +
          '<span class="ri-side">' + (gm.finished ? chip('finished', 'ok', true) : chip('in progress', 'warn', true)) + '</span></button>';
      }).join('') : '<div class="empty">No matches recorded yet.</div>';
    }
    var ev = $('evalList');
    if (ev) {
      ev.innerHTML = ui.evals.length ? '<table class="tbl"><thead><tr><th>When</th><th>Detected</th><th>Corrected</th><th>Kind</th><th class="num">Confidence</th></tr></thead><tbody>' +
        ui.evals.map(function (e) {
          var kindCls = e.kind === 'rejected' ? 'bad' : /corrected/.test(e.kind) ? 'warn' : 'ok';
          return '<tr><td class="nowrap">' + esc(C.formatTime(e.at)) + '</td><td><b>' + esc(e.detected) + '</b></td><td>' + esc(e.corrected || '-') + '</td><td>' + chip(e.kind, kindCls, true) + '</td><td class="num">' + C.formatPct(e.confidence) + '</td></tr>';
        }).join('') + '</tbody></table>' : '<div class="empty">No reviewed darts or corrections recorded yet.</div>';
    }
    renderHistoryDetail();
  }
  function openGame(id) {
    api('GET', '/api/games/' + encodeURIComponent(id)).then(function (res) {
      if (!res.ok || !res.json || res.json.error) { toast(apiMessage(res, 'Could not load the match'), 'err'); return; }
      ui.historyDetailId = id;
      ui.historyDetail = res.json;
      if (ui.activeTab !== 'history') switchTab('history');
      else renderHistoryDetail();
    });
  }
  function renderHistoryDetail() {
    var host = $('historyDetail');
    if (!host) return;
    var g = ui.historyDetail;
    if (!g) { host.innerHTML = '<div class="empty">Select a match to see its details.</div>'; return; }
    var cfg = g.config || {};
    var html = '<div class="card-head"><h2>' + esc(C.modeLabel(g.mode)) + ' \u00b7 ' + esc((g.players || []).map(function (p) { return p.name; }).join(' vs ')) + '</h2>' +
      (g.finished ? chip('finished', 'ok', true) : chip('in progress', 'warn', true)) + '</div>';
    html += '<div class="scoreboard">';
    (g.players || []).forEach(function (p, i) {
      var won = g.finished && g.winner === i;
      html += '<div class="player-row' + (won ? ' winner' : '') + '"><div class="pl-mark"></div><div class="pl-main"><div class="pl-name">' + esc(p.name) + (won ? ' ' + chip('winner', 'warn', true) : '') + '</div><div class="pl-sub">' + esc(C.playerSubText(g, p)) + '</div></div><div class="pl-big">' + esc(C.playerBigText(g, p)) + '</div></div>';
    });
    html += '</div>';
    html += '<div class="section-title">Details</div>' + kvRow('Match id', '#' + (g.id != null ? g.id : '')) +
      kvRow('Players', (cfg.players || (g.players || []).map(function (p) { return p.name; })).join(' vs ')) +
      (cfg.doubleOut != null ? kvRow('Finish rule', cfg.masterOut ? 'Master out (double or triple)' : cfg.doubleOut ? 'Double out' : 'Straight out') : '') +
      (cfg.doubleIn ? kvRow('Double in', 'Yes') : '') +
      (cfg.legsToWin ? kvRow('Legs / sets', cfg.legsToWin + ' legs \u00b7 ' + (cfg.setsToWin || 1) + ' sets') : '') +
      (cfg.practiceDrill ? kvRow('Practice drill', C.drillLabel(cfg.practiceDrill)) : '') +
      kvRow('Throws', String((g.throws || []).length));
    if (g.mode === 'CRICKET') html += cricketTableHtml(g);
    html += '<div class="section-title">Throws</div>';
    var ts = g.throws || [];
    html += ts.length ? '<div class="table-wrap"><table class="tbl"><thead><tr><th>#</th><th>Dart</th><th class="num">Score</th><th>Source</th><th class="num">Confidence</th><th>Note</th></tr></thead><tbody>' +
      ts.map(function (t, i) {
        return '<tr><td>' + (i + 1) + '</td><td><b>' + esc(t.label) + '</b></td><td class="num">' + esc(String(t.score)) + '</td><td>' + esc(String(t.source || '').toLowerCase()) + '</td><td class="num">' + C.formatPct(t.confidence) + '</td><td>' + esc((t.originalLabel ? 'was ' + t.originalLabel : '') + (t.recovered ? ' recovered' : '')) + '</td></tr>';
      }).join('') + '</tbody></table></div>' : '<div class="empty">No throws recorded.</div>';
    host.innerHTML = html;
  }

  // ---------------------------------------------------------------- calibration screen
  function ensureCalPreview() {
    var host = $('calPreview');
    if (!host) return;
    if (!ui.previews.cal || ui.previews.cal.container !== host || !host.firstChild) mountPreview('cal', host, { clickable: true });
  }
  function loadCalibrations() {
    api('GET', '/api/calibrations').then(function (res) {
      if (res.ok && Array.isArray(res.json)) { ui.calProfiles = res.json; ui.calLoaded = true; }
      if (ui.activeTab === 'calibration') renderCalibration();
    });
  }
  function updateCalProgress() {
    var n = ui.calPoints.length;
    if ($('calProgress')) $('calProgress').textContent = n + ' of 5 points';
    if ($('btnCalSave')) $('btnCalSave').disabled = n !== 5;
    if ($('btnCalUndoPoint')) $('btnCalUndoPoint').disabled = n === 0;
    if ($('btnCalClear')) $('btnCalClear').disabled = n === 0;
  }
  var lastCalSync = '';
  function renderCalibration() {
    if (!S) return;
    ensureCalPreview();
    var sc = S.scan || {};
    var qChip = $('calQualityChip');
    if (qChip) {
      if (sc.calibrated) { var q = Number(sc.calibrationQuality) || 0; qChip.className = 'chip ' + (q >= 0.55 ? 'ok' : 'warn'); qChip.textContent = 'Quality ' + C.formatPct(q); }
      else { qChip.className = 'chip warn'; qChip.textContent = 'Not calibrated'; }
    }
    var status = $('calStatus');
    if (status) {
      var rows = '<div class="row wrap gap8">' + (sc.calibrated ? chip('Calibrated', 'ok', true) : chip('Not calibrated', 'warn', true)) + chip('Quality ' + C.formatPct(sc.calibrationQuality), Number(sc.calibrationQuality) >= 0.55 ? 'ok' : 'warn', true) +
        (sc.calibrationAuto ? chip('auto-detected', 'info', true) : chip('manual', '', true)) + (sc.cameraMoved ? chip('camera moved', 'bad', true) : '') + '</div>' +
        '<div class="mt10">' + kvRow('Active profile', sc.calibrationName || '-') + kvRow('Lens distortion', 'k1 ' + C.formatNum(sc.distortionK1, 2) + ' \u00b7 k2 ' + C.formatNum(sc.distortionK2, 2)) +
        kvRow('Camera match', C.formatPct(sc.cameraCorrelation)) + kvRow('Camera', sc.scanning ? (sc.guideMessage || 'Scanning') : 'Off') + '</div>';
      if (sc.calibrationReport) rows += '<p class="hint mt6">' + esc(sc.calibrationReport) + '</p>';
      if (sc.cameraMoved) rows += '<div class="warning-row mt10">Camera moved: the board left the calibrated view. Put the camera back or recalibrate before scoring.</div>';
      (sc.warnings || []).forEach(function (w) { rows += '<div class="warning-row mt10">' + esc(w) + '</div>'; });
      if (sc.autoDetect !== false) {
        rows += '<p class="hint mt6">' + (sc.autoDetecting ? 'Auto-detect is searching for the board. It finds and fits the board anywhere in the view; no centring or button press is needed.' : (sc.calibrated ? 'Auto-detect is on. After a camera move the board is found and fitted again automatically.' : 'Auto-detect is on. Start the camera to find and fit the board automatically.')) + '</p>';
      }
      status.innerHTML = rows;
    }
    var candHost = $('calCandidate');
    if (candHost) {
      var cand = sc.calCandidate;
      if (!cand) candHost.innerHTML = '';
      else {
        var h = '<div class="subcard"><div class="row wrap gap8">' + (cand.acceptable ? chip('Board detected', 'ok', true) : chip('Confidence too low', 'warn', true)) + chip('Quality ' + C.formatPct(cand.quality), cand.acceptable ? 'ok' : 'warn', true) + '</div>' +
          '<p class="small mt6">' + esc(!cand.acceptable ? (cand.reason || 'Detection confidence is too low.') : (sc.autoDetect !== false && sc.autoDetecting ? 'The ring fits the board. Confirm now to use it at once, or wait: one more matching frame applies it automatically.' : 'Check the outline on the preview, then confirm that it is the dartboard.')) + '</p>';
        if (cand.notes && cand.notes.length) h += '<p class="hint mt6">' + esc(cand.notes.join('; ')) + '</p>';
        h += '<div class="row wrap gap8 mt10">' + (cand.acceptable ? '<button type="button" class="btn sm primary" data-action="cal-confirm">Confirm board</button>' : '') +
          '<button type="button" class="btn sm" data-action="cal-discard">Discard</button></div></div>';
        candHost.innerHTML = h;
      }
    }
    // Sync distortion sliders with the active calibration when it changes on the host.
    var syncSig = [sc.calibrationName || '', sc.distortionK1, sc.distortionK2].join('|');
    if (syncSig !== lastCalSync) {
      lastCalSync = syncSig;
      var k1El = $('calK1'), k2El = $('calK2');
      if (k1El && document.activeElement !== k1El) k1El.value = String(Number(sc.distortionK1) || 0);
      if (k2El && document.activeElement !== k2El) k2El.value = String(Number(sc.distortionK2) || 0);
      if ($('calK1Val')) $('calK1Val').textContent = Number(sc.distortionK1 || 0).toFixed(2);
      if ($('calK2Val')) $('calK2Val').textContent = Number(sc.distortionK2 || 0).toFixed(2);
    }
    updateCalProgress();
    var profHost = $('calProfiles');
    if (profHost) {
      if (!ui.calProfiles.length) profHost.innerHTML = '<div class="empty">' + (ui.calLoaded ? 'No calibration profiles saved yet.' : 'Loading calibration profiles...') + '</div>';
      else profHost.innerHTML = ui.calProfiles.map(function (c) {
        var isActive = !!c.active;
        var meta = 'Quality ' + C.formatPct(c.quality) + ' \u00b7 ' + c.width + ' x ' + c.height + ' \u00b7 ' + (c.autoDetected ? 'auto' : 'manual') + (c.distortionK1 != null ? ' \u00b7 k1 ' + C.formatNum(c.distortionK1, 2) : '') + ' \u00b7 ' + C.formatDate(c.createdAtMs);
        return '<div class="row-item"><div class="ri-main"><div class="ri-title">' + esc(c.name) + ' ' + (isActive ? chip('active', 'ok', true) : '') + '</div><div class="ri-sub">' + esc(meta) + '</div>' + (c.notes ? '<div class="ri-sub">' + esc(c.notes) + '</div>' : '') + '</div>' +
          '<div class="ri-side">' + (isActive ? '' : '<button type="button" class="btn xs" data-action="cal-activate" data-id="' + esc(c.id) + '">Activate</button>') + '<button type="button" class="btn xs danger" data-action="cal-delete" data-id="' + esc(c.id) + '" data-name="' + esc(c.name) + '">Delete</button></div></div>';
      }).join('');
    }
    drawOverlay('cal');
  }
  function onCalPreviewClick(ev) {
    var p = ui.previews.cal;
    if (!p || !p.wrap) return;
    if (ui.calPoints.length >= 5) { toast('Five points are already selected. Use Undo point or Clear.', 'warn'); return; }
    var rect = p.wrap.getBoundingClientRect();
    if (rect.width < 2 || rect.height < 2) return;
    var nx = C.clamp((ev.clientX - rect.left) / rect.width, 0, 1);
    var ny = C.clamp((ev.clientY - rect.top) / rect.height, 0, 1);
    ui.calPoints.push({ x: nx, y: ny });
    updateCalProgress();
    drawOverlay('cal');
  }
  function saveManualCalibration() {
    if (ui.calPoints.length !== 5) { toast('Five points are needed for manual calibration', 'err'); return; }
    var k1 = Number($('calK1') ? $('calK1').value : 0) || 0;
    var k2 = Number($('calK2') ? $('calK2').value : 0) || 0;
    var name = ($('calName') && $('calName').value.trim()) || ('Manual ' + C.formatTime(Date.now()));
    var w = (S && S.scan && S.scan.frameWidth) || 960;
    var h = (S && S.scan && S.scan.frameHeight) || 540;
    var points = ui.calPoints.map(function (pt) { return [Number(pt.x.toFixed(5)), Number(pt.y.toFixed(5))]; });
    api('POST', '/api/calibrate/manual', { points: points, width: w, height: h, name: name, distortionK1: k1, distortionK2: k2 }).then(function (res) {
      var msg = apiMessage(res, res.ok ? 'Calibration saved' : 'Calibration failed');
      setMsg('calMsg', msg, res.ok ? 'ok' : 'err');
      toast(msg, res.ok ? 'ok' : 'err');
      if (res.ok) { ui.calPoints = []; updateCalProgress(); drawOverlay('cal'); ui.calLoaded = false; loadCalibrations(); if ($('calName')) $('calName').value = ''; }
    });
  }

  // ---------------------------------------------------------------- network screen
  function renderNetwork() {
    var h = hostInfo();
    var urls = (S && S.urls) || [];
    var running = h.serverRunning === true || (h.serverRunning === undefined && wsConnected);
    if ($('netServerChip')) {
      $('netServerChip').className = 'chip ' + (running ? 'ok' : 'bad');
      $('netServerChip').textContent = running ? 'LAN server online' : 'LAN server offline';
    }
    if ($('lobbyInfo')) {
      $('lobbyInfo').innerHTML = kvRow('Host name', h.name || h.hostName || 'Android') + kvRow('Port', h.port || location.port || '8080') +
        kvRow('LAN server', running ? 'Online' : 'Offline') + kvRow('Admin PIN', h.adminPinSet === true ? 'Set' : 'Not set') +
        kvRow('Guest permission', h.guestPermission === 'view' ? 'View only' : 'Can score and control') +
        kvRow('Connected devices', String(((S && S.devices) || []).length));
    }
    var joinUrl = urls.length ? urls[0] + '/?join=1' : location.origin + '/?join=1';
    if ($('lobbyQr')) {
      if (urls.length) {
        if (ui.lastQrUrl !== joinUrl) { ui.lastQrUrl = joinUrl; $('lobbyQr').src = '/api/qr.png?text=' + encodeURIComponent(joinUrl); }
        $('lobbyQr').classList.remove('placeholder');
      } else {
        $('lobbyQr').classList.add('placeholder'); $('lobbyQr').removeAttribute('src'); ui.lastQrUrl = '';
      }
    }
    if ($('lobbyUrls')) {
      var listUrl = urls.length ? urls : [location.origin];
      $('lobbyUrls').innerHTML = listUrl.map(function (u) {
        return '<div class="url-item"><span>' + esc(u) + '</span><button type="button" class="btn xs" data-action="copy" data-text="' + esc(u) + '">Copy</button></div>';
      }).join('') + '<p class="hint">Join link: ' + esc(urls.length ? joinUrl : 'Connect the phone to Wi-Fi to get a LAN address') + '</p>';
    }
    var devs = (S && S.devices) || [];
    if ($('deviceCount')) $('deviceCount').textContent = String(devs.length);
    if ($('devicesList')) {
      $('devicesList').innerHTML = devs.length ? devs.map(function (d) {
        var perm = d.permission === 'view' ? 'view' : d.permission === 'control' ? 'control' : '';
        return '<div class="row-item"><div class="ri-main"><div class="ri-title">' + esc(d.name || 'Device') + ' ' + (d.admin ? chip('admin', 'ok', true) : chip('guest', '', true)) + '</div>' +
          '<div class="ri-sub">' + esc(d.address || '') + ' \u00b7 ' + esc(String(d.userAgent || '').slice(0, 48)) + '</div></div>' +
          '<div class="ri-side">' + (d.admin ? '' : '<select class="device-perm" data-change="device-perm" data-id="' + esc(d.id) + '" aria-label="Device permission">' +
            '<option value=""' + (perm === '' ? ' selected' : '') + '>Default</option><option value="control"' + (perm === 'control' ? ' selected' : '') + '>Control</option><option value="view"' + (perm === 'view' ? ' selected' : '') + '>View only</option></select>') +
            '<button type="button" class="btn xs danger" data-action="kick-device" data-id="' + esc(d.id) + '" data-name="' + esc(d.name || 'Device') + '">Kick</button></div></div>';
      }).join('') : '<div class="empty">No devices connected yet. Scan the QR code on another device to join.</div>';
    }
    if ($('netConn')) {
      var q = C.connectionQuality(wsConnected ? rtt : null);
      $('netConn').innerHTML = kvRow('Status', wsConnected ? 'Connected' : (wsRetryAt ? 'Reconnecting (attempt ' + wsRetry + ' of 4)' : 'Offline')) +
        kvRow('Ping', wsConnected && rtt != null ? Math.round(rtt) + ' ms' : '-') + kvRow('Quality', q.label + ' - ' + q.detail) +
        kvRow('Transport', 'WebSocket /ws on ' + location.host) + kvRow('This device', me.name + (isAdmin() ? ' (admin)' : '')) +
        (wsConnected ? '' : '<div class="warning-row mt10">' + esc(wsRetryAt ? 'Connection lost. Automatic reconnect is running; check that the phone is still on this Wi-Fi and the server is running.' : 'Not connected to the host.') + '</div>');
    }
    if ($('joinBox')) $('joinBox').classList.toggle('join-highlight', /[?&]join=1/.test(location.search));
    if ($('joinName') && document.activeElement !== $('joinName') && !$('joinName').value) $('joinName').value = me.name;
    renderAdminState();
  }

  // ---------------------------------------------------------------- diagnostics screen
  function renderDiagnostics() {
    if (!S) return;
    var sc = S.scan || {};
    var d = sc.diagnostics || {};
    var conf = d.confidence || {};
    var cameraFps = d.cameraFps != null ? d.cameraFps : sc.cameraFps;
    var processFps = d.processingFps != null ? d.processingFps : sc.processingFps;
    var latency = d.latencyMs != null ? d.latencyMs : sc.lastProcessMs;
    var thermal = String(d.thermal || '-');
    var thermalKind = /moderate|severe|critical|emergency|shutdown/i.test(thermal) ? 'warn' : /none|light|ok/i.test(thermal) ? 'ok' : '';
    var skipped = d.skippedFrames != null ? d.skippedFrames : (d.droppedFrames != null ? d.droppedFrames : sc.skippedFrames);
    var scoreConf = conf.score != null ? conf.score : null;
    if ($('diagKpis')) {
      $('diagKpis').innerHTML = kpi('Camera FPS', C.formatNum(cameraFps, 1), 'captured frames') +
        kpi('Processing FPS', C.formatNum(processFps, 1), 'analysed frames') +
        kpi('Detection latency', C.formatMs(latency), 'last analysed frame') +
        kpi('Resolution', sc.frameWidth && sc.frameHeight ? sc.frameWidth + ' x ' + sc.frameHeight : '-', 'camera image') +
        kpi('CPU usage', d.cpuPercent != null ? C.formatNum(d.cpuPercent, 0) + ' %' : '-', 'app process') +
        kpi('Memory usage', d.memoryMb != null ? C.formatNum(d.memoryMb, 0) + ' MB' : '-', 'app heap') +
        kpi('Thermal status', thermal, 'phone thermal headroom', thermalKind) +
        kpi('Detection confidence', scoreConf != null ? C.formatPct(scoreConf) : '-', 'final score confidence', scoreConf != null && scoreConf < 0.55 ? 'warn' : '') +
        kpi('Dropped / skipped frames', C.formatInt(skipped), 'adaptive throttling') +
        kpi('Calibration', sc.calibrated ? C.formatPct(sc.calibrationQuality) : 'None', sc.cameraMoved ? 'camera moved' : 'camera match ' + C.formatPct(sc.cameraCorrelation), sc.calibrated && !sc.cameraMoved ? 'ok' : 'warn');
    }
    if ($('diagUpdated')) $('diagUpdated').textContent = sc.scanning ? ('Live metrics \u00b7 ' + C.formatNum(sc.fps, 1) + ' fps \u00b7 ' + C.formatClock(Date.now())) : ('Scanner is off \u00b7 last update ' + C.formatClock(Date.now()));
    if ($('diagConfidence')) {
      var items = [['Detection confidence', conf.detection], ['Tip localization confidence', conf.tip], ['Board calibration confidence', conf.calibration], ['Final score confidence', conf.score]];
      $('diagConfidence').innerHTML = '<div class="conf-grid">' + items.map(function (it) {
        var v = it[1] != null && isFinite(Number(it[1])) ? Number(it[1]) : null;
        var pct = v == null ? 0 : Math.round(C.clamp(v, 0, 1) * 100);
        return '<div class="conf-item"><div class="ci-head"><span>' + esc(it[0]) + '</span><b>' + (v == null ? '-' : pct + '%') + '</b></div><div class="bar"><i style="width:' + pct + '%"></i></div></div>';
      }).join('') + '</div>' +
        ((sc.activeDarts || []).length ? '<p class="hint mt10">Latest dart on the board: <b>' + esc(sc.activeDarts[sc.activeDarts.length - 1].label) + '</b> with ' + C.formatPct(sc.activeDarts[sc.activeDarts.length - 1].confidence) + ' score confidence.</p>' : '<p class="hint mt10">Confidence values come from the last confirmed detection. They stay empty until a dart is detected.</p>');
    }
    if ($('diagCal')) {
      $('diagCal').innerHTML = kvRow('Calibration', sc.calibrated ? (sc.calibrationName || 'Calibrated') + ' \u00b7 ' + C.formatPct(sc.calibrationQuality) : 'Not calibrated') +
        kvRow('Camera status', sc.scanning ? 'Scanning' : 'Off') +
        kvRow('Camera moved', sc.cameraMoved ? 'Yes - detections paused' : 'No') +
        kvRow('Camera match', C.formatPct(sc.cameraCorrelation)) +
        kvRow('Lens distortion', 'k1 ' + C.formatNum(sc.distortionK1, 2) + ' \u00b7 k2 ' + C.formatNum(sc.distortionK2, 2)) +
        kvRow('Guide', sc.guideMessage || '-') +
        kvRow('Frame count', C.formatInt(sc.frameCount)) +
        kvRow('Last process time', C.formatMs(sc.lastProcessMs)) +
        kvRow('Last event', sc.lastEvent || '-');
      (sc.warnings || []).forEach(function (w) { $('diagCal').innerHTML += '<div class="warning-row mt10">' + esc(w) + '</div>'; });
    }
    drawDiagGraph();
    renderSelfTest();
  }
  function drawDiagGraph() {
    var cv = $('diagCanvas');
    if (!cv) return;
    var d = ((S && S.scan) || {}).diagnostics || {};
    var hist = d.history || [];
    var c = prepCanvas(cv);
    var ctx = c.ctx, w = c.w, h = c.h;
    var muted = cssVar('--muted') || '#9aa1ab';
    var line = cssVar('--line') || '#2a2e34';
    var accent = cssVar('--accent') || '#e5484d';
    var info = cssVar('--info') || '#5b9cf6';
    var warn = cssVar('--warn') || '#e8a33d';
    var padL = 34, padR = 10, padT = 10, padB = 20;
    var iw = Math.max(10, w - padL - padR), ih = Math.max(10, h - padT - padB);
    if (hist.length < 2) {
      ctx.strokeStyle = line; ctx.lineWidth = 1;
      for (var g = 0; g <= 3; g++) { var gy0 = padT + ih * g / 3; ctx.beginPath(); ctx.moveTo(padL, gy0); ctx.lineTo(w - padR, gy0); ctx.stroke(); }
      ctx.fillStyle = muted; ctx.font = '12px -apple-system, Segoe UI, Roboto, sans-serif'; ctx.textAlign = 'center';
      ctx.fillText('Waiting for scanner samples while the camera is scanning', w / 2, h / 2);
      ctx.textAlign = 'left';
      if ($('diagGraphHint')) $('diagGraphHint').textContent = 'Graph updates while the camera is scanning.';
      return;
    }
    function series(key) { return hist.map(function (p) { var n = Number(p[key]); return isFinite(n) ? n : 0; }); }
    var fpsVals = series('fps'), latVals = series('latency'), cpuVals = series('cpu');
    var maxFps = Math.max(10, Math.ceil(Math.max.apply(null, fpsVals) / 5) * 5);
    var maxLat = Math.max(10, Math.ceil(Math.max.apply(null, latVals) / 5) * 5);
    ctx.strokeStyle = line; ctx.lineWidth = 1;
    ctx.fillStyle = muted; ctx.font = '10.5px -apple-system, Segoe UI, Roboto, sans-serif';
    for (var g = 0; g <= 3; g++) {
      var gy = padT + ih * g / 3;
      ctx.beginPath(); ctx.moveTo(padL, gy); ctx.lineTo(w - padR, gy); ctx.stroke();
      ctx.fillText(String(Math.round(100 - 100 * g / 3)), 2, gy + 3);
    }
    function px(i) { return padL + (hist.length === 1 ? iw / 2 : i * iw / (hist.length - 1)); }
    function drawSeries(vals, max, color) {
      ctx.beginPath();
      vals.forEach(function (v, i) { var x = px(i), y = padT + ih - C.clamp(v / max, 0, 1) * ih; if (i === 0) ctx.moveTo(x, y); else ctx.lineTo(x, y); });
      ctx.strokeStyle = color; ctx.lineWidth = 1.9; ctx.lineJoin = 'round'; ctx.stroke();
    }
    drawSeries(fpsVals, maxFps, accent);
    drawSeries(latVals, maxLat, info);
    drawSeries(cpuVals, 100, warn);
    ctx.fillStyle = muted;
    ctx.fillText(C.formatClock(hist[0].t), padL, h - 4);
    ctx.textAlign = 'right'; ctx.fillText(C.formatClock(hist[hist.length - 1].t), w - padR, h - 4); ctx.textAlign = 'left';
    if ($('diagGraphHint')) $('diagGraphHint').textContent = hist.length + ' samples \u00b7 scales: FPS 0-' + maxFps + ', latency 0-' + maxLat + ' ms, CPU 0-100 %.';
  }
  function renderSelfTest() {
    var host = $('selfTestResults');
    if (!host) return;
    var btn = $('btnSelfTest');
    if (btn) { btn.disabled = ui.selfTestRunning; btn.textContent = ui.selfTestRunning ? 'Running...' : 'Run scanner self-test'; }
    var sum = $('selfTestSummary');
    if (ui.selfTestRunning) {
      host.innerHTML = '<div class="empty">Running the scanner self-test on synthetic frames...</div>';
      if (sum) sum.textContent = 'Running...';
      return;
    }
    var r = ui.selfTest;
    if (!r) {
      host.innerHTML = '<div class="empty">Not run yet. The self-test checks the calibration round trip, the lens distortion model, synthetic dart detection and noise rejection.</div>';
      if (sum) sum.textContent = 'Not run yet';
      return;
    }
    if (r.error) { host.innerHTML = '<div class="warning-row">' + esc(r.error) + '</div>'; if (sum) sum.textContent = 'Failed to run'; return; }
    var items = r.items || [];
    var passedCount = r.passedCount != null ? r.passedCount : items.filter(function (x) { return x.passed; }).length;
    if (sum) sum.textContent = passedCount + '/' + (r.total != null ? r.total : items.length) + ' passed \u00b7 ' + C.formatMs(r.totalMs);
    host.innerHTML = items.map(function (it) {
      return '<div class="selftest-item">' + (it.passed ? chip('PASS', 'ok', true) : chip('FAIL', 'bad', true)) +
        '<div class="sti-main"><div class="sti-name">' + esc(it.name || it.id) + '</div><div class="sti-detail">' + esc(it.detail || '') + '</div></div>' +
        '<div class="sti-ms">' + C.formatMs(it.durationMs) + '</div></div>';
    }).join('');
  }
  function runSelfTest() {
    if (ui.selfTestRunning) return;
    ui.selfTestRunning = true;
    renderSelfTest();
    api('POST', '/api/diagnostics/selftest', {}).then(function (res) {
      ui.selfTestRunning = false;
      if (!res.ok || res.json.error) {
        ui.selfTest = { error: apiMessage(res, 'Self-test failed') };
        toast(ui.selfTest.error, 'err');
      } else {
        ui.selfTest = res.json;
        toast('Self-test ' + (res.json.passed ? 'passed' : 'has failures'), res.json.passed ? 'ok' : 'warn');
      }
      if (ui.activeTab === 'diagnostics') renderDiagnostics();
    });
  }
  function stamp() {
    var d = new Date();
    function p(x) { return (x < 10 ? '0' : '') + x; }
    return d.getFullYear() + p(d.getMonth() + 1) + p(d.getDate()) + '-' + p(d.getHours()) + p(d.getMinutes()) + p(d.getSeconds());
  }
  function downloadBlob(blob, name) {
    var url = URL.createObjectURL(blob);
    var a = document.createElement('a');
    a.href = url; a.download = name; document.body.appendChild(a); a.click();
    setTimeout(function () { try { document.body.removeChild(a); URL.revokeObjectURL(url); } catch (e) { } }, 600);
  }
  function exportDiagnostics() {
    fetch('/api/diagnostics/logs', { headers: authHeaders() }).then(function (r) {
      if (!r.ok) throw new Error('HTTP ' + r.status);
      return r.blob();
    }).then(function (blob) {
      downloadBlob(blob, 'dartlens-diagnostics-' + stamp() + '.txt');
      toast('Diagnostics exported', 'ok');
    }).catch(function (e) { toast('Could not export diagnostics: ' + (e && e.message ? e.message : e), 'err'); });
  }

  // ---------------------------------------------------------------- benchmark screen
  function bTbl(headers, rows) {
    return '<div class="table-wrap"><table class="tbl"><thead><tr>' + headers.map(function (h) { return '<th>' + esc(h) + '</th>'; }).join('') + '</tr></thead><tbody>' +
      rows.map(function (r) { return '<tr>' + r.map(function (c) { return '<td>' + esc(c == null ? '-' : String(c)) + '</td>'; }).join('') + '</tr>'; }).join('') + '</tbody></table></div>';
  }
  function bSection(title, hint, body) {
    return '<div class="card"><div class="card-head"><h2>' + esc(title) + '</h2>' + (hint ? '<span class="hint">' + esc(hint) + '</span>' : '') + '</div>' + body + '</div>';
  }
  function bMissing(what) { return '<div class="bench-section-missing">' + esc(what) + ' not present in this benchmark file. Run the benchmark again to generate it.</div>'; }
  function bChecks(rows) {
    return '<div class="list">' + rows.map(function (r) {
      var ok = r[1];
      var badge = ok === null || ok === undefined ? '' : (ok ? '<span class="chip ok sm">ok</span> ' : '<span class="chip bad sm">check</span> ');
      return '<div class="kv"><span class="k">' + esc(r[0]) + '</span><span class="v">' + badge + esc(r[2] == null ? '' : String(r[2])) + '</span></div>';
    }).join('') + '</div>';
  }
  function bBars(items) {
    var max = 1;
    items.forEach(function (it) { var v = Number(it.value); if (isFinite(v) && v > max) max = v; });
    return '<div class="bars">' + items.map(function (it) {
      var v = Number(it.value); if (!isFinite(v)) v = 0;
      return '<div class="bar-row"><span class="bl">' + esc(it.label) + '</span><span class="bar"><i style="width:' + Math.round(C.clamp(v / max, 0, 1) * 100) + '%"></i></span><span class="bv">' + esc(it.text != null ? it.text : String(it.value)) + '</span></div>';
    }).join('') + '</div>';
  }
  function loadBenchmark() {
    if (ui.bench && Date.now() - ui.benchLoadedAt < 3000) { renderBenchmark(ui.bench); return; }
    api('GET', '/api/benchmark?t=' + Date.now()).then(function (res) {
      if (!res.ok || !res.json || res.json.error) {
        if ($('benchRoot')) $('benchRoot').innerHTML = '<div class="card"><div class="empty">Could not load benchmark results: ' + esc(apiMessage(res, 'unknown error')) + '</div></div>';
        return;
      }
      ui.bench = res.json;
      ui.benchLoadedAt = Date.now();
      renderBenchmark(res.json);
    });
  }
  function renderBenchmark(b) {
    var root = $('benchRoot');
    if (!root) return;
    var env = b.environment || {};
    var caveat = $('benchCaveat');
    if (caveat) {
      var genMs = b.generatedAt ? Date.parse(b.generatedAt) : NaN;
      var gen = isFinite(genMs) ? C.formatTime(genMs) : (b.generatedAt || '-');
      caveat.innerHTML = '<div><b>Synthetic data only.</b> ' + esc(b.note || 'These numbers measure the pipeline on frames rendered by SyntheticBoard. They do not measure accuracy on a real camera or a real dartboard.') +
        '<br><span class="small">Generated ' + esc(gen) + ' \u00b7 schema ' + esc(String(b.schema != null ? b.schema : '-')) + ' \u00b7 ' + esc(String(b.dataKind || '-')) + ' \u00b7 JVM ' + esc(String(env.jvm || '-')) + ' \u00b7 ' + esc(String(env.os || '-')) + ' \u00b7 ' + esc(String(env.cpus != null ? env.cpus : '-')) + ' CPUs \u00b7 run took ' + C.formatMs(b.durationMs) + '</span></div>';
    }
    var all = b.allSegments || {};
    var lat = b.latency || {};
    var html = '';
    html += '<div class="bench-hero">' +
      kpi('Exact score accuracy', C.formatInt(all.correct) + ' / ' + C.formatInt(all.total), C.formatPct(all.scoreAccuracy) + ' \u00b7 ' + C.formatInt(all.missed) + ' missed \u00b7 ' + C.formatInt(all.extraEvents) + ' extra', all.scoreAccuracy >= 0.95 ? 'ok' : 'warn') +
      kpi('Mean tip error', C.formatMm(all.meanTipErrorMm), 'median ' + C.formatMm(all.medianTipErrorMm) + ' \u00b7 p95 ' + C.formatMm(all.p95TipErrorMm) + ' \u00b7 max ' + C.formatMm(all.maxTipErrorMm)) +
      kpi('Auto-accept coverage', C.formatPct(all.autoAcceptCoverage), C.formatInt(all.autoAccepted) + ' accepted \u00b7 ' + C.formatInt(all.autoAcceptedCorrect) + ' correct', all.autoAccepted === all.autoAcceptedCorrect ? 'ok' : 'bad') +
      kpi('Mean detection latency', C.formatMs(lat.meanMs), 'median ' + C.formatMs(lat.medianMs) + ' \u00b7 p95 ' + C.formatMs(lat.p95Ms) + ' \u00b7 ' + C.formatInt(lat.frames) + ' frames') +
      '</div>';

    // Segment and ring coverage
    var ringBody = bTbl(['Suite', 'Attempts', 'Detected', 'Correct', 'Auto accepted', 'Auto correct', 'Mean tip error'], [
      ['All segments', all.total, all.detected, all.correct, all.autoAccepted, all.autoAcceptedCorrect, C.formatMm(all.meanTipErrorMm)]
    ]);
    if (b.rings && b.rings.rings) {
      ringBody += '<div class="table-wrap mt10"><table class="tbl"><thead><tr><th>Ring</th><th>Attempts</th><th>Detected</th><th>Correct</th><th>Auto accepted</th><th>Auto correct</th><th>Mean tip error</th></tr></thead><tbody>' +
        b.rings.rings.map(function (r) {
          return '<tr><td>' + esc(r.ring) + '</td><td>' + C.formatInt(r.attempts) + '</td><td>' + C.formatInt(r.detected) + '</td><td>' + C.formatInt(r.correct) + '</td><td>' + C.formatInt(r.autoAccepted) + '</td><td>' + C.formatInt(r.autoAcceptedCorrect) + '</td><td>' + C.formatMm(r.meanTipErrorMm) + '</td></tr>';
        }).join('') + '</tbody></table></div>';
      ringBody += '<p class="hint mt6">Ring suite: ' + C.formatInt(b.rings.correct) + '/' + C.formatInt(b.rings.total) + ' correct \u00b7 ' + C.formatInt(b.rings.autoAcceptedCorrect) + '/' + C.formatInt(b.rings.autoAccepted) + ' auto-accepted were correct.</p>';
    } else ringBody += bMissing('Ring coverage');
    if (all.failures && all.failures.length) ringBody += '<div class="section-title">Segment failures</div><div class="list">' + all.failures.map(function (f) { return '<div class="warning-row">' + esc(f) + '</div>'; }).join('') + '</div>';
    html += bSection('Segment and ring coverage', 'Every scoring segment and each ring at several sectors', ringBody);

    // Near boundaries
    var nb = b.nearBoundaries || {};
    var nbBody = '<div class="kpi-grid">' + kpi('Boundary darts', C.formatInt(nb.total)) + kpi('Correct', C.formatInt(nb.correct), C.formatPct(nb.total ? nb.correct / nb.total : 0)) + kpi('Flagged for review', C.formatInt(nb.flaggedForReview)) + kpi('Wrong auto-accepted', C.formatInt(nb.wrongAutoAccepted), 'must stay 0', nb.wrongAutoAccepted === 0 ? 'ok' : 'bad') + kpi('Not detected', C.formatInt(nb.notDetected)) + '</div>';
    if (nb.rows && nb.rows.length) nbBody += '<div class="list mt10">' + nb.rows.map(function (r) { return '<div class="kv"><span class="k">' + esc(r) + '</span></div>'; }).join('') + '</div>';
    html += bSection('Near segment boundaries', 'Darts close to the scoring wires', nbBody);

    // Lighting, noise, camera movement, occlusion
    var li = b.lighting || {};
    var ns = b.noiseAndShadow || {};
    var cm = b.cameraMovement || {};
    var oc = b.occlusion || {};
    var envBody = bChecks([
      ['Lighting change: false darts', li.falseDartsOnLightingChange === 0, C.formatInt(li.falseDartsOnLightingChange)],
      ['Lighting change: dart still detected', !!li.dartDetectedAfterLightChange, li.dartDetectedAfterLightChange ? 'yes' : 'no'],
      ['Lighting change: score correct', !!li.scoreCorrectAfterLightChange, li.scoreCorrectAfterLightChange ? 'yes' : 'no'],
      ['Lighting flicker: duplicate events', li.duplicateEventsDuringFlicker === 0, C.formatInt(li.duplicateEventsDuringFlicker)],
      ['Harsh shadow: darts detected', ns.harshShadowDetected === ns.harshShadowDarts, C.formatInt(ns.harshShadowDetected) + '/' + C.formatInt(ns.harshShadowDarts)],
      ['Harsh shadow: scores correct', ns.harshShadowCorrect === ns.harshShadowDarts, C.formatInt(ns.harshShadowCorrect) + '/' + C.formatInt(ns.harshShadowDarts)],
      ['Harsh shadow: extra events', ns.harshShadowExtraEvents === 0, C.formatInt(ns.harshShadowExtraEvents)],
      ['Noise only: false darts in ' + C.formatInt(ns.noiseOnlyFrames) + ' frames', ns.noiseOnlyFalseDarts === 0, C.formatInt(ns.noiseOnlyFalseDarts)]
    ]);
    if (ns.shadowRows && ns.shadowRows.length) envBody += '<div class="section-title">Shadow rows</div>' + bTbl(['Result'], ns.shadowRows.map(function (r) { return [r]; }));
    envBody += '<div class="section-title">Camera movement</div>' + bChecks([
      ['Camera moved events', cm.cameraMovedEvents >= 1, C.formatInt(cm.cameraMovedEvents)],
      ['Darts accepted while moved (must be 0)', cm.dartsAcceptedWhileMoved === 0, C.formatInt(cm.dartsAcceptedWhileMoved)],
      ['Camera restored events', cm.cameraRestoredEvents >= 1, C.formatInt(cm.cameraRestoredEvents)],
      ['Dart detected after restore', !!cm.dartDetectedAfterRestore, cm.dartDetectedAfterRestore ? 'yes' : 'no'],
      ['Score correct after restore', !!cm.scoreCorrectAfterRestore, cm.scoreCorrectAfterRestore ? 'yes' : 'no'],
      ['Shift score same view / one dart / moved camera', cm.shiftScoreMovedCamera < cm.shiftThreshold && cm.shiftScoreSameView > cm.shiftThreshold, C.formatNum(cm.shiftScoreSameView, 3) + ' / ' + C.formatNum(cm.shiftScoreWithDart, 3) + ' / ' + C.formatNum(cm.shiftScoreMovedCamera, 3) + ' (threshold ' + C.formatNum(cm.shiftThreshold, 2) + ')']
    ]);
    envBody += '<div class="section-title">Occlusion</div>' + bChecks([
      ['First dart detected', !!oc.firstDartDetected, oc.firstDartDetected ? 'yes' : 'no'],
      ['Darts visible while overlapped', null, C.formatInt(oc.dartsVisibleWhileOverlapped)],
      ['Hidden dart visible after front dart removed', !!oc.dartVisibleAfterFrontDartRemoved, oc.dartVisibleAfterFrontDartRemoved ? 'yes' : 'no'],
      ['Revealed score correct', !!oc.revealedScoreCorrect, oc.revealedScoreCorrect ? 'yes' : 'no'],
      ['Revealed dart reported as recovered', null, oc.revealedReportedAsRecovered ? 'yes' : 'no'],
      ['Recovered dart auto-accepted (must be no)', oc.recoveredAutoAccepted === false, oc.recoveredAutoAccepted ? 'yes' : 'no']
    ]);
    html += bSection('Lighting, noise, shadows, movement and occlusion', 'Robustness scenarios', envBody);

    // Auto calibration
    var ac = b.autoCalibration || {};
    var acBody = ac.cameras && ac.cameras.length ? bTbl(['Camera', 'Quality', 'Max board error mm', 'Time ms', 'Dart truth', 'Dart detected', 'Bed correct', 'Notes'], ac.cameras.map(function (c) {
      return [c.camera, C.formatNum(c.quality, 2), C.formatNum(c.maxBoardErrorMm, 2), C.formatNum(c.timeMs, 1), c.dartTruth, c.dartDetected, c.dartBedCorrect ? 'yes' : 'no', c.notes || ''];
    })) : bMissing('Auto calibration');
    var aq = ac.autoAcquire || {};
    if (aq.rows && aq.rows.length) {
      acBody += '<div class="section-title">Automatic acquisition (no centring, no button press)</div>' +
        '<p class="small">Two matching detections apply the board: ' + C.formatInt(aq.appliedCameras) + ' of ' + C.formatInt(aq.cameras) + ' camera poses, including the off-centre pose. First frame applied: ' + C.formatInt(aq.firstFrameApplied) + ' (must be 0).</p>' +
        bTbl(['Camera', 'Quality', 'Centre x', 'Centre y', 'First frame applied', 'Applied after 2 frames'], aq.rows.map(function (c) {
          return [c.camera, C.formatNum(c.quality, 2), C.formatNum(c.centerX, 2), C.formatNum(c.centerY, 2), c.firstFrameApplied ? 'yes' : 'no', c.applied ? 'yes' : 'no'];
        }));
    }
    html += bSection('Auto calibration', 'Board detection on four camera poses (one off-centre)', acBody);

    // Multi-view fusion
    var mv = b.multiViewFusion || {};
    var mvBody = '<div class="kpi-grid">' + kpi('Views agreeing', C.formatInt(mv.viewsAgreeing)) + kpi('Error single-view mean', C.formatMm(mv.errorSingleViewMeanMm)) + kpi('Error fused', C.formatMm(mv.errorFusedMm)) + kpi('Fused confidence', C.formatNum(mv.fusedConfidence, 2)) + kpi('Outlier views kept separate', C.formatInt(mv.outlierViewsKeptSeparate)) + '</div>';
    html += bSection('Multi-view fusion', 'Combining observations from several cameras', mvBody);

    // Multiple darts and removal
    var md = b.multipleDarts || {};
    var rm = b.removal || {};
    var mdBody = b.removal ? '' : '';
    mdBody = '<div class="kpi-grid">' + kpi('Darts thrown', C.formatInt(md.darts)) + kpi('Landing events', C.formatInt(md.landingEvents)) + kpi('Active darts at end', C.formatInt(md.activeDarts)) + kpi('Correct darts', C.formatInt(md.correctDarts) + '/' + C.formatInt(md.darts), 'matched by score and position', md.correctDarts === md.darts ? 'ok' : 'warn') + kpi('Duplicates', C.formatInt(md.duplicates), 'must stay 0', md.duplicates === 0 ? 'ok' : 'bad') + '</div>';
    if (md.details && md.details.length) mdBody += '<div class="section-title">Multiple dart details</div>' + bTbl(['Truth', 'Detected', 'Error mm', 'Confidence', 'Recovered'], md.details.map(function (d) { return [d.truth, d.detected, C.formatNum(d.errorMm, 2), C.formatNum(d.confidence, 2), d.recovered ? 'yes' : 'no']; }));
    mdBody += '<div class="section-title">Dart removal</div>' + bChecks([
      ['Darts landed after throw', null, C.formatInt(rm.landedAfterThrow) + ' of ' + C.formatInt(rm.darts)],
      ['Removal events for one removed dart', rm.removalEventsForOneRemovedDart === 1, C.formatInt(rm.removalEventsForOneRemovedDart)],
      ['Correct dart reported removed', !!rm.removedDartCorrect, rm.removedDartCorrect ? 'yes' : 'no'],
      ['Active darts after one removal', null, C.formatInt(rm.activeAfterOneRemoval)],
      ['Extra landings on removal (must be 0)', rm.extraLandingsOnRemoval === 0, C.formatInt(rm.extraLandingsOnRemoval)],
      ['Remaining scores correct', !!rm.remainingScoresCorrect, rm.remainingScoresCorrect ? 'yes' : 'no'],
      ['All three removed', rm.allThreeRemoved ? 'yes' : 'no', C.formatInt(rm.activeAfterAllRemoved) + ' active at end']
    ]);
    var trk = md.tracking || {};
    if (md.tracking) {
      mdBody += '<div class="section-title">Tracking robustness</div>' + '<div class="kpi-grid">' +
        kpi('Resting dart jitter (std X / Y)', C.formatNum(trk.jitterStdXmm, 3) + ' / ' + C.formatNum(trk.jitterStdYmm, 3) + ' mm', C.formatInt(trk.jitterFrames) + ' held frames', 'ok') +
        kpi('Short loss keeps the track', trk.briefLossSameTrack && trk.briefLossExtraLandings === 0 ? 'yes' : 'no', 'new landings ' + C.formatInt(trk.briefLossExtraLandings) + ', removals ' + C.formatInt(trk.briefLossRemovals), trk.briefLossSameTrack ? 'ok' : 'warn') +
        kpi('Close darts (' + C.formatNum(trk.closeDartGapMm, 0) + ' mm apart)', C.formatInt(trk.closeDartsDetected) + '/2', C.formatInt(trk.closeDartsActive) + ' active', trk.closeDartsDetected === 2 ? 'ok' : 'warn') +
        kpi('Pull-out from a cluster', trk.clusterRemovedCorrect ? 'only that dart' : 'wrong', C.formatInt(trk.clusterActiveAfterPull) + ' active after, ' + C.formatInt(trk.clusterExtraLandings) + ' new landings', trk.clusterRemovedCorrect ? 'ok' : 'bad') +
        '</div>';
    }
    html += bSection('Multiple darts and removal', 'Clustered darts, duplicates and pull-out', mdBody);

    // Lens distortion
    var ld = b.lensDistortion || {};
    var ldBody = '<div class="kpi-grid">' + kpi('Synthetic lens k1 / k2', C.formatNum(ld.k1, 2) + ' / ' + C.formatNum(ld.k2, 2), 'Brown radial model') +
      kpi('Coordinate error with model', C.formatMm(ld.coordinateMeanErrorWithModelMm), Math.round(Number(ld.coordinatePoints) || 0) + ' board points', 'accent') +
      kpi('Coordinate error without model', C.formatMm(ld.coordinateMeanErrorWithoutModelMm), 'same points, no correction', ld.coordinateMeanErrorWithoutModelMm > ld.coordinateMeanErrorWithModelMm ? 'warn' : '') +
      kpi('Darts scored with model', C.formatInt(ld.correctWithModel) + '/' + C.formatInt(ld.darts), C.formatInt(ld.detectedWithModel) + ' detected \u00b7 mean tip error ' + C.formatMm(ld.meanTipErrorWithModelMm), ld.darts ? ld.correctWithModel === ld.darts ? 'ok' : 'warn' : '') +
      kpi('Darts scored without model', C.formatInt(ld.correctWithoutModel) + '/' + C.formatInt(ld.darts), C.formatInt(ld.detectedWithoutModel) + ' detected \u00b7 mean tip error ' + C.formatMm(ld.meanTipErrorWithoutModelMm)) +
      kpi('Auto calibration on distorted frame', ld.autoDetected ? C.formatNum(ld.autoQuality, 2) : 'failed', 'max board error ' + C.formatMm(ld.autoMaxBoardErrorMm) + ' (rectilinear assumption)') + '</div>' +
      '<div class="section-title">Coordinate error comparison (mean mm)</div>' + bBars([
        { label: 'With model', value: ld.coordinateMeanErrorWithModelMm, text: C.formatMm(ld.coordinateMeanErrorWithModelMm) },
        { label: 'Without model', value: ld.coordinateMeanErrorWithoutModelMm, text: C.formatMm(ld.coordinateMeanErrorWithoutModelMm) },
        { label: 'Tip error with', value: ld.meanTipErrorWithModelMm, text: C.formatMm(ld.meanTipErrorWithModelMm) },
        { label: 'Tip error without', value: ld.meanTipErrorWithoutModelMm, text: C.formatMm(ld.meanTipErrorWithoutModelMm) }
      ]);
    html += bSection('Lens distortion', 'Radial distortion model on a distorted synthetic camera', b.lensDistortion ? ldBody : bMissing('Lens distortion'));

    // Latency
    var latBody = '<div class="kpi-grid">' + kpi('Mean', C.formatMs(lat.meanMs)) + kpi('Median', C.formatMs(lat.medianMs)) + kpi('p95', C.formatMs(lat.p95Ms)) + kpi('Max', C.formatMs(lat.maxMs)) + kpi('Frames', C.formatInt(lat.frames)) + kpi('Threads', C.formatInt(lat.threads)) + '</div>' +
      bBars([{ label: 'Mean', value: lat.meanMs, text: C.formatMs(lat.meanMs) }, { label: 'Median', value: lat.medianMs, text: C.formatMs(lat.medianMs) }, { label: 'p95', value: lat.p95Ms, text: C.formatMs(lat.p95Ms) }, { label: 'Max', value: lat.maxMs, text: C.formatMs(lat.maxMs) }]) +
      '<p class="hint mt6">Measured on ' + esc(String(lat.resolution || 'synthetic frames')) + ' in ' + esc(String((b.environment || {}).os || 'the benchmark environment')) + '. Host timings vary with CPU and thermal state.</p>';
    html += bSection('Detection latency', 'ScannerSession.process on synthetic frames', latBody);
    root.innerHTML = html;
  }

  // ---------------------------------------------------------------- actions and settings
  function hostWith(key, value) {
    var out = {};
    var src = hostInfo();
    for (var k in src) out[k] = src[k];
    out[key] = value;
    return out;
  }
  function saveSettings(payload, msgId, okText) {
    return api('POST', '/api/settings', payload).then(function (res) {
      var msg = apiMessage(res, res.ok ? (okText || 'Settings saved') : 'Could not save settings');
      if (msgId) setMsg(msgId, msg, res.ok ? 'ok' : 'err');
      if (!res.ok) toast(msg, 'err');
      else if (okText) toast(msg, 'ok');
      return res;
    });
  }
  function changeAppearance(key, value) {
    applyVisuals(hostWith(key, value));
    saveSettings((function () { var p = {}; p[key] = value; return p; })(), 'appearanceMsg', null).then(function (res) {
      if (!res.ok && S) applyVisuals(S.host || {});
    });
  }
  function throwLabel(label) {
    var seg = C.normalizeSegment(label);
    if (!seg) { toast('Unknown segment: ' + label, 'err'); return; }
    if (!S || !S.game) { toast('No active game. Start a match first.', 'err'); return; }
    api('POST', '/api/game/throw', { label: seg }).then(function (res) {
      toast(apiMessage(res, 'Throw recorded'), res.ok ? 'ok' : 'err');
    });
  }
  function copyText(text) {
    function fallback() {
      try {
        var ta = document.createElement('textarea');
        ta.value = text; ta.style.position = 'fixed'; ta.style.opacity = '0';
        document.body.appendChild(ta); ta.select();
        document.execCommand('copy');
        document.body.removeChild(ta);
        toast('Copied: ' + text, 'ok');
      } catch (e) { toast('Could not copy automatically. Select the address manually.', 'err'); }
    }
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(function () { toast('Copied: ' + text, 'ok'); }, fallback);
    } else fallback();
  }
  function downloadBackup() {
    fetch('/api/backup', { headers: authHeaders() }).then(function (r) {
      if (!r.ok) throw new Error('HTTP ' + r.status);
      return r.blob();
    }).then(function (blob) {
      downloadBlob(blob, 'dartlens-backup-' + stamp() + '.json');
      setMsg('dataMsg', 'Backup downloaded.', 'ok');
      toast('Backup downloaded', 'ok');
    }).catch(function (e) {
      setMsg('dataMsg', 'Could not download backup: ' + (e && e.message ? e.message : e), 'err');
      toast('Backup failed', 'err');
    });
  }
  function readRestoreFile() {
    var input = $('restoreFile');
    var file = input && input.files && input.files[0];
    if (!file) return;
    var reader = new FileReader();
    reader.onload = function () {
      ui.restoreText = String(reader.result || '');
      ui.restoreName = file.name;
      var valid = false;
      try { var parsed = JSON.parse(ui.restoreText); valid = !!(parsed && typeof parsed === 'object'); } catch (e) { valid = false; }
      if ($('btnRestore')) $('btnRestore').disabled = !valid;
      setMsg('dataMsg', valid ? ('Selected ' + file.name + ' (' + Math.max(1, Math.round(ui.restoreText.length / 1024)) + ' kB). Press Restore selected backup to apply it.') : ('Selected file is not valid JSON: ' + file.name), valid ? 'ok' : 'err');
    };
    reader.onerror = function () { setMsg('dataMsg', 'Could not read the selected file', 'err'); };
    reader.readAsText(file);
  }
  function restoreBackup() {
    if (!ui.restoreText) { toast('Choose a backup file first', 'err'); return; }
    var parsed;
    try { parsed = JSON.parse(ui.restoreText); } catch (e) { setMsg('dataMsg', 'Backup file is not valid JSON', 'err'); return; }
    confirmModal('Restore backup?', 'This replaces all matches, throws, calibration profiles and settings on the phone with the backup "' + ui.restoreName + '". This cannot be undone.', function () {
      api('POST', '/api/restore', parsed).then(function (res) {
        var msg = apiMessage(res, res.ok ? 'Backup restored' : 'Restore failed');
        setMsg('dataMsg', msg, res.ok ? 'ok' : 'err');
        toast(msg, res.ok ? 'ok' : 'err');
        if (res.ok) {
          ui.restoreText = null; ui.restoreName = '';
          if ($('btnRestore')) $('btnRestore').disabled = true;
          if ($('restoreFile')) $('restoreFile').value = '';
          ui.calLoaded = false; ui.dashData.loadedAt = 0; ui.dashLoadedOnce = false;
          if (ui.activeTab === 'calibration') loadCalibrations();
          if (ui.activeTab === 'history') loadHistory();
          if (ui.activeTab === 'stats') loadStats();
          if (ui.activeTab === 'dashboard') loadDashboardData();
        }
      });
    });
  }

  function handleAction(action, el, ev) {
    var id = el.getAttribute('data-id');
    var label;
    switch (action) {
      case 'confirm-yes': {
        var cb = ui.confirmCb;
        ui.confirmCb = null;
        closeModal();
        if (cb) cb();
        break;
      }
      case 'seg-pick': {
        var pick = ui.pickCb;
        var seg = el.getAttribute('data-seg');
        ui.pickCb = null;
        closeModal();
        if (pick) pick(seg);
        break;
      }
      case 'open-tab': switchTab(el.getAttribute('data-tab')); break;
      case 'open-game': openGame(el.getAttribute('data-id')); break;
      case 'pick-throw': segmentPicker('Select a throw', null, function (l) { throwLabel(l); }); break;
      case 'throw-label': throwLabel(el.getAttribute('data-label')); break;
      case 'accept-pending': postAction('/api/pending/' + encodeURIComponent(id) + '/accept', {}, 'Accepted'); break;
      case 'reject-pending': postAction('/api/pending/' + encodeURIComponent(id) + '/reject', {}, 'Rejected'); break;
      case 'correct-pending': segmentPicker('Correct dart', el.getAttribute('data-label'), function (l) { postAction('/api/pending/' + encodeURIComponent(id) + '/accept', { label: l }, 'Accepted'); }); break;
      case 'widget-move': ui.dashOrder = C.moveWidget(ui.dashOrder, el.getAttribute('data-widget'), Number(el.getAttribute('data-dir')) || 1); saveDashPrefs(); break;
      case 'widget-hide':
      case 'widget-show': ui.dashHidden = C.toggleHidden(ui.dashHidden, el.getAttribute('data-widget')); saveDashPrefs(); break;
      case 'widget-reset': ui.dashOrder = C.DEFAULT_WIDGET_ORDER.slice(); ui.dashHidden = []; saveDashPrefs(); break;
      case 'widget-done': ui.editingDash = false; renderDashboard(); break;
      case 'resume-game': api('POST', '/api/game/resume', {}).then(function (res) { toast(apiMessage(res, res.ok ? 'Match resumed' : 'Could not resume'), res.ok ? 'ok' : 'err'); if (res.ok) { onCommandDone('/api/game/resume'); switchTab('game'); } }); break;
      case 'game-undo': postAction('/api/game/undo', {}, 'Undo done'); break;
      case 'game-redo': postAction('/api/game/redo', {}, 'Redo done'); break;
      case 'correct-last': {
        var ts = (S && S.game && S.game.throws) || [];
        var lastLabel = ts.length ? ts[ts.length - 1].label : null;
        segmentPicker('Correct last throw', lastLabel, function (l) { postAction('/api/game/correct', { label: l }, 'Corrected'); });
        break;
      }
      case 'game-rematch': ui.lastScores = {}; postAction('/api/game/rematch', {}, 'Rematch started'); break;
      case 'game-end': postAction('/api/game/end', {}, 'Match closed'); break;
      case 'reload-history': loadHistory(); break;
      case 'cal-auto': postAction('/api/calibrate/auto', {}, 'Auto-calibration finished'); break;
      case 'cal-reset': postAction('/api/scan/reset', {}, 'Background reset'); break;
      case 'cal-confirm': postAction('/api/calibrate/confirm', {}, 'Calibration confirmed'); break;
      case 'cal-discard': postAction('/api/calibrate/discard', {}, 'Detected board discarded'); break;
      case 'cal-activate': api('POST', '/api/calibrations/' + encodeURIComponent(id) + '/activate', {}).then(function (res) { toast(apiMessage(res, 'Activated'), res.ok ? 'ok' : 'err'); if (res.ok) { ui.calLoaded = false; loadCalibrations(); } }); break;
      case 'cal-delete': {
        var name = el.getAttribute('data-name') || 'this profile';
        confirmModal('Delete calibration?', 'Delete "' + name + '"? Matches and statistics are not affected. This cannot be undone.', function () {
          api('DELETE', '/api/calibrations/' + encodeURIComponent(id)).then(function (res) { toast(apiMessage(res, 'Deleted'), res.ok ? 'ok' : 'err'); ui.calLoaded = false; loadCalibrations(); });
        });
        break;
      }
      case 'copy': copyText(el.getAttribute('data-text') || ''); break;
      case 'kick-device': {
        var dname = el.getAttribute('data-name') || 'this device';
        confirmModal('Disconnect device?', 'Disconnect "' + dname + '" from the lobby? It can rejoin with the QR code.', function () {
          postAction('/api/devices/' + encodeURIComponent(id) + '/kick', {}, 'Device disconnected');
        });
        break;
      }
      case 'set-theme': if (C.THEMES.indexOf(el.getAttribute('data-value')) >= 0) changeAppearance('theme', el.getAttribute('data-value')); break;
      case 'set-accent': if (C.ACCENTS[el.getAttribute('data-value')]) changeAppearance('accent', el.getAttribute('data-value')); break;
      case 'set-density': if (C.DENSITIES.indexOf(el.getAttribute('data-value')) >= 0) changeAppearance('density', el.getAttribute('data-value')); break;
      default: break;
    }
  }

  // ---------------------------------------------------------------- static event bindings
  function bindSlider(id, labelId, fmt) {
    var el = $(id);
    if (!el) return;
    el.addEventListener('input', function () {
      var lab = $(labelId);
      if (lab) lab.textContent = fmt(el.value);
    });
  }
  function bindStaticEvents() {
    Array.prototype.forEach.call(document.querySelectorAll('.nav-btn'), function (b) {
      b.addEventListener('click', function () { switchTab(b.getAttribute('data-tab')); });
    });
    if ($('btnAdmin')) $('btnAdmin').addEventListener('click', adminModal);
    if ($('btnDashEdit')) $('btnDashEdit').addEventListener('click', function () { ui.editingDash = !ui.editingDash; renderDashboard(); });

    if ($('liveManualForm')) $('liveManualForm').addEventListener('submit', function (ev) {
      ev.preventDefault();
      var input = $('liveThrowInput');
      var label = C.normalizeSegment(input ? input.value : '');
      if (!label) { toast('Unknown segment. Use T20, D16, 25, BULL or MISS.', 'err'); return; }
      if (!S || !S.game) { toast('No active game. Start a match first.', 'err'); return; }
      api('POST', '/api/game/throw', { label: label }).then(function (res) { toast(apiMessage(res, 'Throw recorded'), res.ok ? 'ok' : 'err'); });
      if (input) input.value = '';
    });

    if ($('statsForm')) $('statsForm').addEventListener('submit', function (ev) { ev.preventDefault(); loadStats(); });
    if ($('btnStatsClear')) $('btnStatsClear').addEventListener('click', function () {
      if ($('statsFrom')) $('statsFrom').value = '';
      if ($('statsTo')) $('statsTo').value = '';
      if ($('statsMode')) $('statsMode').value = '';
      if ($('statsPlayer')) $('statsPlayer').value = '';
      if ($('statsMatch')) $('statsMatch').value = '';
      ui.statsSelected = [];
      loadStats();
    });

    if ($('joinForm')) $('joinForm').addEventListener('submit', function (ev) {
      ev.preventDefault();
      var name = ($('joinName') && $('joinName').value.trim()) || me.name;
      if (name.length > 24) name = name.slice(0, 24);
      me.name = name;
      try { localStorage.setItem('dl_name', name); } catch (e) { }
      if (sendCmd('hello', { name: name })) {
        if ($('joinHint')) $('joinHint').textContent = 'Joined the lobby as "' + name + '". The host sees this device in the connected devices list.';
        toast('Joined as ' + name, 'ok');
      }
    });
    if ($('adminForm')) $('adminForm').addEventListener('submit', function (ev) {
      ev.preventDefault();
      if (isAdmin()) { toast('Admin rights are already active on this device', 'ok'); return; }
      var pin = $('adminPinInput') ? $('adminPinInput').value : '';
      loginWithPin(pin);
    });
    if ($('btnAdminLogout')) $('btnAdminLogout').addEventListener('click', leaveAdmin);
    if ($('btnLeaveAdmin')) $('btnLeaveAdmin').addEventListener('click', leaveAdmin);

    bindSlider('calK1', 'calK1Val', function (v) { return Number(v).toFixed(2); });
    bindSlider('calK2', 'calK2Val', function (v) { return Number(v).toFixed(2); });
    bindSlider('setSensitivity', 'setSensitivityVal', function (v) { return Math.round(Number(v)) + ' %'; });
    bindSlider('setConfidence', 'setConfidenceVal', function (v) { return Math.round(Number(v)) + ' %'; });
    bindSlider('setGuard', 'setGuardVal', function (v) { return Number(v).toFixed(1) + ' mm'; });
    bindSlider('setShift', 'setShiftVal', function (v) { return Math.round(Number(v)) + ' %'; });

    if ($('btnCalUndoPoint')) $('btnCalUndoPoint').addEventListener('click', function () { ui.calPoints.pop(); updateCalProgress(); drawOverlay('cal'); });
    if ($('btnCalClear')) $('btnCalClear').addEventListener('click', function () { ui.calPoints = []; updateCalProgress(); drawOverlay('cal'); });
    if ($('btnCalSave')) $('btnCalSave').addEventListener('click', saveManualCalibration);
    if ($('btnCalApplyDistortion')) $('btnCalApplyDistortion').addEventListener('click', function () {
      var k1 = Number($('calK1') ? $('calK1').value : 0) || 0;
      var k2 = Number($('calK2') ? $('calK2').value : 0) || 0;
      api('POST', '/api/calibrate/distortion', { k1: k1, k2: k2 }).then(function (res) {
        var msg = apiMessage(res, res.ok ? 'Lens correction applied' : 'Could not apply lens correction');
        setMsg('calMsg', msg, res.ok ? 'ok' : 'err');
        toast(msg, res.ok ? 'ok' : 'err');
        if (res.ok) { ui.calLoaded = false; loadCalibrations(); }
      });
    });

    if ($('btnExportLogs')) $('btnExportLogs').addEventListener('click', exportDiagnostics);
    if ($('btnSelfTest')) $('btnSelfTest').addEventListener('click', runSelfTest);
    if ($('btnBenchRefresh')) $('btnBenchRefresh').addEventListener('click', function () { ui.bench = null; ui.benchLoadedAt = 0; loadBenchmark(); });

    if ($('setSound')) $('setSound').addEventListener('change', function () {
      var on = $('setSound').checked;
      applyVisuals(hostWith('soundEnabled', on));
      if (on) unlockAudio();
      playSound('score');
      saveSettings({ soundEnabled: on }, 'appearanceMsg', null).then(function (res) { if (!res.ok && S) applyVisuals(S.host || {}); });
    });
    if ($('setVoiceCaller')) $('setVoiceCaller').addEventListener('change', function () {
      var on = $('setVoiceCaller').checked;
      applyVisuals(hostWith('voiceCaller', on));
      if (on && S && S.host) S.host.voiceCaller = true;
      if (on) speak('Voice caller on');
      saveSettings({ voiceCaller: on }, 'appearanceMsg', null).then(function (res) { if (!res.ok && S) applyVisuals(S.host || {}); });
    });
    if ($('setFavouriteDouble')) $('setFavouriteDouble').addEventListener('change', function () {
      var v = Number($('setFavouriteDouble').value) || 0;
      saveSettings({ favouriteDouble: v }, 'appearanceMsg', 'Favourite double saved');
    });
    if ($('setAnimations')) $('setAnimations').addEventListener('change', function () {
      var on = $('setAnimations').checked;
      applyVisuals(hostWith('animationsEnabled', on));
      saveSettings({ animationsEnabled: on }, 'appearanceMsg', null).then(function (res) { if (!res.ok && S) applyVisuals(S.host || {}); });
    });
    if ($('setStoreEval')) $('setStoreEval').addEventListener('change', function () {
      saveSettings({ storeEvaluations: $('setStoreEval').checked }, 'dataMsg');
    });

    if ($('btnSaveScanner')) $('btnSaveScanner').addEventListener('click', function () {
      var payload = {
        processingWidth: Number($('setWidth') ? $('setWidth').value : 640) || 640,
        acceptConfidence: (Number($('setConfidence') ? $('setConfidence').value : 70) || 70) / 100,
        boundaryGuardMm: Number($('setGuard') ? $('setGuard').value : 2.5) || 2.5,
        cameraShiftThreshold: (Number($('setShift') ? $('setShift').value : 92) || 92) / 100,
        scannerSensitivity: (Number($('setSensitivity') ? $('setSensitivity').value : 100) || 100) / 100,
        showGuide: $('setShowGuide') ? $('setShowGuide').checked : true,
        autoDetect: $('setAutoDetect') ? $('setAutoDetect').checked : true,
        cameraLens: $('setCameraLens') && $('setCameraLens').value === 'front' ? 'front' : 'back'
      };
      saveSettings(payload, 'scannerMsg', 'Scanner options saved').then(function (res) { if (res.ok) { ui.dashData.loadedAt = 0; } });
    });
    if ($('btnSaveHost')) $('btnSaveHost').addEventListener('click', function () {
      saveSettings({ hostName: $('setHostName') ? $('setHostName').value.trim() : '', guestPermission: $('setGuestPerm') && $('setGuestPerm').value === 'view' ? 'view' : 'control' }, 'hostMsg', 'Host settings saved');
    });
    if ($('btnSavePin')) $('btnSavePin').addEventListener('click', function () {
      var pin = $('setPin') ? $('setPin').value.trim() : '';
      if (pin && !/^\d{4,8}$/.test(pin)) { setMsg('hostMsg', 'PIN must be 4 to 8 digits, or empty to remove it.', 'err'); return; }
      saveSettings({ adminPin: pin }, 'hostMsg', pin ? 'Admin PIN saved' : 'Admin PIN removed').then(function (res) {
        if (res.ok) {
          if ($('setPin')) $('setPin').value = '';
          if (S && S.host) S.host.adminPinSet = !!pin;
          renderAdminState();
        }
      });
    });

    if ($('btnNetSavePerm')) $('btnNetSavePerm').addEventListener('click', function () {
      var v = $('netGuestPerm') && $('netGuestPerm').value === 'view' ? 'view' : 'control';
      saveSettings({ guestPermission: v }, null, 'Guest permission saved');
    });
    if ($('btnBackup')) $('btnBackup').addEventListener('click', downloadBackup);
    if ($('btnRestorePick')) $('btnRestorePick').addEventListener('click', function () { if ($('restoreFile')) $('restoreFile').click(); });
    if ($('restoreFile')) $('restoreFile').addEventListener('change', readRestoreFile);
    if ($('btnRestore')) $('btnRestore').addEventListener('click', restoreBackup);

    document.addEventListener('click', function (ev) {
      var el = closestAction(ev.target);
      if (!el) return;
      var action = el.getAttribute('data-action');
      if (action === 'modal-close') {
        if (el.classList && el.classList.contains('modal-back') && ev.target !== el) return;
        closeModal();
        return;
      }
      handleAction(action, el, ev);
    });
    document.addEventListener('change', function (ev) {
      var t = ev.target;
      if (!t || !t.getAttribute) return;
      var f = t;
      while (f && f !== document && f.tagName !== 'FORM') f = f.parentNode;
      if (f && f.getAttribute && f.getAttribute('data-form')) syncNewGameForm(f);
      var ch = t.getAttribute('data-change');
      if (ch === 'compare') {
        var name = t.getAttribute('data-player');
        if (t.checked) { if (ui.statsSelected.indexOf(name) < 0) ui.statsSelected.push(name); }
        else ui.statsSelected = ui.statsSelected.filter(function (n) { return n !== name; });
        renderCompare();
      } else if (ch === 'device-perm') {
        postAction('/api/devices/' + encodeURIComponent(t.getAttribute('data-id')) + '/permission', { permission: t.value || 'inherit' }, 'Permission updated');
      }
    });
    document.addEventListener('submit', function (ev) {
      var form = ev.target;
      if (!form || !form.getAttribute) return;
      var kind = form.getAttribute('data-form');
      if (!kind) return;
      ev.preventDefault();
      if (kind === 'quickstart' || kind === 'newgame') startNewGameFromForm(form);
      else if (kind === 'admin') {
        var pinEl = form.querySelector('[name="pin"]');
        loginWithPin(pinEl ? pinEl.value : '');
      }
    });
    document.addEventListener('pointerdown', unlockAudio, { passive: true });
    document.addEventListener('keydown', unlockAudio, { passive: true });
    window.addEventListener('resize', debounce(function () {
      Object.keys(ui.previews).forEach(function (k) { if (previewVisible(k)) drawOverlay(k); });
      redrawCharts();
    }, 150));
    try {
      var mq = window.matchMedia('(prefers-color-scheme: light)');
      if (mq && mq.addEventListener) mq.addEventListener('change', function () {
        if ((localStorage.getItem('dl_theme') || 'dark') === 'system') applyVisuals(hostInfo());
      });
    } catch (e) { }
  }
  function closestAction(node) {
    while (node && node !== document) {
      if (node.getAttribute && node.getAttribute('data-action')) return node;
      node = node.parentNode;
    }
    return null;
  }

  function initAbout() {
    var el = $('aboutBox');
    if (!el) return;
    el.innerHTML = '<p>DartLens 3.1 is an independent dart scanner and scoreboard. It finds the steel tip on the board, maps it to a score with a calibrated homography (with optional lens distortion correction), keeps every detection auditable and never accepts a low-confidence dart without asking you.</p>' +
      '<ul class="about-list"><li>No model training and no cloud service: mount the phone and point the camera. The board is detected and fitted automatically, the ring turns green and you can play. A manual Auto-calibrate check is still available.</li>' +
      '<li>New in 3.1: voice caller, play against DartBot, smart checkout routes with a favourite double and a checkout table, Shanghai mode, and best and worst doubles in statistics.</li>' +
      '<li>All data stays on the phone in a local Room database; this page is served by the phone.</li>' +
      '<li>Manual scoring and the game engine work with the camera off.</li>' +
      '<li>Benchmark numbers come from labelled synthetic frames, not from a real camera. See the Benchmark tab.</li></ul>' +
      '<div class="section-title">HTTP API</div><div class="mono small" style="line-height:1.8">GET /api/status, /api/snapshot.jpg, /api/benchmark, /api/stats, /api/diagnostics, /api/diagnostics/logs, /api/backup<br>' +
      'POST /api/game/new|throw|undo|redo|correct|end|resume, /api/pending/&lt;id&gt;/accept|reject<br>' +
      'POST /api/calibrate/auto|confirm|discard|manual|distortion, /api/calibrations/&lt;id&gt;/activate<br>' +
      'POST /api/diagnostics/selftest, /api/restore, /api/devices/&lt;id&gt;/kick|permission, /api/settings<br>WS /ws</div>';
  }

  function init() {
    loadDashboardPrefs();
    applyVisuals({});
    initAbout();
    initLiveQuick();
    bindStaticEvents();
    updateCalProgress();
    var hash = String(location.hash || '').replace('#', '');
    var joinMode = /[?&]join=1/.test(location.search);
    switchTab(TITLES[hash] ? hash : (joinMode ? 'network' : 'dashboard'));
    if (joinMode && $('joinHint')) $('joinHint').textContent = 'You opened a join link. Check your name and press Join to announce this device to the host.';
    updateQualityChip();
    connect();
    setInterval(pollSnapshots, 450);
    setInterval(function () {
      if (ui.activeTab === 'dashboard' && S) loadDashboardData();
    }, 15000);
    setInterval(function () {
      if (!wsConnected && !wsRetryAt) connect();
    }, 5000);
  }
  document.addEventListener('DOMContentLoaded', init);
})();

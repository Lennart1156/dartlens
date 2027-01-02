/*
 * DartLens web core - pure helper functions shared by the browser dashboard and the Node tests.
 * UMD module: window.DartLensCore in the browser, module.exports in Node. No DOM access here.
 */
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.DartLensCore = factory();
})(typeof self !== 'undefined' ? self : this, function () {
  'use strict';

  var ACCENTS = {
    red: { label: 'Red', rgb: [229, 72, 77] },
    amber: { label: 'Amber', rgb: [245, 158, 11] },
    blue: { label: 'Blue', rgb: [59, 130, 246] },
    teal: { label: 'Teal', rgb: [20, 184, 166] },
    violet: { label: 'Violet', rgb: [139, 92, 246] },
    green: { label: 'Green', rgb: [34, 197, 94] }
  };
  var ACCENT_KEYS = ['red', 'amber', 'blue', 'teal', 'violet', 'green'];
  var THEMES = ['dark', 'light', 'system'];
  var DENSITIES = ['comfortable', 'compact'];

  var MODES = [
    { id: 'X01_501', label: '501', group: 'x01', isX01: true, description: '501, standard double out' },
    { id: 'X01_301', label: '301', group: 'x01', isX01: true, description: '301' },
    { id: 'X01_701', label: '701', group: 'x01', isX01: true, description: '701' },
    { id: 'X01_1001', label: '1001', group: 'x01', isX01: true, description: '1001' },
    { id: 'X01_CUSTOM', label: 'Custom X01', group: 'x01', isX01: true, description: 'X01 with your own starting score' },
    { id: 'CRICKET', label: 'Cricket', group: 'other', isX01: false, description: 'Close 20-15 and bull, then score the most points' },
    { id: 'COUNT_UP', label: 'Count Up', group: 'other', isX01: false, description: 'Fixed number of rounds, highest total wins' },
    { id: 'AROUND_THE_CLOCK', label: 'Around the Clock', group: 'other', isX01: false, description: 'Hit 1 to 20 in order, bull last' },
    { id: 'PRACTICE', label: 'Practice', group: 'practice', isX01: false, description: 'Target drills with hits and accuracy' },
    { id: 'CHECKOUT_PRACTICE', label: 'Checkout Practice', group: 'practice', isX01: false, description: 'Check out 3-dart finishes' },
    { id: 'BOBS_27', label: "Bob's 27", group: 'other', isX01: false, description: "Start on 27, hit each double, lose 27 for a blank visit" },
    { id: 'SHANGHAI', label: 'Shanghai', group: 'other', isX01: false, description: 'Hit singles, doubles and triples of 1 to 20; a Shanghai wins at once' }
  ];
  var MODE_MAP = {};
  MODES.forEach(function (m) { MODE_MAP[m.id] = m; });

  var DRILLS = [
    { id: 'AROUND_THE_CLOCK', label: 'Around the Clock' },
    { id: 'DOUBLES', label: 'Target doubles' },
    { id: 'TRIPLES', label: 'Target triples' },
    { id: 'BULLSEYE', label: 'Bullseye' },
    { id: 'RANDOM_TARGET', label: 'Random target' }
  ];

  var WIDGETS = [
    { id: 'health', label: 'Scanner health' },
    { id: 'quickstart', label: 'Quick start match' },
    { id: 'resume', label: 'Resume match' },
    { id: 'preview', label: 'Camera preview' },
    { id: 'scanner', label: 'Scanner status' },
    { id: 'calibration', label: 'Calibration status' },
    { id: 'server', label: 'Server status' },
    { id: 'devices', label: 'Connected devices' },
    { id: 'recent', label: 'Recent matches' },
    { id: 'stats', label: 'Player statistics' }
  ];
  var WIDGET_IDS = WIDGETS.map(function (w) { return w.id; });
  var DEFAULT_WIDGET_ORDER = ['health', 'quickstart', 'resume', 'preview', 'scanner', 'calibration', 'server', 'devices', 'recent', 'stats'];
  var WIDGET_SIZES = { health: 'sm', quickstart: 'md', resume: 'sm', preview: 'lg', scanner: 'md', calibration: 'md', server: 'md', devices: 'md', recent: 'md', stats: 'lg' };

  var DISTRIBUTION_BANDS = ['0-39', '40-59', '60-79', '80-99', '100-119', '120-139', '140-159', '160-179', '180'];

  var PLAYER_METRICS = [
    { key: 'threeDartAverage', label: 'Three-dart average', format: 'dec1' },
    { key: 'firstNineAverage', label: 'First-nine average', format: 'dec1' },
    { key: 'checkoutPercent', label: 'Checkout %', format: 'pct' },
    { key: 'highestCheckout', label: 'Highest checkout', format: 'int' },
    { key: 'count180s', label: '180s', format: 'int' },
    { key: 'count140Plus', label: '140+ visits', format: 'int' },
    { key: 'count100Plus', label: '100+ visits', format: 'int' },
    { key: 'doubleAccuracy', label: 'Double accuracy', format: 'pct' },
    { key: 'winRate', label: 'Match win rate', format: 'pct' },
    { key: 'practiceAccuracy', label: 'Practice accuracy', format: 'pct' },
    { key: 'legsWon', label: 'Legs won', format: 'int' },
    { key: 'setsWon', label: 'Sets won', format: 'int' },
    { key: 'bulls', label: 'Bulls', format: 'int' }
  ];

  var BENCH_SECTIONS = [
    'allSegments', 'nearBoundaries', 'lighting', 'noiseAndShadow', 'cameraMovement', 'occlusion',
    'autoCalibration', 'multiViewFusion', 'rings', 'removal', 'multipleDarts', 'lensDistortion', 'latency'
  ];

  function isFiniteNum(v) {
    return typeof v === 'number' && isFinite(v);
  }
  function toNum(v) {
    if (v === null || v === undefined || v === '' || typeof v === 'boolean') return null;
    var n = Number(v);
    return isFinite(n) ? n : null;
  }
  function clamp(v, lo, hi) {
    return Math.max(lo, Math.min(hi, v));
  }
  function escapeHtml(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function formatNum(v, digits) {
    var n = toNum(v);
    if (n == null) return '-';
    return n.toFixed(digits == null ? 1 : digits);
  }
  function formatInt(v) {
    var n = toNum(v);
    if (n == null) return '-';
    return String(Math.round(n));
  }
  function formatPct(v, digits) {
    var n = toNum(v);
    if (n == null) return '-';
    return (n * 100).toFixed(digits == null ? 0 : digits) + '%';
  }
  function formatMm(v, digits) {
    var n = toNum(v);
    if (n == null) return '-';
    return n.toFixed(digits == null ? 1 : digits) + ' mm';
  }
  function formatMs(v) {
    var n = toNum(v);
    if (n == null) return '-';
    return n.toFixed(1) + ' ms';
  }
  function formatSigned(v, digits) {
    var n = toNum(v);
    if (n == null) return '-';
    var s = n.toFixed(digits == null ? 1 : digits);
    return (n > 0 ? '+' : '') + s;
  }
  function formatTime(ms) {
    var n = toNum(ms);
    if (n == null) return '-';
    try { return new Date(n).toLocaleString(); } catch (e) { return String(ms); }
  }
  function formatDate(ms) {
    var n = toNum(ms);
    if (n == null) return '-';
    try { return new Date(n).toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' }); } catch (e) { return String(ms); }
  }
  function formatClock(ms) {
    var n = toNum(ms);
    if (n == null) return '-';
    try {
      var d = new Date(n);
      function p(x) { return (x < 10 ? '0' : '') + x; }
      return p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
    } catch (e) { return String(ms); }
  }
  function relativeTime(ms, now) {
    var t = toNum(ms);
    if (t == null) return '-';
    var base = toNum(now) == null ? Date.now() : now;
    var diff = Math.max(0, base - t);
    if (diff < 45000) return 'just now';
    if (diff < 3600000) return Math.max(1, Math.round(diff / 60000)) + ' min ago';
    if (diff < 86400000) return Math.round(diff / 3600000) + ' h ago';
    return Math.round(diff / 86400000) + ' d ago';
  }

  function modeInfo(id) {
    return MODE_MAP[id] || { id: String(id || ''), label: String(id || 'Unknown'), group: 'other', isX01: false, description: '' };
  }
  function modeLabel(id) { return modeInfo(id).label; }
  function modeIsX01(id) { return !!modeInfo(id).isX01; }
  function drillLabel(id) {
    for (var i = 0; i < DRILLS.length; i++) if (DRILLS[i].id === id) return DRILLS[i].label;
    return String(id || '');
  }

  function parseCsv(str) {
    if (Array.isArray(str)) return str.map(function (s) { return String(s).trim(); }).filter(Boolean);
    if (str == null) return [];
    var out = [];
    String(str).split(',').forEach(function (part) {
      var v = part.trim();
      if (v && out.indexOf(v) < 0) out.push(v);
    });
    return out;
  }
  function widgetState(orderCsv, hiddenCsv) {
    var validOrder = [];
    parseCsv(orderCsv).forEach(function (id) { if (WIDGET_IDS.indexOf(id) >= 0 && validOrder.indexOf(id) < 0) validOrder.push(id); });
    DEFAULT_WIDGET_ORDER.forEach(function (id) { if (validOrder.indexOf(id) < 0) validOrder.push(id); });
    var hidden = [];
    parseCsv(hiddenCsv).forEach(function (id) { if (WIDGET_IDS.indexOf(id) >= 0 && hidden.indexOf(id) < 0) hidden.push(id); });
    return { order: validOrder, hidden: hidden };
  }
  function moveWidget(order, id, dir) {
    var out = order.slice();
    var i = out.indexOf(id);
    if (i < 0) return out;
    var j = i + (dir < 0 ? -1 : 1);
    if (j < 0 || j >= out.length) return out;
    out[i] = out[j];
    out[j] = id;
    return out;
  }
  function toggleHidden(hidden, id) {
    var out = hidden.slice();
    var i = out.indexOf(id);
    if (i >= 0) out.splice(i, 1); else out.push(id);
    return out;
  }
  function widgetLabel(id) {
    for (var i = 0; i < WIDGETS.length; i++) if (WIDGETS[i].id === id) return WIDGETS[i].label;
    return id;
  }

  function connectionQuality(rttMs) {
    var n = toNum(rttMs);
    if (n == null || n < 0) return { key: 'offline', label: 'Offline', detail: 'No connection to the host' };
    if (n < 60) return { key: 'excellent', label: 'Excellent', detail: n.toFixed(0) + ' ms round trip' };
    if (n < 150) return { key: 'good', label: 'Good', detail: n.toFixed(0) + ' ms round trip' };
    if (n < 350) return { key: 'fair', label: 'Fair', detail: n.toFixed(0) + ' ms round trip' };
    return { key: 'poor', label: 'Poor', detail: n.toFixed(0) + ' ms round trip' };
  }

  function scannerHealth(scan) {
    if (!scan || !scan.scanning) {
      return { key: 'offline', label: 'Camera off', score: 0, reasons: ['The camera is not scanning. Start the scanner on the phone.'] };
    }
    var score = 100;
    var reasons = [];
    if (!scan.calibrated) {
      score -= 45;
      reasons.push(scan.autoDetecting ? 'Searching for the board automatically' : 'The board is not calibrated');
    } else if (toNum(scan.calibrationQuality) != null && scan.calibrationQuality < 0.55) {
      score -= 25;
      reasons.push('Calibration quality is low (' + formatPct(scan.calibrationQuality) + ')');
    }
    if (scan.cameraMoved) {
      score -= 35;
      reasons.push('Camera moved - recalibrate the board');
    } else if (toNum(scan.cameraCorrelation) != null && scan.cameraCorrelation < 0.92) {
      score -= 15;
      reasons.push('Camera view is unstable (' + formatPct(scan.cameraCorrelation) + ' match)');
    }
    var lat = toNum(scan.lastProcessMs);
    if (lat != null && lat > 45) {
      score -= 15;
      reasons.push('High processing latency (' + formatMs(lat) + ')');
    } else if (lat != null && lat > 28) {
      score -= 5;
    }
    var d = scan.diagnostics || {};
    var thermal = String(d.thermal || '').toLowerCase();
    if (/severe|critical|emergency|shutdown/.test(thermal)) {
      score -= 30;
      reasons.push('Phone is overheating (' + d.thermal + ')');
    } else if (thermal === 'moderate') {
      score -= 10;
      reasons.push('Phone is getting warm');
    }
    var conf = d.confidence || {};
    if (toNum(conf.score) != null && conf.score < 0.55) {
      score -= 10;
      reasons.push('Low detection confidence (' + formatPct(conf.score) + ')');
    }
    if ((scan.pending || []).length > 0) {
      score -= 5;
      reasons.push((scan.pending || []).length + ' dart(s) waiting for review');
    }
    score = clamp(Math.round(score), 0, 100);
    var key;
    if (!scan.calibrated || scan.cameraMoved || score < 50) key = 'critical';
    else if (score >= 80 && (scan.pending || []).length === 0) key = 'healthy';
    else key = 'attention';
    var label = key === 'healthy' ? 'Scanner healthy' : key === 'attention' ? 'Needs attention' : 'Scanner not ready';
    if (reasons.length === 0) reasons.push('Calibration, camera, lighting and speed are all in range');
    return { key: key, label: label, score: score, reasons: reasons };
  }

  function atcTargetCount(config) {
    return config && config.atcIncludeBull === false ? 20 : 21;
  }
  function playerBigText(g, p) {
    if (!g || !p) return '-';
    var mode = g.mode || (g.config && g.config.mode);
    var total = atcTargetCount(g.config);
    switch (mode) {
      case 'CRICKET': return String(toNum(p.points) == null ? 0 : p.points);
      case 'AROUND_THE_CLOCK': return (toNum(p.atcProgress) == null ? 0 : p.atcProgress) + '/' + total;
      case 'PRACTICE': return (toNum(p.practiceHits) == null ? 0 : p.practiceHits) + '/' + (toNum(p.practiceAttempts) == null ? 0 : p.practiceAttempts);
      case 'BOBS_27': return p.eliminated ? 'OUT' : String(toNum(p.score) == null ? 0 : p.score);
      case 'CHECKOUT_PRACTICE': return String(toNum(p.score) == null ? 0 : p.score);
      default: return String(toNum(p.score) == null ? 0 : p.score);
    }
  }
  function playerSubText(g, p) {
    if (!g || !p) return '';
    var mode = g.mode || (g.config && g.config.mode);
    var cfg = g.config || {};
    var darts = toNum(p.dartsThrown) == null ? 0 : p.dartsThrown;
    var parts = [];
    if (mode === 'CRICKET') parts.push((toNum(p.points) == null ? 0 : p.points) + ' points');
    if (mode === 'SHANGHAI') parts.push('Round ' + (toNum(g.turnNumber) || 1) + ' of 20');
    parts.push(darts + (darts === 1 ? ' dart' : ' darts'));
    if (cfg.doubleIn && cfg.isX01 !== false && modeIsX01(mode)) parts.push(p.opened === false ? 'needs double in' : 'entered');
    if ((toNum(cfg.setsToWin) || 1) > 1) parts.push('Sets ' + (toNum(p.sets) || 0));
    if ((toNum(cfg.legsToWin) || 1) > 1 || (toNum(cfg.setsToWin) || 1) > 1) parts.push('Legs ' + (toNum(p.legs) || 0));
    if (mode === 'PRACTICE' || mode === 'CHECKOUT_PRACTICE') parts.push('Hits ' + (toNum(p.practiceHits) || 0) + '/' + (toNum(p.practiceAttempts) || 0));
    if (p.eliminated) parts.push('Eliminated');
    return parts.join(' \u00b7 ');
  }

  function normalizeSegment(input) {
    if (input == null) return null;
    var s = String(input).trim().toUpperCase().replace(/\s+/g, '');
    if (s === '25' || s === 'SB' || s === 'OB' || s === 'S25') return '25';
    if (s === 'BULL' || s === 'B' || s === 'DB' || s === 'B50' || s === 'D25' || s === 'IB') return 'BULL';
    if (s === 'MISS' || s === 'M' || s === '-') return 'MISS';
    var m = /^([SDT])0?([1-9]|1[0-9]|20)$/.exec(s);
    if (!m) return null;
    return m[1] + String(parseInt(m[2], 10));
  }
  function isValidSegment(label) {
    return normalizeSegment(label) === label;
  }
  function segmentLabels() {
    var out = [];
    for (var n = 1; n <= 20; n++) { out.push('S' + n); out.push('D' + n); out.push('T' + n); }
    out.push('25'); out.push('BULL'); out.push('MISS');
    return out;
  }
  function segmentScore(label) {
    var n = normalizeSegment(label);
    if (!n) return null;
    if (n === 'MISS') return 0;
    if (n === '25') return 25;
    if (n === 'BULL') return 50;
    var num = parseInt(n.slice(1), 10);
    var mult = n.charAt(0) === 'T' ? 3 : n.charAt(0) === 'D' ? 2 : 1;
    return num * mult;
  }
  function checkoutText(route) {
    if (!route || !route.length) return '';
    return route.join(' ');
  }

  var CALL_ONES = ['zero', 'one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight', 'nine', 'ten', 'eleven', 'twelve', 'thirteen', 'fourteen', 'fifteen', 'sixteen', 'seventeen', 'eighteen', 'nineteen'];
  var CALL_TENS = ['', '', 'twenty', 'thirty', 'forty', 'fifty', 'sixty', 'seventy', 'eighty', 'ninety'];
  function numberWords(n) {
    n = Math.round(Number(n) || 0);
    if (n < 0) return 'minus ' + numberWords(-n);
    if (n < 20) return CALL_ONES[n];
    if (n < 100) {
      var t = Math.floor(n / 10), r = n % 10;
      return r === 0 ? CALL_TENS[t] : CALL_TENS[t] + ' ' + CALL_ONES[r];
    }
    if (n < 1000) {
      var h = Math.floor(n / 100), rr = n % 100;
      return rr === 0 ? CALL_ONES[h] + ' hundred' : CALL_ONES[h] + ' hundred and ' + numberWords(rr);
    }
    return String(n);
  }
  /** Caller line for one completed turn (same words as the phone voice caller). */
  function callerLine(t) {
    if (!t || !((toNum(t.darts) || 0) > 0)) return '';
    if (t.bust) return 'Bust';
    if (t.matchWon) return 'Game shot and the match';
    if (t.setWon) return 'Game shot and the set';
    if (t.legWon) return 'Game shot and the leg';
    if (t.checkout) return 'Game shot';
    var scored = toNum(t.scored) || 0;
    if (scored === 180 && (toNum(t.darts) || 0) === 3) return 'One hundred and eighty';
    if (scored === 0) return 'No score';
    var w = numberWords(scored);
    return w.charAt(0).toUpperCase() + w.slice(1);
  }
  function doubleLabel(target) {
    return Number(target) === 25 ? 'Bull' : 'D' + Number(target);
  }
  /** Best and worst double targets. Targets with at least minAttempts are used when any exist. */
  function doubleLeaders(list, minAttempts) {
    var arr = (list || []).filter(function (d) { return d && (toNum(d.attempts) || 0) > 0; });
    var minimum = minAttempts == null ? 2 : minAttempts;
    var strong = arr.filter(function (d) { return (toNum(d.attempts) || 0) >= minimum; });
    var use = strong.length ? strong : arr;
    var sorted = use.slice().sort(function (a, b) {
      return ((toNum(b.percent) || 0) - (toNum(a.percent) || 0)) || ((toNum(b.hits) || 0) - (toNum(a.hits) || 0)) || String(doubleLabel(a.target)).localeCompare(String(doubleLabel(b.target)));
    });
    return { best: sorted.slice(0, 3), worst: sorted.slice(-3).reverse(), count: arr.length };
  }

  /** Hit counts by target in board order (20, 1, 18, 4, ...) for the hit map. */
  var HEAT_ORDER = [20, 1, 18, 4, 13, 6, 10, 15, 2, 17, 3, 19, 7, 16, 8, 11, 14, 9, 12, 5];
  function segmentMatrix(segments) {
    var data = {};
    var max = 0, total = 0;
    (segments || []).forEach(function (s) {
      if (!s) return;
      var n = toNum(s.hits) || 0;
      if (n <= 0) return;
      data[String(s.label)] = (data[String(s.label)] || 0) + n;
      total += n;
      if (n > max) max = n;
    });
    var columns = HEAT_ORDER.map(function (n) {
      return { number: n, t: data['T' + n] || 0, d: data['D' + n] || 0, s: data['S' + n] || 0 };
    });
    return { columns: columns, bull: data.BULL || 0, outerBull: data['25'] || 0, miss: data.MISS || 0, max: max, total: total };
  }

  function dateInputToMs(value, endOfDay) {
    if (value == null) return null;
    var s = String(value).trim();
    if (!s) return null;
    if (/^\d{10,}$/.test(s)) {
      var n = Number(s);
      if (s.length <= 10) n *= 1000;
      return endOfDay ? n + 86399999 : n;
    }
    var m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(s);
    if (!m) return null;
    var d = endOfDay ? new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), 23, 59, 59, 999) : new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3]), 0, 0, 0, 0);
    var t = d.getTime();
    return isFinite(t) ? t : null;
  }
  function filterQuery(filters) {
    var f = filters || {};
    var parts = [];
    var from = dateInputToMs(f.from, false);
    var to = dateInputToMs(f.to, true);
    if (from != null) parts.push('from=' + encodeURIComponent(String(from)));
    if (to != null) parts.push('to=' + encodeURIComponent(String(to)));
    if (f.mode) parts.push('mode=' + encodeURIComponent(f.mode));
    if (f.player) parts.push('player=' + encodeURIComponent(f.player));
    if (f.matchId != null && String(f.matchId) !== '') parts.push('matchId=' + encodeURIComponent(String(f.matchId)));
    return parts.length ? '?' + parts.join('&') : '';
  }

  function metricValue(stat, key) {
    if (!stat) return null;
    return toNum(stat[key]);
  }
  function compareStats(a, b) {
    var rows = [];
    PLAYER_METRICS.forEach(function (m) {
      var va = metricValue(a, m.key);
      var vb = metricValue(b, m.key);
      var winner = 'tie';
      if (va != null && vb != null) { if (va > vb) winner = 'a'; else if (vb > va) winner = 'b'; }
      rows.push({ key: m.key, label: m.label, format: m.format, a: va, b: vb, winner: winner });
    });
    return rows;
  }
  function formatMetric(v, format) {
    if (format === 'pct') return formatPct(v);
    if (format === 'int') return formatInt(v);
    return formatNum(v, 1);
  }

  function histAvg(point) {
    if (!point) return null;
    return toNum(point.threeDartAverage) != null ? toNum(point.threeDartAverage) : toNum(point.average);
  }
  function histAt(point) {
    if (!point) return null;
    return toNum(point.at) != null ? toNum(point.at) : toNum(point.createdAtMs);
  }

  return {
    ACCENTS: ACCENTS, ACCENT_KEYS: ACCENT_KEYS, THEMES: THEMES, DENSITIES: DENSITIES,
    MODES: MODES, DRILLS: DRILLS, WIDGETS: WIDGETS, WIDGET_IDS: WIDGET_IDS, DEFAULT_WIDGET_ORDER: DEFAULT_WIDGET_ORDER,
    WIDGET_SIZES: WIDGET_SIZES, DISTRIBUTION_BANDS: DISTRIBUTION_BANDS, PLAYER_METRICS: PLAYER_METRICS, BENCH_SECTIONS: BENCH_SECTIONS,
    escapeHtml: escapeHtml, formatNum: formatNum, formatInt: formatInt, formatPct: formatPct, formatMm: formatMm,
    formatMs: formatMs, formatSigned: formatSigned, formatTime: formatTime, formatDate: formatDate, formatClock: formatClock,
    relativeTime: relativeTime, modeInfo: modeInfo, modeLabel: modeLabel, modeIsX01: modeIsX01, drillLabel: drillLabel,
    parseCsv: parseCsv, widgetState: widgetState, moveWidget: moveWidget, toggleHidden: toggleHidden, widgetLabel: widgetLabel,
    connectionQuality: connectionQuality, scannerHealth: scannerHealth, atcTargetCount: atcTargetCount,
    playerBigText: playerBigText, playerSubText: playerSubText,
    normalizeSegment: normalizeSegment, isValidSegment: isValidSegment, segmentLabels: segmentLabels, segmentScore: segmentScore,
    checkoutText: checkoutText, numberWords: numberWords, callerLine: callerLine, doubleLabel: doubleLabel, doubleLeaders: doubleLeaders, segmentMatrix: segmentMatrix,
    dateInputToMs: dateInputToMs, filterQuery: filterQuery,
    compareStats: compareStats, formatMetric: formatMetric, histAvg: histAvg, histAt: histAt,
    isFiniteNum: isFiniteNum, clamp: clamp
  };
});

// DartLens web dashboard test suite (Node only, no browser needed).
// Run with: node scripts/web-test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { execFileSync } from 'node:child_process';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(__dirname, '..');
const webDir = path.join(root, 'app/src/main/assets/web');
const require = createRequire(import.meta.url);
const C = require(path.join(webDir, 'web-core.js'));

const appJs = fs.readFileSync(path.join(webDir, 'app.js'), 'utf8');
const indexHtml = fs.readFileSync(path.join(webDir, 'index.html'), 'utf8');
const stylesCss = fs.readFileSync(path.join(webDir, 'styles.css'), 'utf8');

test('web-core: text escaping and number formatting', () => {
  assert.equal(C.escapeHtml('<b>"x" & \'y\'</b>'), '&lt;b&gt;&quot;x&quot; &amp; &#39;y&#39;&lt;/b&gt;');
  assert.equal(C.escapeHtml(null), '');
  assert.equal(C.formatNum(100.123, 1), '100.1');
  assert.equal(C.formatNum('abc'), '-');
  assert.equal(C.formatInt(7.6), '8');
  assert.equal(C.formatPct(0.666, 1), '66.6%');
  assert.equal(C.formatPct(null), '-');
  assert.equal(C.formatMm(2.345), '2.3 mm');
  assert.equal(C.formatMs(21.92), '21.9 ms');
  assert.equal(C.formatMs(120.4), '120.4 ms');
  assert.equal(C.formatSigned(1.5), '+1.5');
  assert.equal(C.formatSigned(-0.25, 2), '-0.25');
  assert.equal(C.formatClock(null), '-');
  assert.equal(C.formatTime(undefined), '-');
  assert.equal(C.relativeTime(1000, 1000 + 5 * 60000), '5 min ago');
  assert.equal(C.relativeTime(1000, 1000 + 3 * 3600000), '3 h ago');
});

test('web-core: modes, drills and segment labels', () => {
  assert.equal(C.MODES.length, 12);
  assert.deepEqual(C.MODES.map(m => m.id), ['X01_501', 'X01_301', 'X01_701', 'X01_1001', 'X01_CUSTOM', 'CRICKET', 'COUNT_UP', 'AROUND_THE_CLOCK', 'PRACTICE', 'CHECKOUT_PRACTICE', 'BOBS_27', 'SHANGHAI']);
  assert.equal(C.modeLabel('SHANGHAI'), 'Shanghai');
  assert.equal(C.modeLabel('BOBS_27'), "Bob's 27");
  assert.equal(C.modeLabel('UNKNOWN'), 'UNKNOWN');
  assert.equal(C.modeIsX01('X01_701'), true);
  assert.equal(C.modeIsX01('CRICKET'), false);
  assert.equal(C.drillLabel('RANDOM_TARGET'), 'Random target');
  assert.equal(C.DRILLS.length, 5);
  const labels = C.segmentLabels();
  assert.equal(labels.length, 63);
  assert.equal(new Set(labels).size, 63);
  for (const l of ['S1', 'S20', 'D20', 'T20', '25', 'BULL', 'MISS']) assert.ok(labels.includes(l));
  assert.equal(C.normalizeSegment(' t20 '), 'T20');
  assert.equal(C.normalizeSegment('d5'), 'D5');
  assert.equal(C.normalizeSegment('BULL'), 'BULL');
  assert.equal(C.normalizeSegment('db'), 'BULL');
  assert.equal(C.normalizeSegment('25'), '25');
  assert.equal(C.normalizeSegment('miss'), 'MISS');
  assert.equal(C.normalizeSegment('T21'), null);
  assert.equal(C.normalizeSegment('X20'), null);
  assert.equal(C.isValidSegment('T20'), true);
  assert.equal(C.isValidSegment('t20'), false);
  assert.equal(C.segmentScore('T20'), 60);
  assert.equal(C.segmentScore('D16'), 32);
  assert.equal(C.segmentScore('BULL'), 50);
  assert.equal(C.segmentScore('25'), 25);
  assert.equal(C.segmentScore('MISS'), 0);
  assert.equal(C.checkoutText(['T20', 'T20', 'BULL']), 'T20 T20 BULL');
  assert.equal(C.checkoutText(null), '');
});

test('web-core: dashboard widget ordering and visibility', () => {
  const all = C.DEFAULT_WIDGET_ORDER;
  assert.equal(all.length, 10);
  let st = C.widgetState('stats, quickstart, bogus, stats', 'devices,unknown,devices');
  assert.equal(st.order[0], 'stats');
  assert.equal(st.order[1], 'quickstart');
  assert.equal(st.order.includes('bogus'), false);
  assert.equal(st.order.length, 10);
  assert.deepEqual(st.hidden, ['devices']);
  let moved = C.moveWidget(st.order, 'stats', 1);
  assert.equal(moved[1], 'stats');
  assert.equal(moved[0], 'quickstart');
  assert.deepEqual(C.moveWidget(moved, 'quickstart', -1), moved);
  assert.deepEqual(C.moveWidget(moved, 'missing', 1), moved);
  assert.deepEqual(C.toggleHidden(['devices'], 'devices'), []);
  assert.deepEqual(C.toggleHidden([], 'recent'), ['recent']);
  st = C.widgetState('', '');
  assert.deepEqual(st.order, all);
  assert.deepEqual(st.hidden, []);
  assert.equal(C.widgetLabel('health'), 'Scanner health');
  assert.equal(C.WIDGET_SIZES.preview, 'lg');
});

test('web-core: connection quality thresholds', () => {
  assert.equal(C.connectionQuality(null).key, 'offline');
  assert.equal(C.connectionQuality(-5).key, 'offline');
  assert.equal(C.connectionQuality(0).key, 'excellent');
  assert.equal(C.connectionQuality(59).key, 'excellent');
  assert.equal(C.connectionQuality(60).key, 'good');
  assert.equal(C.connectionQuality(149).key, 'good');
  assert.equal(C.connectionQuality(150).key, 'fair');
  assert.equal(C.connectionQuality(349).key, 'fair');
  assert.equal(C.connectionQuality(350).key, 'poor');
  assert.equal(C.connectionQuality(90).label, 'Good');
});

test('web-core: scanner health indicator', () => {
  assert.equal(C.scannerHealth(null).key, 'offline');
  assert.equal(C.scannerHealth({ scanning: false }).key, 'offline');
  const good = C.scannerHealth({
    scanning: true, calibrated: true, calibrationQuality: 0.85, cameraMoved: false, cameraCorrelation: 0.98,
    lastProcessMs: 18, pending: [], diagnostics: { thermal: 'none', confidence: { score: 0.85 } }
  });
  assert.equal(good.key, 'healthy');
  assert.equal(good.score, 100);
  const notCal = C.scannerHealth({ scanning: true, calibrated: false });
  assert.equal(notCal.key, 'critical');
  assert.ok(notCal.reasons.some(r => /not calibrated/i.test(r)));
  const moved = C.scannerHealth({ scanning: true, calibrated: true, calibrationQuality: 0.9, cameraMoved: true, cameraCorrelation: 0.5, lastProcessMs: 20 });
  assert.equal(moved.key, 'critical');
  assert.ok(moved.reasons.some(r => /Camera moved/.test(r)));
  const warm = C.scannerHealth({
    scanning: true, calibrated: true, calibrationQuality: 0.9, cameraMoved: false, cameraCorrelation: 0.97,
    lastProcessMs: 55, pending: [{}, {}], diagnostics: { thermal: 'severe', confidence: { score: 0.4 } }
  });
  assert.equal(warm.key, 'critical');
  assert.ok(warm.reasons.some(r => /overheating/.test(r)));
  assert.ok(warm.reasons.some(r => /waiting for review/.test(r)));
  assert.ok(warm.reasons.some(r => /Low detection confidence/.test(r)));
  const attention = C.scannerHealth({ scanning: true, calibrated: true, calibrationQuality: 0.4, cameraMoved: false, cameraCorrelation: 0.96, lastProcessMs: 30, pending: [] });
  assert.equal(attention.key, 'attention');
  assert.ok(attention.score < 80);
});

test('web-core: player display text for every mode', () => {
  const x01 = { mode: 'X01_501', config: { doubleIn: true, legsToWin: 2, setsToWin: 1 }, currentPlayer: 0 };
  assert.equal(C.playerBigText(x01, { score: 141 }), '141');
  assert.match(C.playerSubText(x01, { score: 141, dartsThrown: 9, opened: false, legs: 1 }), /needs double in/);
  assert.match(C.playerSubText(x01, { score: 141, dartsThrown: 9, opened: true, legs: 1 }), /Legs 1/);
  assert.equal(C.playerBigText({ mode: 'CRICKET' }, { points: 120 }), '120');
  assert.equal(C.playerBigText({ mode: 'AROUND_THE_CLOCK', config: { atcIncludeBull: false } }, { atcProgress: 7 }), '7/20');
  assert.equal(C.playerBigText({ mode: 'AROUND_THE_CLOCK', config: {} }, { atcProgress: 7 }), '7/21');
  assert.equal(C.playerBigText({ mode: 'PRACTICE' }, { practiceHits: 4, practiceAttempts: 9 }), '4/9');
  assert.equal(C.playerBigText({ mode: 'BOBS_27' }, { score: 33 }), '33');
  assert.equal(C.playerBigText({ mode: 'BOBS_27' }, { score: 0, eliminated: true }), 'OUT');
  assert.equal(C.playerBigText({ mode: 'CHECKOUT_PRACTICE' }, { score: 167 }), '167');
  assert.equal(C.playerBigText({ mode: 'COUNT_UP' }, { score: 540 }), '540');
  assert.equal(C.playerBigText({ mode: 'SHANGHAI' }, { score: 78 }), '78');
  assert.match(C.playerSubText({ mode: 'SHANGHAI', turnNumber: 4 }, { score: 78, dartsThrown: 9 }), /Round 4 of 20/);
  assert.equal(C.playerBigText(null, null), '-');
});

test('web-core: voice caller lines and doubles leaders', () => {
  assert.equal(C.numberWords(180), 'one hundred and eighty');
  assert.equal(C.numberWords(100), 'one hundred');
  assert.equal(C.numberWords(101), 'one hundred and one');
  assert.equal(C.numberWords(57), 'fifty seven');
  assert.equal(C.numberWords(0), 'zero');
  assert.equal(C.callerLine({ scored: 180, darts: 3 }), 'One hundred and eighty');
  assert.equal(C.callerLine({ scored: 60, darts: 3 }), 'Sixty');
  assert.equal(C.callerLine({ scored: 0, darts: 3 }), 'No score');
  assert.equal(C.callerLine({ scored: 20, darts: 2, bust: true }), 'Bust');
  assert.equal(C.callerLine({ scored: 40, darts: 1, checkout: true }), 'Game shot');
  assert.equal(C.callerLine({ scored: 40, darts: 3, checkout: true, legWon: true }), 'Game shot and the leg');
  assert.equal(C.callerLine({ scored: 40, darts: 3, checkout: true, setWon: true }), 'Game shot and the set');
  assert.equal(C.callerLine({ scored: 40, darts: 3, checkout: true, matchWon: true }), 'Game shot and the match');
  assert.equal(C.callerLine(null), '');
  assert.equal(C.callerLine({ scored: 0, darts: 0 }), '');
  assert.equal(C.doubleLabel(16), 'D16');
  assert.equal(C.doubleLabel(25), 'Bull');
  const targets = [
    { target: 20, attempts: 8, hits: 6, percent: 75 },
    { target: 16, attempts: 2, hits: 0, percent: 0 },
    { target: 1, attempts: 1, hits: 1, percent: 100 },
    { target: 25, attempts: 4, hits: 1, percent: 25 }
  ];
  const lead = C.doubleLeaders(targets, 2);
  // D1 has only one attempt, so it is left out when targets with 2+ attempts exist.
  assert.deepEqual(lead.best.map(d => C.doubleLabel(d.target)), ['D20', 'Bull', 'D16']);
  assert.deepEqual(lead.worst.map(d => C.doubleLabel(d.target)), ['D16', 'Bull', 'D20']);
  assert.equal(lead.count, 4);
  const fallback = C.doubleLeaders([{ target: 1, attempts: 1, hits: 1, percent: 100 }], 2);
  assert.equal(fallback.best.length, 1);
  assert.equal(C.doubleLeaders([], 2).count, 0);
  assert.equal(C.doubleLeaders(null, 2).best.length, 0);
});

test('web-core: stats filters become query strings and comparison rows', () => {
  assert.equal(C.filterQuery({}), '');
  const q = C.filterQuery({ from: '2027-01-01', to: '2027-01-31', mode: 'X01_501', player: 'A B', matchId: 12 });
  assert.match(q, /^\?from=\d+&to=\d+&mode=X01_501&player=A%20B&matchId=12$/);
  const parts = q.slice(1).split('&');
  const from = Number(parts[0].split('=')[1]);
  const to = Number(parts[1].split('=')[1]);
  assert.equal(new Date(from).getHours(), 0);
  assert.equal(new Date(to).getHours(), 23);
  assert.ok(to > from);
  assert.equal(C.dateInputToMs('', false), null);
  assert.equal(C.dateInputToMs('not-a-date', false), null);
  assert.equal(C.dateInputToMs('1700000000000', false), 1700000000000);
  const a = { threeDartAverage: 80, firstNineAverage: 90, checkoutPercent: 0.5, highestCheckout: 120, count180s: 2, count140Plus: 5, count100Plus: 9, doubleAccuracy: 0.4, winRate: 0.6, practiceAccuracy: 0.3, legsWon: 4, setsWon: 1, bulls: 3 };
  const b = { threeDartAverage: 75, firstNineAverage: 80, checkoutPercent: 0.5, highestCheckout: 150, count180s: 4, count140Plus: 4, count100Plus: 8, doubleAccuracy: 0.35, winRate: 0.5, practiceAccuracy: 0.3, legsWon: 3, setsWon: 2, bulls: 1 };
  const rows = C.compareStats(a, b);
  assert.equal(rows.length, C.PLAYER_METRICS.length);
  assert.equal(rows.find(r => r.key === 'threeDartAverage').winner, 'a');
  assert.equal(rows.find(r => r.key === 'highestCheckout').winner, 'b');
  assert.equal(rows.find(r => r.key === 'checkoutPercent').winner, 'tie');
  assert.equal(C.formatMetric(0.5, 'pct'), '50%');
  assert.equal(C.formatMetric(80.123, 'dec1'), '80.1');
  assert.equal(C.formatMetric(12, 'int'), '12');
  assert.equal(C.formatMetric(null, 'int'), '-');
  assert.equal(C.DISTRIBUTION_BANDS.length, 9);
  assert.equal(C.DISTRIBUTION_BANDS[0], '0-39');
  assert.equal(C.DISTRIBUTION_BANDS[8], '180');
  assert.equal(C.histAvg({ average: 66.6 }), 66.6);
  assert.equal(C.histAvg({ threeDartAverage: 70.1, average: 60 }), 70.1);
  assert.equal(C.histAt({ createdAtMs: 5 }), 5);
  assert.equal(C.histAt({ at: 7, createdAtMs: 5 }), 7);
});

test('syntax: node --check passes for app.js and web-core.js', () => {
  for (const file of ['app.js', 'web-core.js']) {
    execFileSync(process.execPath, ['--check', path.join(webDir, file)], { stdio: 'pipe' });
  }
});

test('html/css/js consistency: every referenced element id exists in index.html', () => {
  const used = new Set();
  for (const m of appJs.matchAll(/\$\('([A-Za-z0-9_-]+)'\)/g)) used.add(m[1]);
  for (const m of appJs.matchAll(/getElementById\('([A-Za-z0-9_-]+)'\)/g)) used.add(m[1]);
  for (const m of appJs.matchAll(/querySelector\('#([A-Za-z0-9_-]+)'\)/g)) used.add(m[1]);
  assert.ok(used.size > 80, `expected many referenced ids, got ${used.size}`);
  const htmlIds = new Set([...indexHtml.matchAll(/\bid="([A-Za-z0-9_-]+)"/g)].map(m => m[1]));
  const missing = [...used].filter(id => !htmlIds.has(id));
  assert.deepEqual(missing, [], 'ids referenced in app.js but missing from index.html');
  // every screen has a nav button and vice versa
  const screens = new Set([...indexHtml.matchAll(/data-screen="([a-z]+)"/g)].map(m => m[1]));
  const navTabs = new Set([...indexHtml.matchAll(/class="nav-btn[^"]*" data-tab="([a-z]+)"/g)].map(m => m[1]));
  assert.deepEqual([...screens].sort(), [...navTabs].sort());
  assert.deepEqual([...screens].sort(), ['benchmark', 'calibration', 'dashboard', 'diagnostics', 'game', 'history', 'live', 'network', 'settings', 'stats']);
});

test('static assets: offline only, no external resources', () => {
  assert.match(indexHtml, /<link rel="stylesheet" href="styles\.css">/);
  assert.match(indexHtml, /<script src="web-core\.js"><\/script>/);
  assert.match(indexHtml, /<script src="app\.js"><\/script>/);
  assert.ok(indexHtml.indexOf('web-core.js') < indexHtml.indexOf('app.js'), 'web-core.js must load before app.js');
  assert.equal(/https?:\/\//.test(indexHtml), false, 'index.html must not contain http(s) URLs');
  assert.equal(/(src|href)="https?:/.test(indexHtml), false);
  assert.equal(/@import\s+url\(/.test(stylesCss), false, 'styles.css must not import external styles');
  assert.equal(/url\(\s*['"]?https?:/.test(stylesCss), false, 'styles.css must not load external assets');
  assert.equal(/https?:\/\//.test(appJs), false, 'app.js must not reference external URLs');
  assert.ok(appJs.length > 20000, 'app.js should contain the full UI');
  assert.ok(stylesCss.length > 5000, 'styles.css should contain the design system');
});

test('theme and density hooks exist in CSS', () => {
  for (const sel of ['html[data-theme="dark"]', 'html[data-theme="light"]', 'html[data-density="compact"]', 'html[data-anim="off"]', 'html[data-accent="red"]', 'html[data-accent="amber"]', 'html[data-accent="blue"]', 'html[data-accent="teal"]', 'html[data-accent="violet"]', 'html[data-accent="green"]']) {
    assert.ok(stylesCss.includes(sel), `styles.css missing ${sel}`);
  }
  assert.match(indexHtml, /<html lang="en" data-theme="dark" data-accent="red"/);
  assert.match(indexHtml, /<meta name="viewport"/);
});

test('event delegation: every data-action in index.html has a handler in app.js', () => {
  const actions = new Set([...indexHtml.matchAll(/data-action="([a-z-]+)"/g)].map(m => m[1]));
  assert.ok(actions.size >= 5);
  for (const a of actions) {
    if (a === 'modal-close') continue; // handled before dispatch
    assert.ok(appJs.includes(`case '${a}':`), `no handler for data-action="${a}"`);
  }
  // every data-action produced by app.js templates is handled too
  const generated = new Set([...appJs.matchAll(/data-action="([a-z-]+)"/g)].map(m => m[1]));
  for (const a of generated) {
    if (a === 'modal-close') continue;
    assert.ok(appJs.includes(`case '${a}':`), `no handler for generated data-action="${a}"`);
  }
});

test('api surface: all screens call the documented endpoints', () => {
  const endpoints = [
    '/api/status', '/api/snapshot.jpg', '/api/benchmark', '/api/stats', '/api/games', '/api/eval', '/api/calibrations',
    '/api/calibrate/auto', '/api/calibrate/confirm', '/api/calibrate/discard', '/api/calibrate/manual', '/api/calibrate/distortion',
    '/api/game/new', '/api/game/throw', '/api/game/undo', '/api/game/redo', '/api/game/correct', '/api/game/end', '/api/game/resume', '/api/game/rematch',
    '/api/pending/', '/api/diagnostics/selftest', '/api/diagnostics/logs', '/api/backup', '/api/restore', '/api/settings',
    '/api/devices/', '/api/auth', '/api/qr.png', '/api/scan/reset'
  ];
  for (const ep of endpoints) assert.ok(appJs.includes(ep), `app.js does not call ${ep}`);
  assert.ok(appJs.includes("cmd: 'ping'") || appJs.includes("cmd:'ping'"), 'websocket ping must be implemented');
  assert.ok(appJs.includes("cmd: 'hello'"), 'websocket hello must be sent');
  assert.ok(appJs.includes('scheduleReconnect'), 'automatic reconnect must be implemented');
  assert.ok(appJs.includes('/ws'), 'websocket endpoint must be used');
});

test('benchmark screen renders from the fetched JSON and handles all sections', () => {
  assert.equal(C.BENCH_SECTIONS.length, 13);
  assert.deepEqual(C.BENCH_SECTIONS, ['allSegments', 'nearBoundaries', 'lighting', 'noiseAndShadow', 'cameraMovement', 'occlusion', 'autoCalibration', 'multiViewFusion', 'rings', 'removal', 'multipleDarts', 'lensDistortion', 'latency']);
  const benchFile = path.join(webDir, 'data/benchmark.json');
  assert.ok(fs.existsSync(benchFile), 'benchmark.json asset should exist');
  const bench = JSON.parse(fs.readFileSync(benchFile, 'utf8'));
  for (const key of ['schema', 'generatedAt', 'dataKind', 'note', 'environment', 'durationMs']) {
    assert.ok(key in bench, `benchmark.json missing metadata key ${key}`);
  }
  assert.equal(bench.dataKind, 'synthetic');
  const base = ['allSegments', 'nearBoundaries', 'lighting', 'noiseAndShadow', 'cameraMovement', 'occlusion', 'autoCalibration', 'multiViewFusion', 'latency'];
  for (const key of base) {
    assert.ok(bench[key] && typeof bench[key] === 'object', `benchmark.json missing section ${key}`);
    assert.ok(appJs.includes(`b.${key}`), `benchmark screen does not read b.${key}`);
  }
  for (const key of ['allSegments']) {
    for (const f of ['total', 'detected', 'missed', 'correct', 'scoreAccuracy', 'autoAccepted', 'autoAcceptedCorrect', 'meanTipErrorMm', 'maxTipErrorMm']) {
      assert.ok(f in bench[key], `benchmark.json allSegments missing ${f}`);
    }
  }
  for (const f of ['meanMs', 'medianMs', 'p95Ms', 'maxMs', 'frames']) assert.ok(f in bench.latency, `benchmark.json latency missing ${f}`);
  const optional = ['rings', 'removal', 'multipleDarts', 'lensDistortion'];
  const presentOptional = optional.filter(k => k in bench);
  for (const key of optional) assert.ok(appJs.includes(`b.${key}`), `benchmark screen does not reference optional section ${key}`);
  if (presentOptional.length > 0) {
    assert.deepEqual(presentOptional.sort(), optional.slice().sort(), 'benchmark.json has only some v3 sections: ' + presentOptional.join(','));
  } else {
    console.warn('[web-test] benchmark.json predates the v3 sections (rings, removal, multipleDarts, lensDistortion); the screen shows them as missing and they are covered by the Kotlin benchmark tests.');
  }
  // every top-level data section present in the JSON must be referenced by the benchmark renderer
  const meta = new Set(['schema', 'generatedAt', 'dataKind', 'note', 'environment', 'durationMs']);
  for (const key of Object.keys(bench)) {
    if (meta.has(key)) continue;
    assert.ok(appJs.includes(`b.${key}`), `benchmark.json section "${key}" is not rendered by app.js`);
  }
});

test('svgs and icons are inline, no emoji-based primary icons', () => {
  assert.ok((indexHtml.match(/<svg /g) || []).length >= 11, 'navigation and brand icons should be inline SVG');
  assert.equal(/[🎯📱⚙️🏆]/.test(indexHtml + appJs), false, 'no emoji icons in markup or logic');
});

test('hit map helper and 3.2.0 web surface', () => {
  const m = C.segmentMatrix([
    { label: 'T20', hits: 3 }, { label: 'D20', hits: 1 }, { label: 'S20', hits: 2 },
    { label: 'BULL', hits: 1 }, { label: '25', hits: 2 }, { label: 'MISS', hits: 4 }
  ]);
  assert.equal(m.columns.length, 20);
  assert.equal(m.columns[0].number, 20);
  assert.deepEqual([m.columns[0].t, m.columns[0].d, m.columns[0].s], [3, 1, 2]);
  assert.equal(m.columns[19].number, 5);
  assert.equal(m.bull, 1);
  assert.equal(m.outerBull, 2);
  assert.equal(m.miss, 4);
  assert.equal(m.max, 4);
  assert.equal(m.total, 13);
  assert.equal(C.segmentMatrix([]).total, 0);
  assert.equal(C.segmentMatrix(null).columns.length, 20);
  assert.ok(appJs.includes('heatmapHtml(p.segments)'), 'stats card renders the hit map');
  assert.ok(appJs.includes('matchSummaryHtml(g)'), 'finished X01 game renders the match summary');
  assert.ok(appJs.includes("case 'game-rematch':"), 'rematch action is handled');
  assert.ok(indexHtml.includes('v3.2.0'), 'web about box shows version 3.2.0');
  assert.ok(stylesCss.includes('.heat-tbl'), 'hit map styles exist');
});

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const source = fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/vk_lite/50_music.js'), 'utf8');
const start = source.indexOf('  var RESOLVE_STEP_MS ='), end = source.indexOf('  function pollMusicDownload(', start);
const resolver = source.slice(start, end);
const verify = source.slice(source.indexOf('  function verifyPlay('), source.indexOf('\n  /** Что есть в вёрстке', source.indexOf('  function verifyPlay(')));
const cancelPlayback = source.slice(source.indexOf('  function cancelPagePlayback('), source.indexOf('  function playElement('));
function page(navigate = false) {
  let now = 100000, serial = 0, requestOrder = 0;
  const timers = new Map(), posted = [], clicks = [], events = new Set(), logs = [];
  const media = { paused: true, muted: true, currentTime: 0, currentSrc: 'blob:source', pause() { this.paused = true; } };
  const c = { playbackGeneration: 0, streamById: {}, streamIds: [], lastHlsLoad: null, pendingMusicDownload: null,
    cacheWorker: true, RESOLVE_WAIT_MS: 15000, Date: { now: () => now },
    location: { href: 'https://m.vk.ru/audio' }, window: { __vkCompat: { generation: () => c.generation } },
    generation: 1, URL, STREAMS_BATCH: 50, startResolveLookup() {}, VkApi: { ready: () => false },
    acceptedOrder: {}, streamFloors: {},
    setTimeout: (fn, delay) => { const id = ++serial; timers.set(id, { fn, at: now + delay }); return id; },
    currentMedia: () => media, currentTrackId: () => '', isPlaylistPage: () => false, isSearchPage: () => false,
    musicStreamFor: id => !c.streamFloors[id] || c.acceptedOrder[id] > c.streamFloors[id] ? c.streamById[id] || '' : '',
    musicStreamDetails: (id, url) => url ? { url, expiresAt: now + 300, observedAt: now } : null,
    invalidateMusicStreams: (ids, force) => {
      if (!force.length) return;
      const floor = ++requestOrder;
      ids.filter(id => force.includes(id)).forEach(id => { c.streamFloors[id] = floor; });
    },
    trackElement: id => navigate && c.generation === 1 && id === '1_21' ? null : ({ id }),
    isMyAudiosPage: () => c.generation === 1,
    playElement: (row, id) => { c.playbackGeneration++; clicks.push(id); },
    goToMyBlock: (id, beforeClick) => {
      if (!navigate) return false;
      const href = 'https://m.vk.ru/audio?act=block&block=fixture';
      if (beforeClick) beforeClick(href);
      c.location.href = href;
      c.setTimeout(() => {
        c.generation++;
        c.acceptedOrder['1_21'] = ++requestOrder;
        c.streamById['1_21'] = 'verified-1_21';
      }, 40);
      return true;
    },
    music: () => c.goToMyBlock(),
    MusicDiagnostics: { begin() {}, capture() {} }, traceMusic() {}, postToApp: value => posted.push(value),
    Diag: { event: (...args) => logs.push(args) },
    NetTap: { onHost: () => true, requestStamp: () => ({ order: 1 }) }, document: { addEventListener: (name, fn) => events.add(name), removeEventListener: name => events.delete(name) },
    mediaBrief: () => '', retryClickIfSilent: () => { c.retries++; }, retries: 0 };
  Object.assign(c, { PENDING_PLAY_KEY: 'fixture', pendingTimer: 0, continueTimer: 0, pending: '', pagePlaySelection: null,
    onRouteChange: fn => { c.routeChanged = fn; }, scheduleReport() {},
    store: (_, value) => { c.pending = value; }, clearTimeout: id => timers.delete(id) });
  vm.createContext(c); vm.runInContext(resolver + '\n' + verify + '\n' + cancelPlayback, c);
  function advance(ms) {
    const target = now + ms;
    for (let steps = 0; steps < 10000; steps++) {
      const entry = [...timers].filter(([, x]) => x.at <= target).sort((a, b) => a[1].at - b[1].at)[0];
      if (!entry) break;
      timers.delete(entry[0]); now = entry[1].at; entry[1].fn();
    }
    now = target;
  }
  return { c, posted, clicks, events, logs, media, advance,
    resolve: (operation, force = []) => c.resolveByPlaying('1_2', JSON.stringify({ operation, force })) };
}
let passed = 0;
function test(name, fn) { fn(); passed++; console.log('PASS', name); }
test('serving a confirmed URL needs no play and hidden fallback cleanup pauses only its own media', () => {
  const main = page();
  main.c.cacheWorker = false;
  main.media.paused = false;
  main.media.muted = false;
  main.media.currentTime = 31;
  const known = page();
  known.c.streamById['1_2'] = 'verified-address';
  known.resolve('known');
  known.advance(300);
  assert.equal(known.posted[0].items[0].sourceId, '1_2');
  assert.deepEqual(known.clicks, []);
  assert.deepEqual(known.logs, []);

  const hidden = page();
  hidden.resolve('fallback');
  assert.deepEqual(hidden.clicks, ['1_2']);
  assert.deepEqual(hidden.logs, [['debug', 'кэш музыки: запрос служебного воспроизведения']]);
  hidden.media.paused = false;
  hidden.c.stopResolveByPlaying();
  assert.equal(hidden.media.paused, true);
  assert.equal(main.media.paused, false);
  assert.equal(main.media.muted, false);
  assert.equal(main.media.currentTime, 31);
  assert.deepEqual(main.clicks, []);
});
test('old polling callback cannot resolve a new request for the same track', () => {
  const p = page(); p.resolve('old'); p.advance(80); p.c.stopResolveByPlaying(); p.resolve('new');
  p.c.streamById['1_2'] = 'https://cs1.vkuseraudio.ru/new'; p.advance(300);
  assert.equal(p.posted.length, 1); assert.equal(p.posted[0].operation, 'new');
});
test('queued step of a superseded operation cannot click the next operation again', () => {
  const p = page(); p.c.streamById['1_2'] = 'old-address'; p.resolve('old');
  p.resolve('new', ['1_2']); assert.equal(p.clicks.length, 1); p.advance(1); assert.equal(p.clicks.length, 1);
});
test('forced recovery bypasses the known URL and reports the fresh URL with its operation', () => {
  const p = page(); p.c.streamById['1_2'] = 'old-address'; p.c.streamIds = ['1_2'];
  p.resolve('refresh', ['1_2']); assert.equal(p.c.musicStreamFor('1_2'), '');
  assert.equal(p.posted.length, 0);
  p.c.streamById['1_2'] = 'fresh-address'; p.c.acceptedOrder['1_2'] = 2; p.advance(200);
  assert.equal(p.posted[0].items[0].url, 'fresh-address'); assert.equal(p.posted[0].operation, 'refresh');
});
test('lookup timeout produces one terminal missing result, without a replay loop', () => {
  const p = page(); p.resolve('timeout'); p.advance(30000);
  assert.equal(p.posted.length, 1); assert.equal(p.posted[0].missing[0], '1_2'); assert.equal(p.posted[0].operation, 'timeout');
});
test('cancellation invalidates callbacks before a late stream becomes available', () => {
  const p = page(); p.resolve('cancel'); p.c.stopResolveByPlaying(); p.c.streamById['1_2'] = 'late'; p.advance(30000);
  assert.equal(p.posted.length, 0);
});
test('invalid operation tokens cannot start a lookup', () => {
  const p = page(); assert.equal(p.resolve('bad";operation'), false); assert.equal(p.clicks.length, 0);
});
test('verification timer of a previous playback cannot retry-click a newer track', () => {
  const p = page(); p.c.verifyPlay(1); p.c.playbackGeneration++; p.advance(5000);
  assert.equal(p.c.retries, 0); assert.equal(p.events.size, 0);
});
test('native takeover cancels retry but the current web choice can still retry', () => {
  const old = page();
  old.c.verifyPlay(1);
  old.advance(1000);
  old.c.cancelPagePlayback();
  old.advance(4000);
  assert.equal(old.c.retries, 0);
  assert.equal(old.events.size, 0);
  const current = page();
  current.c.verifyPlay(2);
  current.advance(5000);
  assert.equal(current.c.retries, 1);
});
test('controlled navigation in the second portion preserves every one of 99 outcomes', () => {
  const p = page(true);
  for (let first = 1; first <= 99; first += 20) {
    const ids = Array.from({ length: Math.min(20, 100 - first) }, (_, i) => '1_' + (first + i));
    const operation = 'group-' + first;
    for (const id of ids) if (first !== 21) p.c.streamById[id] = 'verified-' + id;
    if (first === 21) p.c.streamById['1_22'] = 'verified-1_22';
    p.c.resolveByPlaying(ids.join(','), JSON.stringify({ operation }));
    if (first === 21) {
      p.advance(200);
      for (const id of ids.slice(2)) p.c.streamById[id] = 'late-' + id;
      p.advance(500);
      for (const id of ids.slice(2)) {
        p.c.streamById[id] = 'verified-' + id;
        p.c.acceptedOrder[id] = 2;
      }
    }
    p.advance(8000);
  }
  assert.equal(p.posted.length, 99);
  assert.deepEqual(p.posted.flatMap(x => Array.from(x.missing)), []);
  const items = p.posted.flatMap(x => Array.from(x.items));
  assert.equal(new Set(items.map(x => x.id)).size, 99);
  assert(items.every(item => item.url === 'verified-' + item.id && item.id === item.sourceId));
  assert.equal(p.posted.filter(x => x.operation === 'group-21').length, 20);
});
test('stopping a hidden lookup clears pending click and list pagination', () => {
  const p = page();
  p.c.generation = 2;
  p.c.trackElement = () => null;
  p.c.music = (_, id) => {
    p.c.store('fixture', id);
    p.c.pendingTimer = p.c.setTimeout(() => p.clicks.push(id), 300);
  };
  p.resolve('cancelled');
  assert.equal(p.c.pending, '1_2');
  p.c.stopResolveByPlaying();
  p.advance(20000);
  assert.equal(p.c.pending, null);
  assert.equal(p.clicks.length, 0);
  assert.equal(p.posted.length, 0);
});
test('unrelated navigation cancels the old generation', () => {
  const p = page();
  p.resolve('old');
  p.c.generation++;
  p.c.streamById['1_2'] = 'late-old';
  p.advance(500);
  assert.deepEqual(Array.from(p.posted[0].missing), ['1_2']);
});
test('explicit selection keeps its intended route and loses deferred work on other routes', () => {
  const p = page();
  const destination = 'https://m.vk.ru/audio?act=block&block=expected';
  p.c.pagePlaySelection = { route: destination };
  p.c.pendingTimer = p.c.setTimeout(() => p.clicks.push('late'), 300);
  p.c.location.href = destination;
  p.c.routeChanged();
  assert(p.c.pagePlaySelection);
  p.c.location.href = 'https://m.vk.ru/audio?act=search';
  p.c.routeChanged();
  p.c.location.href = destination;
  p.advance(1000);
  assert.equal(p.c.pagePlaySelection, null);
  assert.equal(p.clicks.length, 0);
});
console.log(`PASS ${passed} music operation checks`);

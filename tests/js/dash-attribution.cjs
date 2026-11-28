const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const source = fs.readFileSync(path.join(__dirname, '../../app/src/main/assets/vk_lite/50_music.js'), 'utf8');
function between(start, end) {
  const a = source.indexOf(start), b = source.indexOf(end, a); assert(a >= 0 && b > a); return source.slice(a, b);
}
const identity = between('  function currentTrackId()', '\n  /** Строка списка');
const apiTrack = between('  function apiNumber(', '  function apiAudioList(');
const memory = between('  function apiStreams(', '\n  function publicMusicTrack(');
const attribution = between('  function collectApiStreams(', '\n  // Плеер страницы получает адрес');
const CDN = 'https://cs1.vkuseraudio.ru/';
function page() {
  const timers = [], stages = []; let onRequest, listener;
  const c = { playbackGeneration: 0, musicTracks: { '1_2': { title: 'one', artist: 'artist' } }, musicHint: { id: '1_2' },
    streamById: {}, streamIds: [], STREAM_MEMORY: 20, streamFloors: new Map(), retiredStreamFloor: 0, pendingMusicDownload: null,
    document: { querySelector: () => null }, navigator: { mediaSession: { metadata: null } },
    norm: s => String(s).toLowerCase().trim(), Date: { now: () => 100000 }, URL,
    setTimeout: fn => timers.push(fn), report() {},
    Diag: { debug() {} }, MusicDiagnostics: { capture: x => stages.push(x), network() {} },
    NetTap: { onHost: u => u.startsWith(CDN), onRequest: fn => { onRequest = fn; },
      listen: spec => { listener = spec; }, onResponse() {} } };
  vm.createContext(c); vm.runInContext([identity, apiTrack, memory, attribution].join('\n'), c);
  function begin(url, type = 'dash') {
    onRequest(CDN + url); assert(listener.wants(CDN + url));
    return () => listener.onText(CDN + url, '', type === 'dash' ? '<MPD></MPD>' : '#EXTM3U\n');
  }
  function api(format, url, id = 2) {
    c.collectApiStreams({ owner_id: 1, id, title: 'one', audio_streams: [{ format, url: CDN + url }] }, 0);
  }
  return { c, stages, api, begin, response: (url, type) => begin(url, type)(),
    settle: () => { for (let i = 0; i < 20 && timers.length; i++) timers.shift()(); } };
}
let passed = 0;
function test(name, fn) { fn(); passed++; console.log('PASS', name); }
test('a selected row cannot establish DASH manifest identity', () => {
  const p = page(); p.c.document.querySelector = () => ({ getAttribute: () => '1_2' });
  p.response('manifest?key=one'); p.settle();
  assert.equal(p.c.musicStreamFor('1_2'), ''); assert(p.stages.includes('dash-unattributed'));
});
test('requested ID alone cannot attribute a DASH manifest', () => {
  const p = page(); p.response('manifest'); p.settle();
  assert.equal(p.c.musicStreamFor('1_2'), ''); assert(p.stages.includes('dash-unattributed'));
});
test('unique Media Session metadata cannot establish DASH manifest identity', () => {
  const p = page(); p.c.navigator.mediaSession.metadata = { title: 'ONE', artist: 'Artist' };
  p.response('manifest'); p.settle(); assert.equal(p.c.musicStreamFor('1_2'), '');
});
test('DASH from an ID-bearing API record remains usable with duplicate metadata', () => {
  const p = page(); p.c.musicTracks['1_3'] = { title: 'one', artist: 'artist' };
  p.c.navigator.mediaSession.metadata = { title: 'one', artist: 'artist' };
  p.api('dash', 'correct.mpd', 3);
  assert.equal(p.c.musicStreamFor('1_2'), '');
  assert.equal(p.c.musicStreamFor('1_3'), CDN + 'correct.mpd');
});
test('HLS requires an ID-bearing record even with a current hint', () => {
  const p = page(); p.response('index.m3u8', 'hls'); p.settle();
  assert.equal(p.c.musicStreamFor('1_2'), '');
  p.api('hls', 'index.m3u8'); assert.equal(p.c.musicStreamFor('1_2'), CDN + 'index.m3u8');
});
test('an unsolicited newer manifest cannot overwrite an ID-bearing stream', () => {
  const p = page(); p.c.document.querySelector = () => ({ getAttribute: () => '1_2' });
  p.api('dash', 'correct.mpd'); p.response('prefetch'); p.settle();
  assert.equal(p.c.musicStreamFor('1_2'), CDN + 'correct.mpd');
});
test('raw manifest response from a previous playback generation stays diagnostic', () => {
  const p = page(); p.c.document.querySelector = () => ({ getAttribute: () => '1_2' });
  const finish = p.begin('old'); p.c.playbackGeneration++; finish(); p.settle();
  assert.equal(p.c.musicStreamFor('1_2'), '');
});
test('diagnostic manifest handling does not schedule attribution timers', () => {
  const p = page(); p.c.document.querySelector = () => ({ getAttribute: () => '1_2' });
  p.response('old'); p.c.playbackGeneration++; p.settle();
  assert.deepEqual(p.stages.filter(stage => stage.includes('attribute')), ['dash-unattributed']);
});
console.log(`PASS ${passed} DASH attribution checks`);

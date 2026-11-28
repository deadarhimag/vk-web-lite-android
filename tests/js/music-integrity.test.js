const assert = require('node:assert/strict');
const test = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const assets = path.join(__dirname, '../../app/src/main/assets/vk_lite');
const musicSource = fs.readFileSync(path.join(assets, '50_music.js'), 'utf8');
const coreSource = fs.readFileSync(path.join(assets, '00_core.js'), 'utf8');
const A = '1_1', B = '1_2', C = '1_3';
const sourceA = 'https://cs1.vkuseraudio.ru/a.mp3';
const sourceB = 'https://cs1.vkuseraudio.ru/b.mp3';

function between(source, start, end) {
  const a = source.indexOf(start), b = source.indexOf(end, a + start.length);
  assert(a >= 0 && b > a, start);
  return source.slice(a, b);
}

function page() {
  const out = [], timers = [], requests = [], media = { currentSrc: sourceA, tagName: 'AUDIO', pause() {}, muted: false };
  let at = 100000, order = 0, selected = '', onRequest, listener;
  const c = {
    Date: { now: () => at }, URL, AbortController, streamById: {}, streamIds: [], STREAM_MEMORY: 20, playbackGeneration: 0,
    musicTracks: {}, pendingMusicDownload: null, DOWNLOAD_WAIT_MS: 18000, RESOLVE_WAIT_MS: 15000,
    cacheWorker: true, CONFIG: { bridge: 'Bridge' }, location: { href: 'https://m.vk.ru/audio' },
    window: { Bridge: { postMessage: value => out.push(JSON.parse(value)) } },
    navigator: { mediaSession: { metadata: { title: 'A', artist: 'Artist A' } } },
    prune() {}, tracked: new Set([media]), isActive: () => true, onPlaybackTick() {}, musicNowPlaying: () => null,
    playingTrackFacts: () => ({ id: selected, added: true }), artworkOf: () => '', endedSeen: false, lastSent: '',
    currentMedia: () => media, currentTrackId: () => selected, observedTrackId: () => selected,
    isPlaylistPage: () => false, isSearchPage: () => false, trackElement: id => ({ id }),
    music: () => true, playElement: () => { c.playbackGeneration++; }, report() {},
    postToApp: msg => out.push(msg), traceMusic() {}, Diag: { warn() {}, debug() {} },
    MusicDiagnostics: { begin() {}, capture() {}, network() {}, response() {} },
    NetTap: { requestStamp: () => ({ order: ++order, at, route: c.musicPageGeneration() }), onHost: u => typeof u === 'string' && u.startsWith('https://cs1.vkuseraudio.ru/'),
      onRequest: fn => { onRequest = fn; }, listen: spec => { listener = spec; }, onResponse() {} },
    VkApi: { ready: () => true, call: (method, params, callback, retry, options) => requests.push({ method, params, callback, options }) },
    setTimeout: (fn, ms) => { const timer = { fn, at: at + ms }; timers.push(timer); return timer; },
    clearTimeout: timer => { if (timer) timer.cancelled = true; },
  };
  vm.createContext(c);
  vm.runInContext([
    between(musicSource, '  function apiNumber(', '  function apiAudioList('),
    between(musicSource, '  function apiStreams(', '  function publicMusicTrack('),
    between(musicSource, '  function collectApiStreams(', '  // Плеер страницы получает адрес'),
    between(musicSource, '  function postMusicDownload(', '  // Поиск мог полностью загрузить новую страницу'),
  ].join('\n'), c);
  const core = between(coreSource, '  function audioUrlOf(', '    bridge.postMessage(message);') + '    bridge.postMessage(message);\n  }';
  vm.runInContext(core, c);
  function advance(ms) {
    const target = at + ms;
    for (;;) {
      timers.sort((a, b) => a.at - b.at);
      if (!timers.length || timers[0].at > target) break;
      const timer = timers.shift();
      at = timer.at;
      if (!timer.cancelled) timer.fn();
    }
    at = target;
  }
  return { c, out, media, advance, requests, select: id => { selected = id; },
    resolve: (id, operation = 'op') => c.resolveByPlaying(id, JSON.stringify({ operation })),
    audio: (id, url, format = 'mp3') => ({ id: +id.split('_')[1], owner_id: 1, title: 'Same name', artist: 'Same artist',
      audio_streams: [{ format, url }] }),
    manifest: (url, text) => { onRequest(url); return () => listener.onText(url, '', text); } };
}

test('automatic cache never exports the previous element source under the new track ID', () => {
  const p = page();
  p.select(B);
  p.c.report();
  assert.equal(p.out[0].trackId, B);
  assert.equal(p.out[0].audioUrl, '');
});

test('the three download entry points reject the previous element source', () => {
  const bulk = page();
  bulk.select(B);
  bulk.resolve(B);
  bulk.advance(160);
  assert.equal(bulk.out.length, 0, 'batch resolver emitted unbound audio');

  const immediate = page();
  immediate.select(B);
  immediate.c.requestMusicDownload(B);
  assert.equal(immediate.out.length, 0, 'immediate download emitted unbound audio');

  const polled = page();
  polled.select(A);
  polled.c.requestMusicDownload(B);
  polled.select(B);
  polled.advance(110);
  assert.equal(polled.out.length, 0, 'download poll emitted unbound audio');
});

test('known A and independently bound B remain available while A is the element source', () => {
  const p = page();
  p.c.onAudioApi('', {}, [p.audio(A, sourceA), p.audio(B, sourceB)]);
  p.select(A);
  p.c.report();
  assert.equal(p.out[0].audioUrl, sourceA);
  p.c.requestMusicDownload(B);
  assert.equal(p.out[1].url, sourceB);
  assert.equal(p.out[1].id, B);
  assert.equal(p.media.muted, false);
});

test('prefetched HLS and late DASH alone never infer track identity from a moving row', () => {
  const p = page();
  p.select(A);
  const old = p.manifest('https://cs1.vkuseraudio.ru/a.mpd', '<MPD></MPD>');
  p.c.playbackGeneration++;
  p.select(B);
  old();
  p.manifest('https://cs1.vkuseraudio.ru/c.m3u8', '#EXTM3U\n')();
  p.manifest('https://cs1.vkuseraudio.ru/late.mpd', '<MPD></MPD>')();
  p.advance(13000);
  assert.equal(p.c.musicStreamFor(B), '');
  assert.equal(p.c.musicStreamFor(C), '');
});

test('rapid A to B to C and late API responses settle only the independently matched target', () => {
  const p = page();
  p.select(A);
  p.resolve(A, 'A');
  p.select(B);
  p.resolve(B, 'B');
  p.select(C);
  p.resolve(C, 'C');
  p.c.onAudioApi('', {}, [p.audio(A, sourceA), p.audio(B, sourceB)]);
  p.advance(180);
  assert.equal(p.out.length, 0);
  const dash = 'https://cs1.vkuseraudio.ru/c.mpd';
  p.c.onAudioApi('', {}, [p.audio(C, dash, 'dash')]);
  p.advance(180);
  const replies = p.out.filter(msg => msg.type === 'musicStreams');
  assert.equal(replies.length, 1);
  assert.equal(replies[0].operation, 'C');
  assert.equal(replies[0].items[0].id, C);
  assert.equal(replies[0].items[0].sourceId, C);
  assert.equal(replies[0].items[0].url, dash);
});

test('same authenticated URL can be reused only when explicitly bound to each ID', () => {
  const p = page();
  p.c.onAudioApi('', {}, [p.audio(A, sourceA)]);
  assert.equal(p.c.musicStreamFor(B), '');
  p.c.onAudioApi('', {}, [p.audio(B, sourceA)]);
  assert.equal(p.c.musicStreamFor(A), sourceA);
  assert.equal(p.c.musicStreamFor(B), sourceA);
});

test('authorized lookup uses the requested ID and existing access key', () => {
  const p = page();
  p.c.musicTracks[B] = { title: 'Track B', artist: 'Artist B', key: 'fixtureKey' };
  p.c.requestMusicDownload(B);
  assert.equal(p.requests.length, 1);
  assert.equal(p.requests[0].method, 'audio.getById');
  assert.equal(p.requests[0].params.audios, B + '_fixtureKey');
  p.requests[0].callback(null, [p.audio(A, sourceA), p.audio(B, sourceB)]);
  p.advance(110);
  assert.equal(p.out.length, 1);
  assert.equal(p.out[0].id, B);
  assert.equal(p.out[0].sourceId, B);
  assert.equal(p.out[0].url, sourceB);
  assert.equal(p.out[0].title, 'Track B');
  if (process.env.MUSIC_INTEGRITY_FIXTURES) {
    fs.writeFileSync(path.join(process.env.MUSIC_INTEGRITY_FIXTURES, 'bridge.json'), JSON.stringify(p.out[0]), { flag: 'wx' });
  }
});

test('network failure times out once and a later retry can resolve the correct track', () => {
  const p = page();
  p.select(B);
  p.c.requestMusicDownload(B);
  p.requests[0].callback('fixture network error');
  p.advance(19000);
  assert.equal(p.out.length, 1);
  assert.equal(p.out[0].ok, false);
  assert.equal(p.out[0].reason, 'timeout');
  p.c.requestMusicDownload(B);
  p.requests[1].callback(null, [p.audio(B, sourceB)]);
  p.advance(110);
  assert.equal(p.out.length, 2);
  assert.equal(p.out[1].url, sourceB);
});

test('a navigation invalidates an operation before it can forward a late result', () => {
  const manual = page();
  manual.c.requestMusicDownload(B);
  manual.c.location.href += '?from=other';
  manual.requests[0].callback(null, [manual.audio(B, sourceB)]);
  manual.advance(150);
  assert.equal(manual.out[0].reason, 'cancelled');
  assert.equal(manual.out[0].url, '');

  const bulk = page();
  bulk.resolve(B);
  bulk.c.location.href += '?from=other';
  bulk.requests[0].callback(null, [bulk.audio(B, sourceB)]);
  bulk.advance(160);
  assert.equal(bulk.out.length, 1);
  assert.equal(bulk.out[0].operation, 'op');
  assert.equal(bulk.out[0].missing[0], B);
  assert.equal(bulk.out[0].items.length, 0);
});

const staleB = 'https://cs1.vkuseraudio.ru/stale.mp3';
test('forced refresh ignores the old callback and accepts a source from its own request', () => {
  const p = page();
  p.resolve(B, 'old');
  p.resolve(B, 'new');
  p.c.stopResolveByPlaying();
  p.c.resolveByPlaying(B, JSON.stringify({ operation: 'refresh', force: [B] }));
  assert.equal(p.requests.length, 3);
  p.requests[0].callback(null, [p.audio(B, staleB)]);
  p.advance(180);
  assert.equal(p.out.filter(x => x.operation === 'refresh').length, 0);
  p.requests[2].callback(null, [p.audio(B, sourceB)]);
  p.advance(180);
  assert.equal(p.out.find(x => x.operation === 'refresh').items[0].url, sourceB);
});

test('a late older request cannot replace the source of a newer request', () => {
  const p = page();
  p.resolve(B, 'old');
  p.resolve(B, 'new');
  p.requests[1].callback(null, [p.audio(B, sourceB)]);
  p.requests[0].callback(null, [p.audio(B, staleB)]);
  assert.equal(p.c.musicStreamFor(B), sourceB);
});

test('going away and returning to the same URL cancels the old manual download', () => {
  const p = page();
  let gen = 1;
  p.c.window.__vkCompat = { generation: () => gen };
  p.c.requestMusicDownload(B);
  const old = p.c.location.href;
  p.c.location.href = 'https://m.vk.ru/feed';
  gen++;
  p.c.location.href = old;
  gen++;
  p.requests[0].callback(null, [p.audio(B, sourceB)]);
  p.advance(110);
  assert.equal(p.out[0].ok, false);
});


test('an older page response cannot displace a newer format or revive an expired URL', () => {
  const p = page();
  const old = p.c.NetTap.requestStamp();
  const recent = p.c.NetTap.requestStamp();
  p.c.onAudioApi('', {}, [p.audio(B, 'https://cs1.vkuseraudio.ru/b.mpd', 'dash')], recent);
  p.c.onAudioApi('', {}, [p.audio(B, sourceB)], old);
  assert.equal(p.c.musicStreamFor(B), 'https://cs1.vkuseraudio.ru/b.mpd');
  p.advance(300001);
  p.c.onAudioApi('', {}, [p.audio(B, 'https://cs1.vkuseraudio.ru/b.mpd', 'dash')], recent);
  assert.equal(p.c.musicStreamFor(B), '');
});

test('when page authorization appears late, the active operation starts one lookup', () => {
  const p = page();
  let ready = false;
  p.c.VkApi.ready = () => ready;
  p.resolve(B);
  p.advance(500);
  assert.equal(p.requests.length, 0);
  ready = true;
  p.advance(500);
  assert.equal(p.requests.length, 1);
  assert.equal(p.requests[0].options.skipPageApi, true);
  p.c.stopResolveByPlaying();
  assert.equal(p.requests[0].options.signal.aborted, true);
  p.requests[0].callback(null, [p.audio(B, staleB)]);
  assert.equal(p.c.musicStreamFor(B), '');
});

test('return to the same URL invalidates standalone and hidden batches before a retry', () => {
  for (const start of [(p, id) => p.c.resolveStreams(id), (p, id) => p.resolve(id)]) {
    const p = page();
    let gen = 1;
    p.c.window.__vkCompat = { generation: () => gen };
    start(p, B);
    gen += 2;
    p.requests[0].callback(null, [p.audio(B, staleB)]);
    p.advance(600);
    assert.equal(p.c.musicStreamFor(B), '');
    assert.equal(p.requests[0].options.signal.aborted, true);
    assert(!p.out.some(x => (x.items || []).length));
    start(p, B);
    p.requests[1].callback(null, [p.audio(B, sourceB)]);
    p.advance(600);
    assert(p.out.some(x => (x.items || []).some(item => item.url === sourceB)));
  }
});

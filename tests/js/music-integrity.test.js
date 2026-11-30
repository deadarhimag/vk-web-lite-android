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
    streamFloors: new Map(), retiredStreamFloor: 0, musicTracks: {}, pendingMusicDownload: null, DOWNLOAD_WAIT_MS: 18000, RESOLVE_WAIT_MS: 15000,
    cacheWorker: true, CONFIG: { bridge: 'Bridge' }, location: { href: 'https://m.vk.ru/audio' },
    window: { Bridge: { postMessage: value => out.push(JSON.parse(value)) } },
    navigator: { mediaSession: { metadata: { title: 'A', artist: 'Artist A' } } },
    prune() {}, tracked: new Set([media]), isActive: () => true, onPlaybackTick() {}, musicNowPlaying: () => null,
    playingTrackFacts: () => ({ id: selected, added: true }), artworkOf: () => '', endedSeen: false, lastSent: '', pagePlaySelection: null,
    pageAudioBlocked: false, actuallyPlaying: media,
    currentMedia: () => media, currentTrackId: () => selected, observedTrackId: () => selected,
    isPlaylistPage: () => false, isSearchPage: () => false, trackElement: id => ({ id }),
    music: () => true, playElement: () => { c.playbackGeneration++; }, report() {}, cancelPagePlayback() {},
    postToApp: msg => out.push(msg), traceMusic() {}, Diag: { warn() {}, debug() {}, event() {} },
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
    between(musicSource, '  function apiStreams(', '  function rememberApiAudio('),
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

test('the same track ID from a record and confirmed blob playback resolves the same bound source', () => {
  function resolveFrom(id, p) {
    p.c.musicTracks[B] = { title: 'Track B', artist: 'Artist B', key: 'fixtureKey' };
    p.resolve(id);
    const lookup = p.requests[0];
    assert.equal(lookup.method, 'audio.getById');
    assert.equal(lookup.params.audios, B + '_fixtureKey');
    lookup.callback(null, [p.audio(A, sourceA), p.audio(B, sourceB)]);
    p.advance(180);
    const reply = p.out.find(message => message.type === 'musicStreams');
    assert.equal(reply.items.length, 1);
    const candidate = reply.items[0];
    assert.equal(candidate.id, B);
    assert.equal(candidate.sourceId, B);
    assert.equal(candidate.url, sourceB);
    return { ...candidate };
  }

  const automatic = page();
  automatic.c.MusicRows = { playing: () => B, current: () => B };
  automatic.c.document = { title: '' };
  automatic.c.navigator.mediaSession.metadata = null;
  automatic.media.currentSrc = 'blob:fixture';
  automatic.c.report();
  const state = automatic.out[0];
  assert.equal(state.playingTrackId, B);
  assert.equal(state.audioUrl, '');
  assert.deepEqual(resolveFrom(state.playingTrackId, automatic), resolveFrom(B, page()));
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

const refresh = (p, id = B) => p.c.resolveByPlaying(id, JSON.stringify({ operation: 'refresh', force: [id] }));

test('ordinary lookup uses the recovered DASH instead of the rejected MP3', () => {
  const p = page();
  p.c.onAudioApi('', {}, [p.audio(B, staleB)], p.c.NetTap.requestStamp());
  refresh(p);
  const dash = 'https://cs1.vkuseraudio.ru/b.mpd';
  p.requests[0].callback(null, [p.audio(B, dash, 'dash')]);
  p.advance(180);
  assert.equal(p.out.find(x => x.operation === 'refresh').items[0].url, dash);
  assert.equal(p.c.musicStreamFor(B), dash);
});

test('failed recovery leaves the rejected MP3 unavailable to ordinary lookup', () => {
  const p = page();
  p.c.onAudioApi('', {}, [p.audio(B, staleB)], p.c.NetTap.requestStamp());
  refresh(p);
  p.requests[0].callback('fixture error');
  p.advance(16000);
  assert.equal(p.out.find(x => x.operation === 'refresh').items.length, 0);
  assert.equal(p.c.musicStreamFor(B), '');
});

test('successful recovery accepts the same URL with new evidence and preserves the absolute deadline', () => {
  const p = page();
  p.c.onAudioApi('', {}, [p.audio(B, sourceB)], p.c.NetTap.requestStamp());
  p.advance(100);
  refresh(p);
  p.advance(50);
  p.requests[0].callback(null, [p.audio(B, sourceB)]);
  p.advance(150);
  const item = p.out.find(x => x.operation === 'refresh').items[0];
  assert.equal(item.expiresAt, 400100);
  assert.equal(item.observedAt, 100100);
  p.c.requestMusicDownload(B);
  assert.equal(p.out.at(-1).expiresAt, item.expiresAt);
  p.advance(299800);
  assert.equal(p.c.musicStreamFor(B), '');
});

test('new alternatives survive format switching, but pre-recovery MP3 is withheld from snapshots', () => {
  const p = page();
  const dash = 'https://cs1.vkuseraudio.ru/b.mpd';
  const hls = 'https://cs1.vkuseraudio.ru/b.m3u8';
  p.c.musicTracks[B] = { id: B };
  p.c.onAudioApi('', {}, [p.audio(B, staleB), p.audio(A, sourceA)], p.c.NetTap.requestStamp());
  refresh(p);
  const both = p.audio(B, dash, 'dash');
  both.audio_streams.push({ format: 'hls', url: hls });
  p.requests[0].callback(null, [both]);
  p.advance(160);
  assert.equal(p.c.musicStreamFor(B), hls);
  assert.equal(p.c.publicMusicTrack(B).url, '');
  assert.equal(p.c.musicStreamFor(A), sourceA);
  p.select(B);
  p.c.report();
  assert.equal(p.out.at(-1).audioUrl, hls);
  assert.equal(p.out.at(-1).audioExpiresAt, 400000);
  p.c.resolveStreams(B);
  assert.equal(p.out.at(-1).items[0].url, hls);
  p.advance(160);
  refresh(p);
  p.requests[1].callback(null, [p.audio(B, sourceB)]);
  p.advance(160);
  assert.equal(p.c.publicMusicTrack(B).url, sourceB);
});

test('cancellation and source eviction do not reopen DOM or an older in-flight response', () => {
  const p = page();
  const old = p.c.NetTap.requestStamp();
  p.c.onAudioApi('', {}, [p.audio(B, staleB)], old);
  refresh(p);
  p.c.stopResolveByPlaying();
  p.requests[0].callback(null, [p.audio(B, sourceB)]);
  for (let id = 10; id < 31; id++) {
    p.c.rememberStreams('1_' + id, { mp3: sourceA });
  }
  assert.equal(p.c.streamById[B], undefined);
  p.c.rememberStreams(B, { mp3: staleB });
  p.c.onAudioApi('', {}, [p.audio(B, staleB)], old);
  assert.equal(p.c.musicStreamFor(B), '');
  p.c.onAudioApi('', {}, [p.audio(B, sourceB)], p.c.NetTap.requestStamp());
  assert.equal(p.c.musicStreamFor(B), sourceB);
});

test('capacity pressure in the recovery fences still cannot admit an evicted rejection', () => {
  const p = page();
  p.c.STREAM_MEMORY = 2;
  const old = p.c.NetTap.requestStamp();
  p.c.rememberStreams(B, { mp3: staleB }, old);
  p.c.invalidateMusicStreams([B], [B]);
  p.c.invalidateMusicStreams([A], [A]);
  p.c.invalidateMusicStreams([C], [C]);
  assert.equal(p.c.streamFloors.size, 2);
  assert(!p.c.streamFloors.has(B));
  p.c.rememberStreams(B, { mp3: staleB }, old);
  p.c.rememberStreams(B, { mp3: staleB });
  assert.equal(p.c.musicStreamFor(B), '');
  p.c.rememberStreams(B, { mp3: sourceB }, p.c.NetTap.requestStamp());
  assert.equal(p.c.musicStreamFor(B), sourceB);
});

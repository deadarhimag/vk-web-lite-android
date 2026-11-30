// Exercise the actual hooks together in the shared scope used by PageScripts.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const base = path.resolve(__dirname, '../../app/src/main/assets/vk_lite');
const read = name => fs.readFileSync(path.join(base, name), 'utf8');
function section(source, start, end) {
  const a = source.indexOf(start), b = source.indexOf(end, a);
  assert(a >= 0 && b > a); return source.slice(a, b);
}
const core = section(read('00_core.js'), '  // Плееры часто создают new Audio()', '  // Элементы в DOM');
const worker = section(read('50_music.js'), '  var cacheWorker =', '  var RESOLVE_STEP_MS');
const diagnostics = read('45_music_diagnostics.js');
let passed = 0;
for (const hidden of [false, true]) for (const mode of ['absent', 'off', 'on']) {
  let calls = 0, tracked = 0, fail;
  const result = Promise.resolve('native result');
  function Media() {}
  Media.prototype.play = function (...args) {
    calls++; assert.equal(this, media); assert.deepEqual(args, ['argument']);
    assert.equal(this.muted, hidden); assert.equal(this.volume, hidden ? 0 : 1);
    if (fail) throw fail; return result;
  };
  const media = Object.assign(new Media(), { muted: false, volume: 1, tagName: 'AUDIO' });
  const c = { CONFIG: { cacheWorker: hidden, collectDump: mode === 'on' }, HTMLMediaElement: Media,
    track: () => tracked++, current: null, endedSeen: true, document: { addEventListener() {} },
    window: {}, navigator: {} };
  vm.createContext(c);
  vm.runInContext(core + '\n' + (mode === 'absent' ? '' : diagnostics) + '\n' + worker, c);
  // Before the fix this call throws RangeError in both hidden-window cases.
  assert.equal(media.play('argument'), result);
  assert.equal(calls, 1); assert.equal(tracked, 1); assert.equal(c.current, media); assert.equal(c.endedSeen, false);
  fail = Error('native failure'); assert.throws(() => media.play('argument'), e => e === fail);
  assert.equal(calls, 2); assert.equal(tracked, 2);
  passed++; console.log(`PASS combined media hooks worker=${hidden} diagnostics=${mode}`);
}
{
  let observed = '', marked = '', reports = 0;
  const bound = new Map();
  const logged = [];
  const src = read('00_core.js');
  const c = {
    CONFIG: { cacheWorker: false }, Diag: { event: (...args) => logged.push(args) },
    observedTrackId: () => observed, MusicRows: { playing: () => marked },
    scheduleReport: () => reports++, musicTrackEnded() {},
    audioUrlOf: id => bound.get(id) || ''
  };
  vm.createContext(c);
  vm.runInContext(section(src, '  var MEDIA_EVENTS', '  function track(') + '\n' +
    section(src, '  function confirmedPlayingTrack(', '  function report('), c);
  const media = { tagName: 'AUDIO', paused: false, currentSrc: 'blob:shared', pause() { this.paused = true; } };
  const event = type => c.onMediaEvent({ type, target: media });
  observed = '1_2';
  marked = '1_2';
  event('play');
  assert.equal(c.confirmedPlayingTrack(media), '', 'request is not playing');
  event('playing');
  assert.equal(c.confirmedPlayingTrack(media), '1_2', 'playing marker permits lookup with no URL');
  assert.equal(logged.length, 0, 'main player emits no worker event');
  marked = '';
  assert.equal(c.confirmedPlayingTrack(media), '', 'generic selection is insufficient');
  observed = '1_7';
  marked = '1_3';
  assert.equal(c.confirmedPlayingTrack(media), '1_3', 'new VK playback marker in same MSE resource');
  event('loadstart');
  assert.equal(c.confirmedPlayingTrack(media), '', 'loading alone cannot activate a marker');
  c.onMediaEvent({ type: 'playing', target: { ...media } });
  assert.equal(c.confirmedPlayingTrack(media), '', 'late old element cannot restart the current resource');
  event('playing');
  assert.equal(c.confirmedPlayingTrack(media), '1_3', 'same track after reload');
  media.currentSrc = 'https://cs1.vkuseraudio.ru/new.mp3';
  bound.set('1_3', 'https://cs1.vkuseraudio.ru/old.mp3');
  assert.equal(c.confirmedPlayingTrack(media), '', 'direct resource conflicts with bound source');
  marked = '';
  bound.set('1_7', media.currentSrc);
  assert.equal(c.confirmedPlayingTrack(media), '1_7', 'verified direct source resolves ordinary player state');
  media.seeking = true;
  assert.equal(c.confirmedPlayingTrack(media), '');
  media.seeking = false;
  c.pageAudioBlocked = 'native-transfer';
  event('play');
  assert.equal(media.paused, true, 'late Web start is paused while isolated');
  assert.equal(c.confirmedPlayingTrack(media), '');
  assert(reports > 0);
  passed++;
  console.log('PASS active signal and URL ownership are independent of selection and timer progress');
  c.CONFIG.cacheWorker = true;
  c.pageAudioBlocked = false;
  media.paused = false;
  event('pause');
  event('play');
  assert.equal(logged.length, 0, 'worker request alone is not a confirmed start');
  event('playing');
  event('playing');
  assert.deepEqual(logged, [['debug', 'кэш музыки: скрытый аудиоэлемент начал воспроизведение']]);
  assert.equal(media.paused, false);
  passed++;
  console.log('PASS worker diagnostics distinguish the start of audio from the play request');
}
console.log('PASS ' + passed + ' combined media hook checks');

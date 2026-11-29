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
  let observed = '', reports = 0, bound = '', expired = 0, serial = 0;
  const timers = new Map();
  const src = read('00_core.js');
  const c = { observedTrackId: () => observed, scheduleReport: () => reports++, musicTrackEnded() {},
    audioUrlOf: () => bound, CONFIG: {}, Diag: { debug() { expired++; } },
    setTimeout(fn) { const id = ++serial; timers.set(id, fn); return id; },
    clearTimeout(id) { timers.delete(id); }, currentMedia: () => c.current };
  vm.createContext(c);
  vm.runInContext(section(src, '  var MEDIA_EVENTS', '  function track(') + '\n' +
    section(src, '  function confirmedPlayingTrack(', '  function report('), c);
  const media = { tagName: 'AUDIO', paused: false, currentSrc: 'blob:a', currentTime: 0 };
  const event = type => c.onMediaEvent({ type, target: media });
  event('playing');
  observed = '1_2';
  media.currentTime = 0.25;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '', 'changing the row during playback cannot establish a start');
  event('playing');
  assert.equal(c.confirmedPlayingTrack(media), '', 'playing without observed progress does not qualify');
  media.currentTime = 0.5;
  event('timeupdate');
  media.currentTime = 0.625;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '1_2');
  const afterConfirmation = reports;
  observed = '1_3';
  event('timeupdate');
  assert.equal(reports, afterConfirmation, 'routine time updates do not schedule reports');
  assert.equal(c.confirmedPlayingTrack(media), '');
  event('playing');
  media.currentTime = 0.75;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '', 'same media source cannot change track after a resume');
  media.currentSrc = 'blob:b';
  event('loadstart');
  observed = '1_2';
  event('playing');
  media.currentTime = 1;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '', 'old row cannot confirm a new source');
  observed = '1_3';
  media.currentTime = 1.25;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '', 'late identity needs its own positive progress');
  media.currentTime = 1.5;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '1_3');
  const a = { id: '1_2', token: 'A1' };
  c.pagePlaySelection = a;
  c.armPagePlaybackChoice(a.id);
  media.currentSrc = 'https://cs1.vkuseraudio.ru/a.mp3';
  bound = media.currentSrc;
  observed = a.id;
  event('loadstart');
  event('playing');
  media.currentTime = 2;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), a.id, 'bound audio confirms a changed resource even with the same ID');
  assert.equal(c.confirmedPagePlaybackChoice(a.id, c.audioStart), a.token);
  event('loadstart');
  media.currentSrc += '?refresh=1';
  bound = media.currentSrc;
  event('playing');
  media.currentTime = 2.25;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), a.id, 'a bound reload confirms the same track again');
  c.pagePlaySelection = { id: '1_4', token: 'B2' };
  c.armPagePlaybackChoice('1_4');
  c.pagePlaySelection = { id: a.id, token: 'A3' };
  c.armPagePlaybackChoice(a.id);
  const stale = { ...media };
  c.onMediaEvent({ type: 'playing', target: stale });
  event('playing');
  media.currentTime = 2.5;
  event('timeupdate');
  assert.equal(c.confirmedPagePlaybackChoice(a.id, c.audioStart), '', 'an older element or ongoing play cannot confirm A3');

  // A same-element MSE transition can be checked if a media lifecycle boundary is present.
  bound = '';
  media.currentSrc = 'blob:shared';
  event('loadstart');
  observed = '1_2';
  event('playing');
  media.currentTime = 3;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '', 'new resource with stale same metadata is ambiguous');
  observed = '1_5';
  media.currentTime = 3.25;
  event('timeupdate');
  media.currentTime = 3.5;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '1_5');
  event('loadstart');
  observed = '';
  event('playing');
  observed = '1_6';
  media.currentTime = 4;
  event('timeupdate');
  event('seeking');
  media.currentTime = 50;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '', 'seek jump is not playback progress');
  event('seeked');
  media.currentTime = 50.25;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '1_6');
  event('loadstart');
  media.currentSrc = 'blob:reload';
  event('playing');
  for (const fn of [...timers.values()]) fn();
  assert.equal(expired, 1);
  media.currentTime = 51;
  event('timeupdate');
  assert.equal(c.confirmedPlayingTrack(media), '', 'an unbound reload with unchanged metadata ends as ambiguous');
  media.paused = true;
  assert.equal(c.confirmedPlayingTrack(media), '');
  const firstMedia = { tagName: 'AUDIO', paused: false, currentSrc: 'blob:first', currentTime: 0 };
  c.current = null;
  c.lastConfirmedAudio = null;
  const firstEvent = type => c.onMediaEvent({ type, target: firstMedia });
  observed = '1_1';
  firstEvent('playing');
  firstMedia.currentTime = 0.25;
  firstEvent('timeupdate');
  assert.equal(c.confirmedPlayingTrack(firstMedia), '', 'first advance must not lock in stale initial metadata');
  observed = '1_2';
  for (const t of [0.5, 0.75, 1]) {
    firstMedia.currentTime = t;
    firstEvent('timeupdate');
  }
  assert.equal(c.confirmedPlayingTrack(firstMedia), '1_2');
  passed++;
  console.log('PASS confirmed Web playback requires an observed audio start and progress for that track');
}
console.log(`PASS ${passed} combined media hook checks`);

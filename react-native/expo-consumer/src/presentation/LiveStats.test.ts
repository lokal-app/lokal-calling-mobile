import assert from 'node:assert/strict';
import test from 'node:test';
import type { CallQualityJson } from '@lokal-dev/react-native-calling';
import { EMPTY_LOG, LiveCallLog, bytesText, liveFacts, liveProviderNumbers, theirTalkText, type LiveMoment } from './LiveCallLog.ts';
import { LiveStatsHistory, Rate, agoText, gradeText, millisShort, pointAt, rounded, troubleText } from './LiveStats.ts';

const quality = (over: Partial<CallQualityJson> = {}): CallQualityJson => ({
  local_talk_millis: 0, remote_talk_millis: 0, remote_audio_received: true, uplink_loss_percent: { average: 1, worst: 12, latest: 2 },
  downlink_loss_percent: { average: 0, worst: 3, latest: 1 }, round_trip_millis: { average: 40, worst: 90, latest: 45 }, send_kbps: 20, receive_kbps: 18,
  bytes_sent: 1000, bytes_received: 1000, worst_network_quality: 'GOOD', network_quality: 'EXCELLENT', local_speaking: true, remote_speaking: false, notes: [], ...over,
});
const moment = (over: Partial<LiveMoment> = {}): LiveMoment => ({ phase: 'OUTGOING', peer: 'NONE', muted: false, held: false, route: 'EARPIECE', ...over });

test('the history turns byte counts into a bitrate and keeps a point per reading', () => {
  const history = new LiveStatsHistory();
  history.add(quality(), 0);
  const points = history.add(quality({ bytes_sent: 6000, bytes_received: 3500 }), 2000);
  assert.equal(points.length, 2);
  assert.equal(points[1].kbpsUp, 20);
  assert.equal(points[1].kbpsDown, 10);
  assert.equal(points[1].delayMillis, 45);
  assert.equal(points[1].localSpeaking, true);
  assert.equal(history.add(null, 3000).length, 0);
});

test('bytes that stop arriving read as no sound, but not on hold', () => {
  const history = new LiveStatsHistory();
  history.add(quality(), 0);
  history.add(quality({ bytes_received: 3000 }), 2000);
  const silent = history.add(quality({ bytes_received: 3000 }), 6000);
  assert.equal(silent[2].kbpsDown, 0);
  assert.equal(silent[2].noSoundArriving, true);
  // The provider's last loss is stale then.
  assert.equal(silent[2].lossReceiving, null);
  const held = history.add(quality({ bytes_received: 3000 }), 8000, { held: true });
  assert.equal(held[3].noSoundArriving, false);
});

test('a stall is not taken for the provider\'s pace', () => {
  const rate = new Rate();
  rate.at(0, 0); rate.at(2_000, 2_000);
  // Nothing for 20 s, then bytes again: the pace is still 2 s.
  assert.equal(rate.at(2_000, 6_000), 0);
  rate.at(4_000, 22_000);
  // So the next stall shows after 3 s, not after 30.
  assert.equal(rate.at(4_000, 25_500), 0);
});

test('the other person\'s hold is told when it begins and when it ends', () => {
  const log = new LiveCallLog();
  log.add(moment({ phase: 'IN_CALL' }), 0);
  log.add(moment({ phase: 'IN_CALL', peer: 'ON_HOLD' }), 1_000);
  const told = log.add(moment({ phase: 'IN_CALL' }), 4_000);
  assert.deepEqual(told.entries.slice(-2).map((entry) => entry.text), ['They put the call on hold', 'They took the call off hold']);
});

test('a point is found by how far along the window it is', () => {
  const history = new LiveStatsHistory();
  let points = history.add(quality(), 0);
  for (const at of [20_000, 40_000, 60_000]) points = history.add(quality(), at);
  assert.equal(pointAt(points, 1, 60_000)?.atMillis, 60_000);
  assert.equal(pointAt(points, 0, 60_000)?.atMillis, 0);
  assert.equal(pointAt(points, 0.3, 60_000)?.atMillis, 20_000);
  assert.equal(pointAt([], 0.5, 60_000), null);
  assert.equal(agoText(points, points[3]), 'now');
  assert.equal(agoText(points, points[2]), '20 s ago');
});

test('the words for trouble, grades and numbers', () => {
  assert.equal(troubleText('RECONNECTING', 'NONE'), 'Reconnecting');
  assert.equal(troubleText('RECONNECTING', 'RECONNECTING'), 'They are reconnecting');
  assert.equal(troubleText('IN_CALL', 'NONE'), null);
  assert.equal(gradeText(null), 'Measuring');
  assert.equal(gradeText('POOR'), 'Poor');
  assert.equal(rounded(7), '7');
  assert.equal(rounded(1.46), '1.5');
  assert.equal(millisShort(471), '471 ms');
  assert.equal(millisShort(13_240), '13.2 s');
  assert.equal(bytesText(512), '512 B');
  assert.equal(bytesText(14_200), '14.2 KB');
});

test('the call log tells a call from its state changes', () => {
  const log = new LiveCallLog();
  log.add(moment(), 100);
  log.add(moment({ peer: 'RINGING' }), 500);
  log.add(moment({ phase: 'CONNECTING' }), 2100);
  log.add(moment({ phase: 'IN_CALL' }), 3100);
  log.add(moment({ phase: 'IN_CALL', muted: true }), 5000);
  log.add(moment({ phase: 'RECONNECTING', muted: true }), 9000);
  const now = log.add(moment({ phase: 'IN_CALL', muted: true, route: 'SPEAKER' }), 12_000);
  assert.deepEqual(now.entries.map((entry) => entry.text),
    ['Call started', 'Their phone rings', 'Connecting', 'Connected', 'Muted', 'Reconnecting', 'Connection is back after 3.0 s', 'Sound moved to speaker']);
  assert.equal(now.timeToRingMillis, 400);
  assert.equal(now.timeToConnectMillis, 3000);
  assert.equal(now.reconnects, 1);
  assert.equal(now.reconnectMillis, 3000);
  assert.equal(now.mutes, 1);
  assert.equal(now.entries[5].bad, true);
  assert.deepEqual(log.reset(), EMPTY_LOG);
  assert.equal(log.add(moment({ phase: 'INCOMING' }), 0).entries[0].text, 'Call came in');
});

test('a reconnect still going on counts up with each reading, and adds no line', () => {
  const log = new LiveCallLog();
  log.add(moment({ phase: 'IN_CALL' }), 0);
  const began = log.add(moment({ phase: 'RECONNECTING' }), 1000);
  assert.equal(began.reconnectMillis, 0);
  const later = log.add(moment({ phase: 'RECONNECTING' }), 11_000);
  assert.equal(later.reconnectMillis, 10_000);
  assert.equal(later.reconnects, 1);
  assert.equal(later.entries.length, began.entries.length);
  assert.equal(log.add(moment({ phase: 'IN_CALL' }), 12_000).reconnectMillis, 11_000);
});

test('the facts so far mark what is worth a look', () => {
  const log = new LiveCallLog();
  log.add(moment(), 0);
  log.add(moment({ phase: 'IN_CALL' }), 1500);
  const facts = liveFacts(log.add(moment({ phase: 'RECONNECTING' }), 4000), quality());
  const by = Object.fromEntries(facts.map((fact) => [fact.label, fact]));
  assert.equal(by['Time to connect'].value, '1.5 s');
  assert.equal(by['Reconnects'].bad, true);
  assert.equal(by['Sending loss'].value, '1% · worst 12%');
  assert.equal(by['Sending loss'].bad, true);
  assert.equal(by['Receiving loss'].bad, false);
  assert.equal(by['Average bitrate'].value, '20 up · 18 down, kbps');
  assert.equal(by['Time to ring'], undefined);
  assert.equal(liveFacts(EMPTY_LOG, null).length, 2);
});

test('the provider\'s own numbers come with their meaning, and talk time says how far to trust it', () => {
  const numbers = liveProviderNumbers({ mos_average: 4.123456, network_type: 'wifi', made_up_key: 1 });
  assert.equal(numbers[0].value, '4.12');
  assert.match(numbers[0].meaning ?? '', /score/);
  assert.equal(numbers[2].meaning, null);
  assert.deepEqual(liveProviderNumbers(null), []);
  assert.equal(theirTalkText(4200, ['REMOTE_TALK_BY_VOLUME']), 'About 4.2 s, by volume');
  assert.equal(theirTalkText(4200, ['SPEECH_BY_SERVER']), '4.2 s, as the server heard it');
});

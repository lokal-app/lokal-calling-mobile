import assert from 'node:assert/strict';
import test from 'node:test';
import type { CallQualityJson, CallSummaryJson } from '@lokal-dev/react-native-calling';
import { networkRows, providerKeys, sections, shortNumbers, summaryHead, talkRows, timelineSteps } from './SummaryGuide.ts';
import { openAtFirst, summaryLines } from './SummaryTree.ts';

const quality: CallQualityJson = {
  local_talk_millis: 4200, remote_talk_millis: 3000, remote_audio_received: true,
  uplink_loss_percent: { average: 1.5, worst: 12, latest: 2 }, downlink_loss_percent: null, round_trip_millis: { average: 40, worst: 90, latest: 45.4 },
  send_kbps: 24.5, receive_kbps: 20, bytes_sent: 1000, bytes_received: 900, worst_network_quality: 'POOR', network_quality: 'GOOD',
  local_speaking: true, remote_speaking: false, notes: ['REMOTE_TALK_BY_VOLUME'],
};
const sample = (at_millis: number, up?: number, down?: number) => ({ at_millis, network_quality: 'GOOD' as const, round_trip_millis: 40,
  uplink_loss_percent: up, downlink_loss_percent: down, send_kbps: 20, receive_kbps: 20 });
const summary: CallSummaryJson = {
  schema_version: 1, sdk_version: '1.0.0', platform: 'android', call_id: 'call-1', provider: 'stream', user_id: 'user-1', direction: 'OUTGOING', connected: true, duration_seconds: 20,
  time_to_ring_millis: 300, time_to_connect_millis: 1000, ring_millis: 700, end_reason: 'LOCAL_HANGUP', ended_in: 'IN_CALL', error: null,
  reconnect_count: 1, reconnect_millis: 1500, longest_reconnect_millis: 1500, mute_count: 0, muted_millis: 0, hold_count: 0, held_millis: 0,
  audio_route: 'SPEAKER', audio_route_changes: 1, from_push: false, started_at_epoch_millis: 1, ended_at_epoch_millis: 2,
  quality, provider_stats: { sfu: 'sfu-1', mos_average: 4.123456 },
  timeline: { events: [{ at_millis: 300, type: 'RINGING' }, { at_millis: 1000, type: 'CONNECTED' },
    { at_millis: 6000, type: 'RECONNECTING' }, { at_millis: 7500, type: 'RECONNECTED' },
    { at_millis: 9000, type: 'HIGH_LOSS', data: { percent: 14, direction: 'DOWNLINK' } }, { at_millis: 12_000, type: 'AUDIO_ROUTE_CHANGED', data: { audio_route: 'SPEAKER' } }],
    samples: [sample(5000, 1, 0), sample(10_000, 14, 2), sample(15_000, 0, 1)], sample_interval_millis: 5000, samples_included: true },
};
const failed: CallSummaryJson = { ...summary, connected: false, time_to_connect_millis: null, end_reason: null,
  error: { code: 'CONNECTION_LOST', message: 'lost', provider_code: null } };

test('the bar says how the call went, and the page takes the reason apart', () => {
  const head = summaryHead(summary, 'Stream');
  assert.deepEqual([head.outcome, head.title, head.subtitle, head.about, head.reason],
    ['ENDED', 'Call ended · 20 s', 'Stream · Outgoing · LOCAL_HANGUP', 'Stream · Outgoing', 'LOCAL_HANGUP']);
  assert.equal(summaryHead(failed, 'Stream').title, 'Call failed');
  assert.equal(summaryHead(failed, 'Stream').reason, 'CONNECTION_LOST');
  assert.equal(summaryHead({ ...summary, time_to_connect_millis: null }, 'Stream').title, 'Call not connected');
});

test('the sections follow the call, and a push row shows only for a call that came in', () => {
  const all = sections(summary, 'Stream');
  assert.deepEqual(all.map((section) => section.title), ['The call', 'Setup', 'Talk', 'Network', 'Interruptions']);
  assert.deepEqual(all[1].rows.map((row) => row.label), ['Time to ring', 'Rang for', 'Time to connect']);
  assert.equal(sections({ ...summary, direction: 'INCOMING' }, 'Stream')[1].rows[3].label, 'Woken by push');
  const reconnects = all[4].rows[0];
  assert.deepEqual([reconnects.value, reconnects.tone, reconnects.field], ['1 · 1.5 s in all', 'FAIR', 'reconnect_count, reconnect_millis']);
  assert.equal(all[4].rows[4].value, 'Speaker · 1 change');
  assert.equal(sections(failed, 'Stream')[0].rows[3].tone, 'BAD');
  const user = all[0].rows[1];
  assert.deepEqual([user.label, user.value, user.field], ['User', 'user-1', 'user_id']);
  assert.equal(sections({ ...summary, user_id: null }, 'Stream')[0].rows[1].value, 'None');
});

test('a guess is marked, and what was not measured says so', () => {
  const talk = talkRows(quality);
  assert.deepEqual([talk[1].value, talk[1].trust], ['About 3.0 s, by volume', 'ESTIMATE']);
  assert.equal(talkRows(null)[0].trust, 'NOT_MEASURED');
  const network = networkRows({ ...quality, downlink_loss_percent: { average: 4, worst: 5, latest: 1 }, notes: ['RECEIVE_LOSS_INCLUDES_SENDER', 'BYTES_UP_TO_LAST_REPORT'] });
  assert.deepEqual([network[0].value, network[0].tone], ['1.5% · worst 12%', 'GOOD']);
  assert.deepEqual([network[1].trust, network[1].caution, network[1].tone], ['ESTIMATE', 'With their network', 'FAIR']);
  assert.equal(network[2].value, '40 ms · worst 90 ms');
  assert.equal(network[3].tone, 'BAD');
  assert.equal(network[4].value, '24.5 kbps up · 20 down');
  assert.deepEqual([network[5].trust, network[5].caution], ['ESTIMATE', 'Stops early']);
  assert.equal(networkRows(quality)[1].value, 'Not measured');
});

test('the timeline has the events, where loss began and cleared, and the end', () => {
  const steps = timelineSteps(summary);
  assert.deepEqual(steps.map((step) => step.title),
    ['Call started', 'Ringing', 'Connected', 'Reconnecting', 'Reconnected', 'High loss', 'Loss began', 'Sound moved', 'Loss cleared', 'Ended']);
  assert.equal(steps[1].detail, 'rang for 700 ms');
  assert.deepEqual([steps[3].detail, steps[3].kind, steps[3].stretch], ['for 1.5 s', 'BAD', 'BAD']);
  assert.equal(steps[4].stretch, null);
  // High loss never cleared. It has its dot, and doesn't colour the line as a mute or a hold does.
  assert.equal(steps[5].stretch, null);
  assert.equal(steps[5].detail, '14% receiving · until the call ended');
  assert.deepEqual([steps[6].detail, steps[6].kind, steps[6].loss], ['14% sending, the worst moment', 'BAD', 'BAD']);
  assert.equal(steps[7].detail, 'to speaker');
  assert.equal(steps[2].loss, 'GOOD');
  assert.deepEqual([steps[9].at, steps[9].detail], ['21 s', 'local hangup']);
  assert.equal(timelineSteps(failed).at(-1)?.kind, 'BAD');
});

test('the provider\'s keys come with their meaning and its numbers are cut short', () => {
  assert.equal(providerKeys(summary.provider_stats)[0][0], 'sfu');
  assert.deepEqual(providerKeys({ made_up: 1 }), [['made_up', null]]);
  assert.deepEqual(shortNumbers({ a: 1.23456, b: [2, 0.005], c: 'x' }), { a: 1.23, b: [2, 0.01], c: 'x' });
});

test('the Fields view puts the main fields first and a measure on one line', () => {
  const closed = summaryLines(summary, true, new Set());
  assert.deepEqual(closed.map((line) => line.key), ['call_id', 'provider', 'direction', 'duration_seconds', 'time_to_connect_millis', 'reconnect_count', 'error',
    '20 more fields', 'quality', 'provider_stats', 'timeline']);
  assert.deepEqual([closed[5].tone, closed[6].value, closed[6].absent], ['FAIR', 'none', true]);
  assert.equal(closed.at(-1)?.hint, '6 events · 1 unusual · 3 samples');
  assert.equal(closed.at(-2)?.hint, '2 keys');
  const open = summaryLines(summary, true, new Set([...openAtFirst, 'provider_stats']));
  const by = Object.fromEntries(open.map((line) => [line.path, line]));
  assert.deepEqual([by['quality/uplink_loss_percent'].value, by['quality/uplink_loss_percent'].tone], ['avg 1.5 · worst 12 · latest 2', 'BAD']);
  assert.equal(by['quality/downlink_loss_percent'].value, 'not measured');
  assert.equal(by['provider_stats/mos_average'].value, '4.12');
  assert.equal(by['quality/notes'].hint, '1 item');
});

test('the JSON view keeps the keys and values as they are sent', () => {
  const lines = summaryLines(summary, false, new Set(['timeline', 'timeline/events', 'timeline/events/[4]', 'timeline/events/[4]/data']));
  const by = Object.fromEntries(lines.map((line) => [line.path, line]));
  assert.equal(lines[0].key, '"schema_version"');
  assert.equal(by['call_id'].value, '"call-1"');
  assert.equal(by['quality'].value, '{ … }');
  assert.equal(by['error'].value, 'null');
  assert.deepEqual([by['timeline/events'].array, by['timeline/events'].value], [true, null]);
  assert.deepEqual([by['timeline/events/[4]'].hint, by['timeline/events/[4]'].tone], ['HIGH_LOSS · 9.0 s', 'BAD']);
  assert.equal(by['timeline/events/[4]/data/percent'].value, '14');
  assert.deepEqual([by['timeline/events/end'].key, by['timeline/end'].key], [']', '}']);
});

test('the other phone\'s hold has its own words and its length', () => {
  const events = [{ at_millis: 1000, type: 'CONNECTED' as const }, { at_millis: 4000, type: 'PEER_HELD' as const }, { at_millis: 18_000, type: 'PEER_RESUMED' as const }];
  const steps = timelineSteps({ ...summary, timeline: { ...summary.timeline, samples: [], events } });
  const held = steps.find((step) => step.title === 'They put the call on hold');
  assert.equal(held?.detail, 'for 14.0 s');
  assert.equal(steps.find((step) => step.title === 'They resumed the call')?.kind, 'CARE');
  // Amber on the line says muted or on hold here, so the other phone's hold has its two dots only.
  assert.equal(held?.stretch, null);
});

test('the end never reads earlier than the mark before it', () => {
  const event = (at_millis: number, type: 'CONNECTED' | 'AUDIO_ROUTE_CHANGED') => (type === 'CONNECTED' ? { at_millis, type } : { at_millis, type, data: { audio_route: 'SPEAKER' as const } });
  const timeline = (last: number) => ({ ...summary.timeline, samples: [], events: [event(500, 'CONNECTED'), event(last, 'AUDIO_ROUTE_CHANGED')] });
  // Connected at 0.5 s for 20 s: the end is at 20.5 s. An event at 20.3 s is before it, though "20 s" would read earlier.
  const inLastPart = timelineSteps({ ...summary, timeline: timeline(20_300) });
  assert.deepEqual(inLastPart.slice(-2).map((step) => step.at), ['20.3 s', '20.5 s']);
  // With no mark in the last part of a second, the end stays to the second.
  assert.equal(timelineSteps({ ...summary, timeline: timeline(19_900) }).at(-1)?.at, '20 s');
  // A mark after the end by the call's length moves the end to it.
  assert.equal(timelineSteps({ ...summary, timeline: timeline(20_700) }).at(-1)?.at, '20.7 s');
  // The heading keeps the whole seconds.
  assert.equal(summaryHead({ ...summary, timeline: timeline(20_300) }, 'Stream').title, 'Call ended · 20 s');
});

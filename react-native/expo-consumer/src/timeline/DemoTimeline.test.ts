import assert from 'node:assert/strict';
import test from 'node:test';
import { DemoTimeline, keepsEntry, TIMELINE_LIMIT, timelineText, utcTime } from './DemoTimeline.ts';

test('filters keep token/backend failures in their category and in Errors', () => {
  const timeline = new DemoTimeline();
  timeline.record('token', 'media token', { request: { data: { call_id: 'call-1' } }, error: 'token refused' }, 'call-1', { tone: 'bad' });
  timeline.record('backend', '/demo/users', { input: { user: '1001' }, error: 'refused' }, undefined, { tone: 'bad' });
  const [token, backend] = timeline.getSnapshot();
  assert.equal(keepsEntry('Tokens', token), true);
  assert.equal(keepsEntry('Errors', token), true);
  assert.equal(keepsEntry('This call', token, 'call-1'), true);
  assert.equal(keepsEntry('This call', token), false);
  assert.equal(keepsEntry('Backend', backend), true);
  assert.equal(keepsEntry('Logs', backend), false);
});

test('timeline exports raw payloads oldest first with UTC milliseconds and call IDs', () => {
  const timeline = new DemoTimeline();
  timeline.record('event', 'incoming_call', { nested: { value: 'unchanged' } }, 'call-1');
  timeline.record('log', 'debug', 'full log text');
  const entries = timeline.getSnapshot();
  const text = timelineText(entries);
  assert.match(text, /UTC event incoming_call/);
  assert.match(text, /\[call call-1\]/);
  assert.match(text, /"nested": \{/);
  assert.ok(text.indexOf('incoming_call') < text.indexOf('debug'));
  assert.equal(utcTime(Date.parse('2026-10-22T12:34:56.789Z')), '12:34:56.789');
});

test('retention bounds raw logs and preserves unique IDs after Clear', () => {
  const timeline = new DemoTimeline();
  for (let i = 0; i <= TIMELINE_LIMIT; i++) timeline.record('log', 'debug', String(i));
  assert.equal(timeline.getSnapshot().length, TIMELINE_LIMIT);
  assert.equal(timeline.getSnapshot()[0].data, '1');
  const last = timeline.getSnapshot().at(-1)!.id;
  timeline.clear();
  timeline.record('state', 'connection', {});
  assert.ok(timeline.getSnapshot()[0].id > last);
});

test('recorded payloads remain snapshots when their source object changes', () => {
  const timeline = new DemoTimeline();
  const source = { state: { phase: 'OUTGOING' } };
  timeline.record('state', 'call', source);
  source.state.phase = 'IN_CALL';
  assert.deepEqual(timeline.getSnapshot()[0].data, { state: { phase: 'OUTGOING' } });
});

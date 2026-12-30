import assert from 'node:assert/strict';
import test from 'node:test';
import { DemoTimeline, isNonFatal, isVendorTag, keepsEntry, logTitle, mergedEntries, nonFatalsLabel, nonFatalTitle, taggedMessage, TIMELINE_LIMIT, timelineText, utcTime, VENDOR_LIMIT } from './DemoTimeline.ts';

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

test("Stream's own lines are kept apart, and merge back in the order they came", () => {
  const timeline = new DemoTimeline();
  timeline.record('log', 'info', 'first');
  timeline.record('log', 'debug', taggedMessage('Stream/Call', 'vendor line'), undefined, { vendor: isVendorTag('Stream/Call') });
  timeline.record('log', 'info', taggedMessage('LokalCalling', 'last'), undefined, { vendor: isVendorTag('LokalCalling') });
  assert.deepEqual(timeline.getSnapshot().map((entry) => entry.summary), ['first', '<LokalCalling> last']);
  assert.deepEqual(timeline.getVendorSnapshot().map((entry) => entry.summary), ['<Stream/Call> vendor line']);
  assert.equal(timeline.getVendorSnapshot()[0].vendor, true);
  assert.deepEqual(mergedEntries(timeline.getSnapshot(), timeline.getVendorSnapshot()).map((entry) => entry.id), [1, 2, 3]);
  assert.equal(isVendorTag('Stream'), true);
  assert.equal(isVendorTag('StreamLike'), false);
  assert.equal(isVendorTag(null), false);
  assert.equal(taggedMessage(null, 'plain'), 'plain');
});

test("Stream's own lines have their own limit, never push the SDK's out, and go on Clear", () => {
  const timeline = new DemoTimeline();
  timeline.record('event', 'incoming_call', {});
  for (let i = 0; i <= VENDOR_LIMIT; i++) timeline.record('log', 'debug', String(i), undefined, { vendor: true });
  assert.equal(timeline.getSnapshot().length, 1);
  assert.equal(timeline.getVendorSnapshot().length, VENDOR_LIMIT);
  assert.equal(timeline.getVendorSnapshot()[0].data, '1');
  timeline.clear();
  assert.equal(timeline.getVendorSnapshot().length, 0);
});

test('a non-fatal is titled with its event, counted and kept by its own filter', () => {
  const timeline = new DemoTimeline();
  timeline.record('log', logTitle('e'), { stack: 'made-up trace' }, undefined, { summary: 'it failed', tone: 'bad' });
  timeline.record('log', nonFatalTitle('made_up_event'), { extras: { event: 'made_up_event' } }, undefined, { summary: 'worth a report', tone: 'bad' });
  timeline.record('log', nonFatalTitle(), {}, undefined, { summary: 'no event', tone: 'bad' });
  const entries = timeline.getSnapshot();
  assert.deepEqual(entries.map((entry) => entry.title), ['error', 'non_fatal · made_up_event', 'non_fatal']);
  assert.deepEqual(entries.map(isNonFatal), [false, true, true]);
  assert.deepEqual(entries.map((entry) => keepsEntry('Non-fatals', entry)), [false, true, true]);
  assert.deepEqual(entries.map((entry) => keepsEntry('Errors', entry)), [true, true, true]);
  assert.deepEqual([nonFatalsLabel(1), nonFatalsLabel(2)], ['1 non-fatal', '2 non-fatals']);
});

test("log entries are titled with the level's word, and a plain line has no data", () => {
  assert.deepEqual((['d', 'i', 'w', 'e', 'nonFatal'] as const).map(logTitle), ['debug', 'info', 'warning', 'error', 'non_fatal']);
  const timeline = new DemoTimeline();
  timeline.record('log', logTitle('d'), undefined, undefined, { summary: '<LokalCalling> plain line' });
  timeline.record('log', logTitle('e'), { stack: 'made-up trace' }, undefined, { summary: 'it failed', tone: 'bad' });
  const [plain, failed] = timeline.getSnapshot();
  assert.deepEqual([plain.title, plain.summary, plain.data], ['debug', '<LokalCalling> plain line', undefined]);
  assert.deepEqual([failed.title, failed.data], ['error', { stack: 'made-up trace' }]);
});

import assert from 'node:assert/strict';
import test from 'node:test';
import type { CallSummaryJson } from '@lokal-dev/react-native-calling';
import { SummaryStore } from './SummaryStore.ts';

/** The start time is set far ahead, as after the phone's clock went back: the rule doesn't read it. */
const summaryOf = (callId: string) => ({ call_id: callId, started_at_epoch_millis: 9_999_999_999_999 }) as CallSummaryJson;

test('a summary that comes late for a call seen before the last connect or disconnect stays off the bar', () => {
  const store = new SummaryStore();
  store.saw('first');
  store.show(summaryOf('first'));
  assert.equal(store.getSnapshot()?.call_id, 'first');
  // A disconnect clears the bar. The call it ended was seen before it, and sends its summary after.
  store.saw('ended-by-the-disconnect');
  store.newSession();
  assert.equal(store.getSnapshot(), null);
  store.show(summaryOf('ended-by-the-disconnect'));
  assert.equal(store.getSnapshot(), null);
  // A late event of that call changes nothing, at the next connect either.
  store.saw('ended-by-the-disconnect');
  store.newSession();
  store.show(summaryOf('ended-by-the-disconnect'));
  assert.equal(store.getSnapshot(), null);
  // The next session's call shows as before.
  store.saw('next');
  store.show(summaryOf('next'));
  assert.equal(store.getSnapshot()?.call_id, 'next');
});

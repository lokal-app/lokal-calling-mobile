import assert from 'node:assert/strict';
import test from 'node:test';
import type { CallSummaryJson } from '@lokal-dev/react-native-calling';
import { answerUpload, samplesText, UploadTries } from './SummaryUploads.ts';

const summaryOf = (call_id: string, user_id: string | null) => ({ call_id, user_id }) as CallSummaryJson;

test("each reply is the SDK's answer, and throw fails", () => {
  assert.equal(answerUpload('sent'), 'sent');
  assert.equal(answerUpload('try_later'), 'try_later');
  assert.equal(answerUpload('give_up'), 'give_up');
  assert.throws(() => answerUpload('throw'));
});

test('a try names the call and the user of its summary, newest first, and eight are kept', () => {
  const tries = new UploadTries();
  let told = 0;
  tries.subscribe(() => { told += 1; });
  assert.deepEqual(tries.add(summaryOf('call-1', '1001'), 'sent'), { callId: 'call-1', userId: '1001', reply: 'sent', samples: 'samples unknown' });
  tries.add(summaryOf('call-2', null), 'try_later');
  assert.deepEqual(tries.getSnapshot().map((it) => it.callId), ['call-2', 'call-1']);
  assert.equal(told, 2);
  for (let index = 3; index <= 12; index += 1) tries.add(summaryOf(`call-${index}`, '1001'), 'sent');
  assert.equal(tries.getSnapshot().length, 8);
  assert.equal(tries.getSnapshot()[0]?.callId, 'call-12');
});

test('a try says whether its summary carried the samples', () => {
  const timeline = (samples: unknown[], samples_included: boolean) => ({ timeline: { events: [], samples, sample_interval_millis: 5000, samples_included } }) as unknown as CallSummaryJson;
  assert.equal(samplesText(timeline([{}, {}], true)), '2 samples');
  assert.equal(samplesText(timeline([{}], true)), '1 sample');
  assert.equal(samplesText(timeline([], false)), 'samples left out');
});

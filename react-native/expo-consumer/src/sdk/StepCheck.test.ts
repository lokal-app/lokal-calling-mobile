import assert from 'node:assert/strict';
import test from 'node:test';

import type { CallStep } from '@lokal-dev/react-native-calling';

import { answerStep } from './StepCheck.ts';

const accept = { kind: 'ACCEPT', call: { callId: 'c-1' }, reason: null, error: null } as unknown as CallStep;
const notConnected = { ...accept, kind: 'NOT_CONNECTED', reason: 'DECLINED' } as CallStep;

test('an accept is answered as the switches say, after the chosen delay', async () => {
  const waits: number[] = [];
  const wait = async (millis: number) => { waits.push(millis); };
  assert.equal(await answerStep(accept, { stepReply: 'go', stepDelaySeconds: 3 }, wait), 'go');
  assert.equal(await answerStep(accept, { stepReply: 'stop', stepDelaySeconds: 0 }, wait), 'stop');
  await assert.rejects(answerStep(accept, { stepReply: 'throw', stepDelaySeconds: 8 }, wait), /test switch/);
  assert.deepEqual(waits, [3000, 8000]);
});

test('never answers no accept, and NOT_CONNECTED is answered go at once', async () => {
  const never = answerStep(accept, { stepReply: 'never', stepDelaySeconds: 0 }, async () => {});
  const settled = await Promise.race([never.then(() => true, () => true), new Promise((resolve) => setTimeout(() => resolve(false), 20))]);
  assert.equal(settled, false);
  let waited = false;
  assert.equal(await answerStep(notConnected, { stepReply: 'stop', stepDelaySeconds: 15 }, async () => { waited = true; }), 'go');
  assert.equal(waited, false);
});

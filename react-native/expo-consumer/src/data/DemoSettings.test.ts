import assert from 'node:assert/strict';
import test from 'node:test';
import { defaultSettings, lifetimeText } from './DemoSettings.ts';

test('a lifetime reads in hours when it is whole hours, and in minutes otherwise', () => {
  assert.deepEqual([3600, 7200, 300, 60, 5400].map(lifetimeText), ['1 hour', '2 hours', '5 min', '1 min', '90 min']);
});

test('a new setup starts on the demo channel', () => {
  assert.equal(defaultSettings('1001').channel, 'rn-audio-demo');
});

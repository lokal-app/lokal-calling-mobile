import assert from 'node:assert/strict';
import test from 'node:test';
import { audioToggle } from './CallPresentation.ts';

const earpiece = { route: 'EARPIECE' as const, name: null };
const speaker = { route: 'SPEAKER' as const, name: null };
const headset = { route: 'WIRED_HEADSET' as const, name: null };

test('a phone with its earpiece and speaker gets a speaker switch', () => {
  assert.deepEqual(audioToggle([earpiece, speaker], 'EARPIECE'), { pair: true, on: false, label: 'Speaker off' });
  assert.deepEqual(audioToggle([earpiece, speaker], 'SPEAKER'), { pair: true, on: true, label: 'Speaker on' });
});

test('a speaker and a headset are not that pair: the button names the device that plays', () => {
  assert.deepEqual(audioToggle([speaker, headset], 'WIRED_HEADSET'), { pair: false, on: true, label: 'Audio: Wired headset ▾' });
  assert.deepEqual(audioToggle([speaker, { ...headset, name: 'Made-up Buds' }], 'WIRED_HEADSET').label, 'Audio: Made-up Buds ▾');
  assert.deepEqual(audioToggle([speaker, headset], 'SPEAKER'), { pair: false, on: true, label: 'Audio: Speaker ▾' });
});

test('three devices open the list, and one or none has no choice', () => {
  assert.deepEqual(audioToggle([earpiece, speaker, headset], 'EARPIECE'), { pair: false, on: false, label: 'Audio: Phone ▾' });
  assert.deepEqual(audioToggle([speaker], 'SPEAKER'), { pair: false, on: false, label: 'Speaker' });
  assert.deepEqual(audioToggle([], 'EARPIECE'), { pair: false, on: false, label: 'Sound' });
});

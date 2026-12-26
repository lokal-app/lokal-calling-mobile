import assert from 'node:assert/strict';
import test from 'node:test';
import { DemoTimeline } from '../timeline/DemoTimeline.ts';
import { GameSoundController, type GameSoundPlayer } from './GameSoundController.ts';

function setup(failure: string | null = null) {
  const calls: string[] = [];
  let listener: (report: { message: string; good: boolean }) => void = () => {};
  const player: GameSoundPlayer = {
    start: async () => { calls.push('start'); return failure; },
    stop: async () => { calls.push('stop'); },
    addListener: (_event, each) => { listener = each; return { remove() {} }; },
  };
  const timeline = new DemoTimeline();
  return { calls, timeline, sound: new GameSoundController(timeline, () => player), report: (message: string, good: boolean) => listener({ message, good }) };
}

test('the sound starts and stops once, and the timeline says so', async () => {
  const value = setup();
  await value.sound.set(true);
  await value.sound.set(true);
  assert.equal(value.sound.getSnapshot(), true);
  await value.sound.set(false);
  assert.deepEqual(value.calls, ['start', 'stop']);
  assert.deepEqual(value.timeline.getSnapshot().map((entry) => entry.title), ['game sound = true', 'game sound = false']);
});

test('a sound that cannot play goes back to off, with why', async () => {
  const value = setup("Can't play: no output");
  await value.sound.set(true);
  assert.equal(value.sound.getSnapshot(), false);
  const last = value.timeline.getSnapshot().at(-1);
  assert.deepEqual([last?.title, last?.summary, last?.tone], ['game sound', "Can't play: no output", 'bad']);
});

test('a restart is reported and keeps playing; a failed restart turns it off', async () => {
  const value = setup();
  await value.sound.set(true);
  value.report('The audio changed under it: started again', true);
  assert.equal(value.sound.getSnapshot(), true);
  value.report("The audio changed under it, and it can't start again: busy", false);
  assert.equal(value.sound.getSnapshot(), false);
  assert.equal(value.calls.at(-1), 'stop');
});

test('a build without the native module says so and stays off', async () => {
  const timeline = new DemoTimeline();
  const sound = new GameSoundController(timeline, () => { throw new Error('Cannot find native module GameSound'); });
  await sound.set(true);
  assert.equal(sound.getSnapshot(), false);
  assert.match(timeline.getSnapshot()[1].summary, /Cannot find native module/);
});

test('an earlier start that fails late leaves a later playback alone', async () => {
  const calls: string[] = [];
  const answers: ((failure: string | null) => void)[] = [];
  const player: GameSoundPlayer = {
    start: () => { calls.push('start'); return new Promise((resolve) => { answers.push(resolve); }); },
    stop: async () => { calls.push('stop'); },
    addListener: () => ({ remove() {} }),
  };
  const timeline = new DemoTimeline();
  const sound = new GameSoundController(timeline, () => player);
  const first = sound.set(true);
  await sound.set(false);
  const second = sound.set(true);
  // The first start fails only now. The second one plays.
  answers[0]("Can't play: busy");
  await first;
  assert.equal(sound.getSnapshot(), true);
  assert.deepEqual(calls, ['start', 'stop', 'start']);
  assert.match(timeline.getSnapshot().at(-1)?.summary ?? '', /busy/);
  // The latest start's own failure still turns the switch off.
  answers[1]("Can't play: no output");
  await second;
  assert.equal(sound.getSnapshot(), false);
  assert.equal(calls.at(-1), 'stop');
});

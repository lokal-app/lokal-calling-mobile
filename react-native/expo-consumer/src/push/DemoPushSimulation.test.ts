import assert from 'node:assert/strict';
import test from 'node:test';
import { defaultSettings } from '../data/DemoSettings.ts';
import { DemoTimeline } from '../timeline/DemoTimeline.ts';
import { DemoPushSimulation, type SimulatedPush } from './DemoPushSimulation.ts';

test('local pushes preserve edited peer, channel and metadata and obey caller controls', () => {
  const sent: SimulatedPush[] = [];
  const simulation = new DemoPushSimulation(new DemoTimeline(), { emit: (value) => { sent.push(value); } });
  const setup = { ...defaultSettings('1001'), pushName: false, pushPhoto: false, cancelReason: 'answered_elsewhere' as const };
  const call = { call_id: 'local-test', provider_data: { peer_id: 1003, channel_name: 'edited-room' }, metadata: { nested: { value: 'edited' } } };
  simulation.send('ring', setup, call, 30_000);
  assert.equal(sent[0].to, '1003');
  assert.deepEqual(sent[0].push.provider_data, { caller_id: 1001, channel_name: 'edited-room' });
  assert.deepEqual(sent[0].push.metadata, call.metadata);
  assert.equal(sent[0].push.title, undefined);
  assert.equal(sent[0].push.image_url, undefined);
  simulation.send('cancel', setup, call, 30_000);
  assert.equal(sent[1].push.reason, 'answered_elsewhere');
  simulation.send('ring', { ...setup, pushName: true, pushPhoto: true }, { ...call, title: 'Edited · from the call data' }, 30_000);
  assert.equal(sent[2].push.title, 'Edited · from the ring push');
  assert.match(String(sent[2].push.image_url), /background=1E3A8A/);
});

test('the JS replay control uses the exact received native test payload', () => {
  const data = { lokal_calling: '{"action":"ring","call_id":"received-call"}' };
  const simulation = new DemoPushSimulation(new DemoTimeline(), { received: () => data });
  assert.deepEqual(simulation.lastReceived(), data);
  assert.throws(() => new DemoPushSimulation(new DemoTimeline()).lastReceived(), /No simulated push/);
});

test('a Stream push names the provider and carries only the call type', () => {
  const sent: SimulatedPush[] = [];
  const simulation = new DemoPushSimulation(new DemoTimeline(), { emit: (value) => { sent.push(value); } });
  const setup = { ...defaultSettings('1001'), backendMode: 'stream' as const };
  simulation.send('ring', setup, { call_id: 'stream-call', provider_data: { peer_id: '1002', stream_call_type: 'audio_call' } }, 30_000);
  assert.equal(sent[0].to, '1002');
  assert.equal(sent[0].push.provider, 'stream');
  assert.deepEqual(sent[0].push.provider_data, { stream_call_type: 'audio_call' });
  simulation.send('cancel', setup, { call_id: 'stream-call', provider_data: { peer_id: '1002' } }, 30_000);
  assert.equal(sent[1].push.provider, 'stream');
  assert.equal(sent[1].push.provider_data, undefined);
  assert.throws(() => simulation.send('ring', setup, { call_id: 'stream-call', provider_data: {} }, 30_000), /needs the call peer\./);
});
